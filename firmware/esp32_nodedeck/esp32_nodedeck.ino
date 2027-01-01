/*
 * NodeDeck Companion Firmware for ESP32 (esp32_nodedeck.ino)
 * Target App: NodeDeck (eu.w0x7ce.nodedeck)
 * License: MIT
 *
 * Features:
 *  1. USB Serial (115200 baud, 8N1) JSON-Lines wire protocol matching NodeDeckWireCodec:
 *       RX <- {"t":"cmd","vx":0.25,"vy":0.0,"wz":-0.10,"estop":0}
 *       RX <- {"t":"estop","estop":1}
 *       RX <- {"t":"ping"}
 *       TX -> {"t":"odom","x":0.000,"y":0.000,"yaw":0.000,"vx":0.000,"vy":0.000,"wz":0.000,"ticks_l":0,"ticks_r":0}
 *       TX -> {"t":"telem","vbat":12.15,"estop":0,"wdog":0,"limits":[0,0],"ranges":[1.50,1.50]}
 *       TX -> {"t":"pong","uptime_ms":12345}
 *
 *  2. Optional Wi-Fi UDP mode (#define ENABLE_WIFI_UDP) on UDP port 9000:
 *       Allows wireless LAN robot control when the Android phone is plugged into
 *       a pure USB-PD charger (no OTG data cable required).
 *
 *  3. Dual-layer 500ms Safety Watchdog:
 *       - Command timeout watchdog (500 ms): immediately cuts motor PWM to 0 and
 *         disables the H-bridge if no valid command arrives within 500 ms or estop == 1.
 *       - ESP32 hardware Task Watchdog (TWDT) resets MCU on firmware hang.
 *       - Optional hardware E-Stop button pin (active-LOW with internal pull-up).
 *
 *  4. Motor driver support:
 *       - TB6612FNG (default: #define DRIVER_TB6612)
 *       - L298N     (uncomment #define DRIVER_L298N)
 *       - Compatible with both ESP32 Arduino Core 2.x and 3.x LEDC APIs.
 *
 *  Zero external Arduino libraries required.
 */

#include <Arduino.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include "esp_task_wdt.h"

// ============================================================================
// 1. User Configuration
// ============================================================================

// Uncomment to enable Wi-Fi UDP mode on port 9000 (simultaneous with USB Serial).
// #define ENABLE_WIFI_UDP

#ifdef ENABLE_WIFI_UDP
  #include <WiFi.h>
  #include <WiFiUdp.h>
  static const char* WIFI_SSID     = "YOUR_WIFI_SSID";
  static const char* WIFI_PASSWORD = "YOUR_WIFI_PASSWORD";
  static const uint16_t UDP_PORT   = 9000;
#endif

// Select ONE motor driver topology:
#define DRIVER_TB6612
// #define DRIVER_L298N

// Serial configuration
static const uint32_t SERIAL_BAUD = 115200;

// Safety & scheduling intervals
static const uint32_t CMD_WATCHDOG_MS   = 500;   // Hard cut-off if cmd stops > 500 ms
static const uint32_t HW_WDT_TIMEOUT_S  = 2;     // ESP32 hardware task watchdog (seconds)
static const uint32_t ODOM_PERIOD_MS    = 50;    // 20 Hz odometry publishing
static const uint32_t TELEM_PERIOD_MS   = 200;   // 5 Hz telemetry publishing

// Differential-drive kinematic parameters (tune for your rover chassis)
static const float WHEEL_TRACK_M        = 0.22f; // Distance between left & right wheel centers (m)
static const float WHEEL_RADIUS_M       = 0.034f;// Wheel radius (m)
static const float MAX_WHEEL_MPS        = 1.00f; // Wheel linear speed at 100% PWM (m/s)
static const float TICKS_PER_REV        = 360.0f;// Quadrature ticks per wheel revolution

// Battery ADC calibration (12-bit ESP32 ADC, 0..3.3V after voltage divider)
// Example: R1 = 100k (top), R2 = 22k (bottom) => ratio = (100 + 22) / 22 = 5.545
static const float VBAT_DIVIDER_RATIO   = 5.545f;
static const float ADC_REF_VOLTS        = 3.30f;
static const float ADC_MAX_COUNTS       = 4095.0f;

// ============================================================================
// 2. Pin Definitions (ESP32 DevKitC / WROOM-32)
// ============================================================================

// Left motor (Channel A)
static const int PIN_MOTOR_L_PWM = 25;  // TB6612 PWMA / L298N ENA
static const int PIN_MOTOR_L_IN1 = 26;  // TB6612 AIN1 / L298N IN1
static const int PIN_MOTOR_L_IN2 = 27;  // TB6612 AIN2 / L298N IN2

// Right motor (Channel B)
static const int PIN_MOTOR_R_PWM = 14;  // TB6612 PWMB / L298N ENB
static const int PIN_MOTOR_R_IN1 = 12;  // TB6612 BIN1 / L298N IN3
static const int PIN_MOTOR_R_IN2 = 13;  // TB6612 BIN2 / L298N IN4

#ifdef DRIVER_TB6612
static const int PIN_MOTOR_STBY  = 33;  // TB6612 STBY (HIGH = active, LOW = Hi-Z brake/coast)
#endif

// Quadrature wheel encoders (input-capable GPIOs)
static const int PIN_ENC_L_A     = 34;  // Input-only GPIO (use external 10k pull-up if open-collector)
static const int PIN_ENC_L_B     = 35;
static const int PIN_ENC_R_A     = 32;
static const int PIN_ENC_R_B     = 19;

// Sensors & safety I/O
static const int PIN_VBAT_ADC    = 36;  // ADC1_CH0 (VP) - safe to use alongside Wi-Fi
static const int PIN_HW_ESTOP    = 23;  // Active-LOW physical E-Stop button (INPUT_PULLUP)
static const int PIN_LIMIT_FL    = 18;  // Front-left bumper/limit switch (Active-LOW, INPUT_PULLUP)
static const int PIN_LIMIT_FR    = 5;   // Front-right bumper/limit switch (Active-LOW, INPUT_PULLUP)
static const int PIN_STATUS_LED  = 2;   // On-board blue LED

// PWM settings (20 kHz silent ultrasonic PWM, 8-bit resolution 0..255)
static const uint32_t PWM_FREQ_HZ = 20000;
static const uint8_t  PWM_RES_BITS = 8;
static const int      PWM_CH_L = 0;
static const int      PWM_CH_R = 1;

// ============================================================================
// 3. Runtime State
// ============================================================================

struct CmdState {
  float    vx;
  float    vy;
  float    wz;
  bool     estop;
  uint32_t lastRxMs;
  bool     everReceived;
};

struct OdomState {
  float   x;
  float   y;
  float   yaw;
  float   vx;
  float   wz;
  int32_t lastTicksL;
  int32_t lastTicksR;
  uint32_t lastUpdateMs;
};

static CmdState  g_cmd  = {0.0f, 0.0f, 0.0f, false, 0, false};
static OdomState g_odom = {0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0, 0, 0};

static volatile int32_t g_encTicksL = 0;
static volatile int32_t g_encTicksR = 0;

static bool     g_watchdogTripped = true; // Starts safe (stopped) until first valid command
static float    g_vbatFiltered    = 0.0f;
static uint32_t g_lastOdomTxMs    = 0;
static uint32_t g_lastTelemTxMs   = 0;

// Fixed-size RX line buffer for USB Serial (zero heap fragmentation)
static char   g_serialBuf[256];
static size_t g_serialLen = 0;

#ifdef ENABLE_WIFI_UDP
static WiFiUDP   g_udp;
static IPAddress g_peerIp;
static uint16_t  g_peerPort  = 0;
static bool      g_hasPeer   = false;
static char      g_udpBuf[256];
#endif

// ============================================================================
// 4. Encoder Interrupt Service Routines (Stubs ready for real quadrature)
// ============================================================================

void IRAM_ATTR isrEncoderLeft() {
  // Simple direction decode on Channel A rising edge using Channel B state
  if (digitalRead(PIN_ENC_L_B) == HIGH) {
    g_encTicksL++;
  } else {
    g_encTicksL--;
  }
}

void IRAM_ATTR isrEncoderRight() {
  if (digitalRead(PIN_ENC_R_B) == HIGH) {
    g_encTicksR--;
  } else {
    g_encTicksR++;
  }
}

// ============================================================================
// 5. Motor Driver Abstraction (ESP32 Arduino Core 2.x & 3.x Compatible)
// ============================================================================

static void setupPwmPin(int pin, int channel) {
#if defined(ESP_ARDUINO_VERSION_MAJOR) && (ESP_ARDUINO_VERSION_MAJOR >= 3)
  ledcAttach(pin, PWM_FREQ_HZ, PWM_RES_BITS);
#else
  ledcSetup(channel, PWM_FREQ_HZ, PWM_RES_BITS);
  ledcAttachPin(pin, channel);
#endif
}

static void writePwm(int pin, int channel, uint8_t duty) {
#if defined(ESP_ARDUINO_VERSION_MAJOR) && (ESP_ARDUINO_VERSION_MAJOR >= 3)
  ledcWrite(pin, duty);
#else
  ledcWrite(channel, duty);
#endif
}

static void setupMotors() {
  pinMode(PIN_MOTOR_L_IN1, OUTPUT);
  pinMode(PIN_MOTOR_L_IN2, OUTPUT);
  pinMode(PIN_MOTOR_R_IN1, OUTPUT);
  pinMode(PIN_MOTOR_R_IN2, OUTPUT);

  setupPwmPin(PIN_MOTOR_L_PWM, PWM_CH_L);
  setupPwmPin(PIN_MOTOR_R_PWM, PWM_CH_R);

#ifdef DRIVER_TB6612
  pinMode(PIN_MOTOR_STBY, OUTPUT);
  digitalWrite(PIN_MOTOR_STBY, LOW); // Keep disabled during boot
#endif
}

static void applyMotorChannel(int in1, int in2, int pwmPin, int pwmCh, float normSpeed) {
  if (normSpeed > 1.0f) normSpeed = 1.0f;
  if (normSpeed < -1.0f) normSpeed = -1.0f;

  const float deadband = 0.02f;
  if (fabsf(normSpeed) < deadband) {
    digitalWrite(in1, LOW);
    digitalWrite(in2, LOW);
    writePwm(pwmPin, pwmCh, 0);
    return;
  }

  if (normSpeed > 0.0f) {
    digitalWrite(in1, HIGH);
    digitalWrite(in2, LOW);
  } else {
    digitalWrite(in1, LOW);
    digitalWrite(in2, HIGH);
  }

  uint8_t duty = (uint8_t)(fabsf(normSpeed) * 255.0f + 0.5f);
  writePwm(pwmPin, pwmCh, duty);
}

static void stopMotorsImmediately() {
  digitalWrite(PIN_MOTOR_L_IN1, LOW);
  digitalWrite(PIN_MOTOR_L_IN2, LOW);
  digitalWrite(PIN_MOTOR_R_IN1, LOW);
  digitalWrite(PIN_MOTOR_R_IN2, LOW);
  writePwm(PIN_MOTOR_L_PWM, PWM_CH_L, 0);
  writePwm(PIN_MOTOR_R_PWM, PWM_CH_R, 0);
#ifdef DRIVER_TB6612
  digitalWrite(PIN_MOTOR_STBY, LOW);
#endif
}

static void driveDifferential(float vx, float wz) {
  // Differential drive kinematics:
  //   v_left  = vx - wz * (track / 2)
  //   v_right = vx + wz * (track / 2)
  const float halfTrack = 0.5f * WHEEL_TRACK_M;
  const float vLeft  = vx - wz * halfTrack;
  const float vRight = vx + wz * halfTrack;

  float normL = vLeft / MAX_WHEEL_MPS;
  float normR = vRight / MAX_WHEEL_MPS;

  // Preserve curvature ratio if either wheel saturates
  const float maxMag = fmaxf(fabsf(normL), fabsf(normR));
  if (maxMag > 1.0f) {
    normL /= maxMag;
    normR /= maxMag;
  }

#ifdef DRIVER_TB6612
  digitalWrite(PIN_MOTOR_STBY, HIGH);
#endif
  applyMotorChannel(PIN_MOTOR_L_IN1, PIN_MOTOR_L_IN2, PIN_MOTOR_L_PWM, PWM_CH_L, normL);
  applyMotorChannel(PIN_MOTOR_R_IN1, PIN_MOTOR_R_IN2, PIN_MOTOR_R_PWM, PWM_CH_R, normR);
}

// ============================================================================
// 6. Lightweight Zero-Allocation JSON-Lines Parser (NodeDeckWireCodec)
// ============================================================================

static bool jsonExtractString(const char* json, const char* key, char* out, size_t outSize) {
  char pattern[32];
  snprintf(pattern, sizeof(pattern), "\"%s\"", key);
  const char* p = strstr(json, pattern);
  if (!p) return false;
  p += strlen(pattern);
  while (*p == ' ' || *p == '\t' || *p == ':') p++;
  if (*p != '"') return false;
  p++;
  size_t i = 0;
  while (*p && *p != '"' && i + 1 < outSize) {
    out[i++] = *p++;
  }
  out[i] = '\0';
  return (*p == '"');
}

static bool jsonExtractFloat(const char* json, const char* key, float* outVal) {
  char pattern[32];
  snprintf(pattern, sizeof(pattern), "\"%s\"", key);
  const char* p = strstr(json, pattern);
  if (!p) return false;
  p += strlen(pattern);
  while (*p == ' ' || *p == '\t' || *p == ':') p++;
  char* endPtr = nullptr;
  float val = strtof(p, &endPtr);
  if (endPtr == p || isnan(val) || isinf(val)) return false;
  *outVal = val;
  return true;
}

static bool jsonExtractBoolOrInt(const char* json, const char* key, bool* outVal) {
  char pattern[32];
  snprintf(pattern, sizeof(pattern), "\"%s\"", key);
  const char* p = strstr(json, pattern);
  if (!p) return false;
  p += strlen(pattern);
  while (*p == ' ' || *p == '\t' || *p == ':') p++;
  if (strncmp(p, "true", 4) == 0) {
    *outVal = true;
    return true;
  }
  if (strncmp(p, "false", 5) == 0) {
    *outVal = false;
    return true;
  }
  char* endPtr = nullptr;
  long v = strtol(p, &endPtr, 10);
  if (endPtr == p) return false;
  *outVal = (v != 0);
  return true;
}

static void transmitLine(const char* line) {
  // Always publish on USB Serial
  Serial.println(line);

#ifdef ENABLE_WIFI_UDP
  if (g_hasPeer && WiFi.status() == WL_CONNECTED) {
    g_udp.beginPacket(g_peerIp, g_peerPort);
    g_udp.write((const uint8_t*)line, strlen(line));
    g_udp.write((uint8_t)'\n');
    g_udp.endPacket();
  }
#endif
}

static void handleIncomingJsonLine(const char* line, uint32_t nowMs) {
  char msgType[24] = {0};
  if (!jsonExtractString(line, "t", msgType, sizeof(msgType))) {
    return;
  }

  if (strcmp(msgType, "cmd") == 0) {
    float vx = 0.0f;
    float vy = 0.0f;
    float wz = 0.0f;
    bool  estop = false;

    jsonExtractFloat(line, "vx", &vx);
    jsonExtractFloat(line, "vy", &vy);
    jsonExtractFloat(line, "wz", &wz);
    jsonExtractBoolOrInt(line, "estop", &estop);

    g_cmd.vx           = vx;
    g_cmd.vy           = vy;
    g_cmd.wz           = wz;
    g_cmd.estop        = estop;
    g_cmd.lastRxMs     = nowMs;
    g_cmd.everReceived = true;

    if (estop) {
      stopMotorsImmediately();
    }
  } else if (strcmp(msgType, "estop") == 0) {
    bool estop = true;
    jsonExtractBoolOrInt(line, "estop", &estop);
    g_cmd.estop = estop;
    if (estop) {
      g_cmd.vx = 0.0f;
      g_cmd.vy = 0.0f;
      g_cmd.wz = 0.0f;
      stopMotorsImmediately();
    }
  } else if (strcmp(msgType, "ping") == 0) {
    char pong[64];
    snprintf(pong, sizeof(pong), "{\"t\":\"pong\",\"uptime_ms\":%lu}", (unsigned long)nowMs);
    transmitLine(pong);
  }
}

// ============================================================================
// 7. Sensors, Odometry & Telemetry
// ============================================================================

static float readBatteryVoltage() {
  // Multi-sample average to reduce ADC noise
  uint32_t sum = 0;
  for (int i = 0; i < 8; i++) {
    sum += analogRead(PIN_VBAT_ADC);
  }
  const float avgCounts = (float)sum / 8.0f;
  const float adcVolts  = (avgCounts / ADC_MAX_COUNTS) * ADC_REF_VOLTS;
  const float vbat      = adcVolts * VBAT_DIVIDER_RATIO;
  if (g_vbatFiltered <= 0.1f) {
    g_vbatFiltered = vbat;
  } else {
    g_vbatFiltered = 0.85f * g_vbatFiltered + 0.15f * vbat;
  }
  return g_vbatFiltered;
}

static bool isHardwareEstopPressed() {
  // Active-LOW button wired to GND. Leave unconnected -> HIGH (not pressed).
  return (digitalRead(PIN_HW_ESTOP) == LOW);
}

static void updateOdometry(uint32_t nowMs) {
  const uint32_t dtMs = nowMs - g_odom.lastUpdateMs;
  if (dtMs == 0) return;
  const float dt = (float)dtMs * 0.001f;
  g_odom.lastUpdateMs = nowMs;

  noInterrupts();
  const int32_t ticksL = g_encTicksL;
  const int32_t ticksR = g_encTicksR;
  interrupts();

  const int32_t dL = ticksL - g_odom.lastTicksL;
  const int32_t dR = ticksR - g_odom.lastTicksR;
  g_odom.lastTicksL = ticksL;
  g_odom.lastTicksR = ticksR;

  const float metersPerTick = (2.0f * (float)M_PI * WHEEL_RADIUS_M) / TICKS_PER_REV;
  const float distL = (float)dL * metersPerTick;
  const float distR = (float)dR * metersPerTick;

  const float dCenter = 0.5f * (distL + distR);
  const float dYaw    = (distR - distL) / WHEEL_TRACK_M;

  const float midYaw = g_odom.yaw + 0.5f * dYaw;
  g_odom.x   += dCenter * cosf(midYaw);
  g_odom.y   += dCenter * sinf(midYaw);
  g_odom.yaw += dYaw;

  // Normalize yaw into [-pi, pi]
  while (g_odom.yaw > (float)M_PI)  g_odom.yaw -= 2.0f * (float)M_PI;
  while (g_odom.yaw < -(float)M_PI) g_odom.yaw += 2.0f * (float)M_PI;

  g_odom.vx = dCenter / dt;
  g_odom.wz = dYaw / dt;
}

static void publishOdom() {
  char out[224];
  snprintf(
      out, sizeof(out),
      "{\"t\":\"odom\",\"x\":%.4f,\"y\":%.4f,\"yaw\":%.4f,"
      "\"vx\":%.3f,\"vy\":0.000,\"wz\":%.3f,\"ticks_l\":%ld,\"ticks_r\":%ld}",
      g_odom.x, g_odom.y, g_odom.yaw,
      g_odom.vx, g_odom.wz,
      (long)g_odom.lastTicksL, (long)g_odom.lastTicksR);
  transmitLine(out);
}

static void publishTelemetry(bool estopActive) {
  const float vbat = readBatteryVoltage();
  const int limFL = (digitalRead(PIN_LIMIT_FL) == LOW) ? 1 : 0;
  const int limFR = (digitalRead(PIN_LIMIT_FR) == LOW) ? 1 : 0;

  // Stub rangefinder values (meters). Replace with HC-SR04 / VL53L0X readings if attached.
  const float rangeFrontL = 1.50f;
  const float rangeFrontR = 1.50f;

  char out[192];
  snprintf(
      out, sizeof(out),
      "{\"t\":\"telem\",\"vbat\":%.2f,\"estop\":%d,\"wdog\":%d,"
      "\"limits\":[%d,%d],\"ranges\":[%.2f,%.2f]}",
      vbat,
      estopActive ? 1 : 0,
      g_watchdogTripped ? 1 : 0,
      limFL, limFR,
      rangeFrontL, rangeFrontR);
  transmitLine(out);
}

// ============================================================================
// 8. Transport Polling (USB Serial + Optional Wi-Fi UDP)
// ============================================================================

static void pollSerial(uint32_t nowMs) {
  while (Serial.available() > 0) {
    const char c = (char)Serial.read();
    if (c == '\r') continue;
    if (c == '\n') {
      g_serialBuf[g_serialLen] = '\0';
      if (g_serialLen > 0) {
        handleIncomingJsonLine(g_serialBuf, nowMs);
      }
      g_serialLen = 0;
    } else if (g_serialLen + 1 < sizeof(g_serialBuf)) {
      g_serialBuf[g_serialLen++] = c;
    } else {
      // Overflow guard: discard malformed oversized line
      g_serialLen = 0;
    }
  }
}

#ifdef ENABLE_WIFI_UDP
static void setupWifiUdp() {
  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false); // Low-latency control packets
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);

  Serial.print("{\"t\":\"info\",\"msg\":\"wifi_connecting\",\"ssid\":\"");
  Serial.print(WIFI_SSID);
  Serial.println("\"}");

  const uint32_t startMs = millis();
  while (WiFi.status() != WL_CONNECTED && (millis() - startMs) < 10000) {
    delay(200);
    esp_task_wdt_reset();
  }

  if (WiFi.status() == WL_CONNECTED) {
    g_udp.begin(UDP_PORT);
    char info[128];
    snprintf(info, sizeof(info),
             "{\"t\":\"info\",\"msg\":\"udp_ready\",\"ip\":\"%s\",\"port\":%u}",
             WiFi.localIP().toString().c_str(), (unsigned)UDP_PORT);
    Serial.println(info);
  } else {
    Serial.println("{\"t\":\"info\",\"msg\":\"wifi_timeout_serial_only\"}");
  }
}

static void pollUdp(uint32_t nowMs) {
  if (WiFi.status() != WL_CONNECTED) return;

  int pktSize = g_udp.parsePacket();
  while (pktSize > 0) {
    g_peerIp   = g_udp.remoteIP();
    g_peerPort = g_udp.remotePort();
    g_hasPeer  = true;

    const int toRead = (pktSize < (int)sizeof(g_udpBuf) - 1) ? pktSize : (int)sizeof(g_udpBuf) - 1;
    const int n = g_udp.read(g_udpBuf, toRead);
    if (n > 0) {
      g_udpBuf[n] = '\0';
      // Support one or multiple newline-separated JSON frames in a single datagram
      char* savePtr = nullptr;
      char* line = strtok_r(g_udpBuf, "\r\n", &savePtr);
      while (line != nullptr) {
        if (line[0] != '\0') {
          handleIncomingJsonLine(line, nowMs);
        }
        line = strtok_r(nullptr, "\r\n", &savePtr);
      }
    }
    pktSize = g_udp.parsePacket();
  }
}
#endif

// ============================================================================
// 9. Setup & Main Loop
// ============================================================================

static void setupHardwareWatchdog() {
#if defined(ESP_ARDUINO_VERSION_MAJOR) && (ESP_ARDUINO_VERSION_MAJOR >= 3)
  esp_task_wdt_config_t wdtCfg = {
      .timeout_ms     = HW_WDT_TIMEOUT_S * 1000,
      .idle_core_mask = 0,
      .trigger_panic  = true,
  };
  esp_task_wdt_reconfigure(&wdtCfg);
  esp_task_wdt_add(nullptr);
#else
  esp_task_wdt_init(HW_WDT_TIMEOUT_S, true);
  esp_task_wdt_add(nullptr);
#endif
}

void setup() {
  Serial.begin(SERIAL_BAUD);
  delay(100);

  pinMode(PIN_STATUS_LED, OUTPUT);
  digitalWrite(PIN_STATUS_LED, LOW);

  pinMode(PIN_HW_ESTOP, INPUT_PULLUP);
  pinMode(PIN_LIMIT_FL, INPUT_PULLUP);
  pinMode(PIN_LIMIT_FR, INPUT_PULLUP);

  // Encoders
  pinMode(PIN_ENC_L_A, INPUT);
  pinMode(PIN_ENC_L_B, INPUT);
  pinMode(PIN_ENC_R_A, INPUT_PULLUP);
  pinMode(PIN_ENC_R_B, INPUT_PULLUP);
  attachInterrupt(digitalPinToInterrupt(PIN_ENC_L_A), isrEncoderLeft, RISING);
  attachInterrupt(digitalPinToInterrupt(PIN_ENC_R_A), isrEncoderRight, RISING);

  // Battery ADC
  analogReadResolution(12);
  pinMode(PIN_VBAT_ADC, INPUT);

  setupMotors();
  stopMotorsImmediately();
  setupHardwareWatchdog();

#ifdef ENABLE_WIFI_UDP
  setupWifiUdp();
#endif

  g_odom.lastUpdateMs = millis();
  Serial.println("{\"t\":\"info\",\"msg\":\"esp32_nodedeck_ready\",\"wdog_ms\":500}");
}

void loop() {
  esp_task_wdt_reset();
  const uint32_t nowMs = millis();

  // 1. Poll inbound commands
  pollSerial(nowMs);
#ifdef ENABLE_WIFI_UDP
  pollUdp(nowMs);
#endif

  // 2. Enforce 500ms command watchdog & E-Stop safety invariant
  const bool hwEstop   = isHardwareEstopPressed();
  const bool estopNow  = g_cmd.estop || hwEstop;
  const bool cmdStale  = (!g_cmd.everReceived) || ((uint32_t)(nowMs - g_cmd.lastRxMs) > CMD_WATCHDOG_MS);
  g_watchdogTripped    = cmdStale;

  if (estopNow || cmdStale) {
    stopMotorsImmediately();
    digitalWrite(PIN_STATUS_LED, LOW);
  } else {
    driveDifferential(g_cmd.vx, g_cmd.wz);
    digitalWrite(PIN_STATUS_LED, HIGH);
  }

  // 3. Periodic odometry publication (20 Hz)
  if ((uint32_t)(nowMs - g_lastOdomTxMs) >= ODOM_PERIOD_MS) {
    g_lastOdomTxMs = nowMs;
    updateOdometry(nowMs);
    publishOdom();
  }

  // 4. Periodic telemetry publication (5 Hz)
  if ((uint32_t)(nowMs - g_lastTelemTxMs) >= TELEM_PERIOD_MS) {
    g_lastTelemTxMs = nowMs;
    publishTelemetry(estopNow);
  }
}
