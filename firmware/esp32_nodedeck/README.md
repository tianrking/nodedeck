# NodeDeck ESP32 Companion Firmware (`esp32_nodedeck`)

[English](#english) | [中文指南](#中文指南)

---

<a id="english"></a>
## English

Production-ready differential-drive rover firmware for **NodeDeck (`eu.w0x7ce.nodedeck`)** with zero external Arduino library dependencies.

### Features
- **USB-OTG Serial (`115200 8N1`)**: JSON-Lines protocol matching `NodeDeckWireCodec`.
- **Optional Wi-Fi UDP (`port 9000`)**: Enable `#define ENABLE_WIFI_UDP` so your Android phone can charge over a pure USB-PD cable while controlling the rover wirelessly over LAN.
- **500 ms Safety Watchdog + E-Stop**: Immediately cuts motor PWM to `0` and pulls TB6612 `STBY` LOW whenever commands stop arriving for `>500 ms`, software `estop == 1`, or hardware E-Stop pin `GPIO 23` is pulled LOW.
- **Motor Drivers**: Supports **TB6612FNG** (default, `#define DRIVER_TB6612`) and **L298N** (`#define DRIVER_L298N`), compatible with ESP32 Arduino Core 2.x and 3.x.

### Wiring Pinout (ESP32 DevKitC / WROOM-32)

| Function | ESP32 GPIO | TB6612FNG | L298N | Notes |
| --- | --- | --- | --- | --- |
| Left Motor PWM | `GPIO 25` | `PWMA` | `ENA` | 20 kHz LEDC PWM |
| Left Motor IN1 / IN2 | `GPIO 26 / 27` | `AIN1 / AIN2` | `IN1 / IN2` | Direction |
| Right Motor PWM | `GPIO 14` | `PWMB` | `ENB` | 20 kHz LEDC PWM |
| Right Motor IN1 / IN2 | `GPIO 12 / 13` | `BIN1 / BIN2` | `IN3 / IN4` | Direction |
| Motor Standby | `GPIO 33` | `STBY` | *(unused)* | Pulled LOW on E-Stop / timeout |
| Left Encoder A / B | `GPIO 34 / 35` | — | — | Input-only pins (add 10k pull-up if open-collector) |
| Right Encoder A / B | `GPIO 32 / 19` | — | — | Internal pull-up enabled |
| Battery Voltage ADC | `GPIO 36 (VP)` | — | — | Voltage divider (`100k / 22k` for 3S LiPo, max 3.3V at pin!) |
| Physical E-Stop | `GPIO 23` | — | — | Active-LOW button to `GND` |
| Front Bumpers (L/R) | `GPIO 18 / 5` | — | — | Active-LOW limit switches to `GND` |

> **Warning**: Never connect a LiPo battery directly to `GPIO 36`. Always use a resistor divider so the ADC pin never exceeds `3.3 V`. Share a common `GND` between the ESP32 and motor driver.

### Flashing (Arduino IDE / PlatformIO)
1. Install the official **esp32 by Espressif Systems** board package in Arduino IDE (v2.x or v3.x).
2. Open `esp32_nodedeck.ino`. No extra libraries are required.
3. Choose your motor driver (`DRIVER_TB6612` or `DRIVER_L298N`) and tune `WHEEL_TRACK_M`, `WHEEL_RADIUS_M`, and `TICKS_PER_REV`.
4. Select **ESP32 Dev Module** and upload.

### Mode A: USB-OTG Serial
1. Connect the ESP32 USB port to your Android phone via a USB-C OTG cable (or powered USB-PD OTG hub).
2. In **NodeDeck -> Hardware Link**, select **USB Serial (115200)** and grant USB Host permission.
3. Verify live `odom` (20 Hz) and `telem` (5 Hz) packets appear in the console.

### Mode B: Wi-Fi UDP (Pure USB-PD Phone Charging)
1. Uncomment `#define ENABLE_WIFI_UDP` in `esp32_nodedeck.ino` and set `WIFI_SSID` / `WIFI_PASSWORD`.
2. Reflash and read the assigned IP from Serial Monitor (`{"t":"info","msg":"udp_ready","ip":"192.168.x.x","port":9000}`).
3. In **NodeDeck -> Hardware Link**, select **UDP**, enter `<esp32-ip>:9000`, and keep your phone plugged into a standard USB-PD charger or power bank.

### Wire Protocol Quick Reference (JSON-Lines)
```json
// NodeDeck -> ESP32 (send at >= 5 Hz to keep 500ms watchdog alive)
{"t":"cmd","vx":0.25,"vy":0.0,"wz":-0.15,"estop":0}

// ESP32 -> NodeDeck (20 Hz odometry)
{"t":"odom","x":0.1250,"y":0.0020,"yaw":0.0150,"vx":0.250,"vy":0.000,"wz":-0.150,"ticks_l":210,"ticks_r":204}

// ESP32 -> NodeDeck (5 Hz telemetry)
{"t":"telem","vbat":12.14,"estop":0,"wdog":0,"limits":[0,0],"ranges":[1.50,1.50]}
```

---

<a id="中文指南"></a>
## 中文指南

专为 **NodeDeck（`eu.w0x7ce.nodedeck`）** 打造的 ESP32 差速底盘开源固件，零第三方 Arduino 库依赖，开箱即用。

### 核心特性
- **USB-OTG 串口（`115200 8N1`）**：完整兼容 `NodeDeckWireCodec` JSON-Lines 协议。
- **可选 Wi-Fi UDP 模式（端口 `9000`）**：开启 `#define ENABLE_WIFI_UDP` 后，手机可通过纯 USB-PD 充电线持续供电，同时通过局域网 UDP 控制底盘。
- **500 ms 安全看门狗 + 急停保护**：超过 `500 ms` 未收到控制指令、软件下发 `estop:1` 或物理急停引脚（`GPIO 23`）拉低时，立即将电机 PWM 归零并拉低 TB6612 `STBY`。
- **双驱动支持**：支持 **TB6612FNG**（默认）与 **L298N**，同时兼容 ESP32 Arduino Core 2.x 与 3.x。

### 引脚接线表（ESP32 DevKitC / WROOM-32）

| 功能 | ESP32 GPIO | TB6612FNG | L298N | 说明 |
| --- | --- | --- | --- | --- |
| 左电机 PWM | `GPIO 25` | `PWMA` | `ENA` | 20 kHz 静音 PWM |
| 左电机方向 | `GPIO 26 / 27` | `AIN1 / AIN2` | `IN1 / IN2` | 逻辑方向控制 |
| 右电机 PWM | `GPIO 14` | `PWMB` | `ENB` | 20 kHz 静音 PWM |
| 右电机方向 | `GPIO 12 / 13` | `BIN1 / BIN2` | `IN3 / IN4` | 逻辑方向控制 |
| 驱动使能/待机 | `GPIO 33` | `STBY` | *(悬空)* | 急停或看门狗超时自动拉低 |
| 左编码器 A / B | `GPIO 34 / 35` | — | — | 仅输入引脚（开漏输出需外接 10k 上拉） |
| 右编码器 A / B | `GPIO 32 / 19` | — | — | 已开启内部上拉 |
| 电池电压检测 ADC | `GPIO 36 (VP)` | — | — | 需分压电阻（推荐 `100k / 22k` 适配 3S 锂电，严禁超过 3.3V） |
| 物理急停按钮 | `GPIO 23` | — | — | 低电平有效（接 `GND` 触发急停） |
| 前碰撞限位（左/右） | `GPIO 18 / 5` | — | — | 低电平有效（接 `GND` 触发） |

> **安全提示**：严禁将锂电池直接接入 `GPIO 36`，务必通过分压电阻确保引脚电压 ≤ `3.3 V`，并保证 ESP32 与电机驱动共地（`GND`）。

### 烧录步骤（Arduino IDE）
1. 在开发板管理器中安装官方 **esp32 by Espressif Systems**（2.x 或 3.x 均可）。
2. 打开 `esp32_nodedeck.ino`，无需额外安装任何第三方库。
3. 按实际硬件选择 `DRIVER_TB6612` 或 `DRIVER_L298N`，并微调轮距 `WHEEL_TRACK_M`、轮径 `WHEEL_RADIUS_M` 与编码器分辨率 `TICKS_PER_REV`。
4. 选择开发板 **ESP32 Dev Module**，点击上传即可。

### 使用模式
- **模式 A（USB-OTG 串口）**：使用 USB-C OTG 线连接手机与 ESP32，在 **NodeDeck -> Hardware Link** 中选择 **USB Serial（115200）** 并授予 USB 权限。
- **模式 B（Wi-Fi UDP 无线控制）**：取消注释 `#define ENABLE_WIFI_UDP`，填入 `WIFI_SSID` 和 `WIFI_PASSWORD` 并重新烧录；在串口监视器查看 ESP32 获取的局域网 IP 后，在 **NodeDeck -> Hardware Link -> UDP** 填写 `<esp32-ip>:9000` 即可实现边 PD 快充边无线控车。
