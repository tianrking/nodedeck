# NodeDeck (`eu.w0x7ce.nodedeck`)

> **Turn any Android phone (no root required) into a robotics edge compute node, 6-DoF VIO odometry sensor, multi-protocol telemetry hub (Foxglove / ROS 2 / MAVLink v2 / Zenoh), USB/BLE/Wi-Fi hardware controller, and standard `.mcap` dataset recorder.**
>
> **把任意一台旧或现役 Android 手机（免 Root）变成「视觉 + 6-DoF VIO 里程计 + 200–400Hz 高频 IMU + 多协议机器人节点（Foxglove/ROS2、MAVLink v2、Zenoh）+ USB/BLE/Wi-Fi 硬件控车 + 标准 `.mcap` 数采盒」。**

---

## Architecture / 系统架构

```
┌────────────────────────────────────────────────────────────────────────────┐
│                        Android App (:app, eu.w0x7ce.nodedeck)              │
│  ┌──────────────────────┐   ┌───────────────────────┐   ┌───────────────┐  │
│  │ SensorHub            │   │ VisionCaptureEngine   │   │ Jetpack       │  │
│  │ • 200–400Hz IMU      │   │ • ARCore 6-DoF/Depth  │   │ Compose OLED  │  │
│  │ • Mag / Baro / GNSS  │   │ • CameraX auto-fallback│  │ Geek Dashboard│  │
│  │ • Battery / Thermal  │   │ • Boot/Mono Clock Sync│   │ + Red E-STOP  │  │
│  └──────────┬───────────┘   └───────────┬───────────┘   └───────┬───────┘  │
│             └─────────────┬─────────────┘                       │          │
│                           ▼                                     ▼          │
│                ┌────────────────────────────────────────────────────┐      │
│                │   NodeBus (:core-model) — REP-103 + CLOCK_BOOTTIME │      │
│                └─┬──────────┬──────────┬──────────┬───────────┬─────┘      │
└──────────────────┼──────────┼──────────┼──────────┼───────────┼────────────┘
                   ▼          ▼          ▼          ▼           ▼
       ┌──────────────┐ ┌──────────┐ ┌────────┐ ┌────────┐ ┌────────────────┐
       │ :core-mcap   │ │:protocol-│ │:proto- │ │:proto- │ │ :hardware-link │
       │ Pure-Kotlin  │ │ foxglove │ │ mavlink│ │ zenoh  │ │ USB-OTG Serial │
       │ MCAP v0      │ │ WS v1 +  │ │ v2 UDP │ │ REST + │ │ BLE NUS UART   │
       │ + Episode    │ │ HTTP DL  │ │ TCP /  │ │ LAN TCP│ │ Wi-Fi TCP/UDP  │
       │ Sidecar JSON │ │ :8765/66 │ │ Serial │ │ / UDP  │ │ Watchdog+ESTOP │
       └──────────────┘ └──────────┘ └────────┘ └────────┘ └────────────────┘
```

---

## Multi-Module Repository Layout / 模块结构

| Module / Path | Description |
|---|---|
| `:core-model` | Unified `CLOCK_BOOTTIME` clock sync (`TimeSyncClock`, handles `SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN` drift), REP-103 transforms (`Rep103Transform` with 4 mount presets), canonical Topic/Schema catalog, and lock-free `NodeBus` with E-STOP clamping |
| `:core-mcap` | Zero-JNI pure-Kotlin **MCAP v0** streaming binary writer (Header, Schema, Channel, Chunk, MessageIndex, ChunkIndex, Statistics, Metadata, SummaryOffset, DataEnd, Footer with IEEE CRC32) + LeRobot-ready episode sidecar JSON |
| `:protocol-foxglove` | Built-in `foxglove.websocket.v1` server (`:8765`) with bidirectional `clientAdvertise` (`/cmd_vel` teleop from Foxglove Studio) + LAN HTTP `.mcap` download server (`:8766`) |
| `:protocol-mavlink` | Pure-Kotlin **MAVLink v2** codec (X.25 CRC16 + `CRC_EXTRA`, zero-trim) supporting `HEARTBEAT`, `ATTITUDE`, `HIGHRES_IMU`, `VISION_POSITION_ESTIMATE`, `ODOMETRY`, `SET_POSITION_TARGET_LOCAL_NED`, `MANUAL_CONTROL`, `COMMAND_LONG` over UDP / TCP / Serial callback |
| `:protocol-zenoh` | **Zenoh** adapter supporting `zenoh-plugin-rest` (HTTP `PUT` + `text/event-stream` SSE `/cmd_vel` subscription) and compact framed LAN TCP/UDP streaming (`NodeDeck` and ROS 2 `rt/` key-expression profiles) |
| `:hardware-link` | Hot-swappable `HardwareTransport` abstraction (Wi-Fi TCP, Wi-Fi UDP, USB-OTG Serial, BLE NUS, Loopback), dual wire codecs (JSON-Lines & Binary CRC16-CCITT), `SafetyController` (speed clamp + Watchdog timeout auto-stop + latching E-STOP) |
| `:app` | Android 8.0–15 (`minSdk 26`, `targetSdk 35`) Foreground Service (`LifecycleService` with Android 14+ dynamic `foregroundServiceType`), ARCore + CameraX fallback engine, SensorHub, Gamepad `/joy`, and pure-black OLED Compose UI |
| `firmware/esp32_nodedeck/` | Ready-to-flash ESP32 differential-drive firmware (USB Serial + Wi-Fi UDP + 500ms hardware Watchdog + odom/telemetry feedback) |
| `tools/ros2_bridge/` | Standalone Python bridge (`nodedeck_bridge.py`) supporting Foxglove WS -> ROS 2, Zenoh LAN TCP -> `eclipse-zenoh`, and MAVLink v2 UDP inspection |
| `tools/mcap_verify.py` | Independent Python 3 stdlib MCAP v0 spec & CRC32 verifier |
| `docs/PRIVACY.md` | Bilingual Google Play Data Safety local-only privacy policy |

---

## Quick Start / 快速上手

### Build & Run Tests Locally

```bash
export JAVA_HOME="$(brew --prefix openjdk@17)/libexec/openjdk.jdk/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"

# Run all JVM unit & protocol integration tests
./gradlew :core-model:test :core-mcap:test :protocol-foxglove:test :protocol-mavlink:test :protocol-zenoh:test :hardware-link:test

# Build Android Debug APK
./gradlew :app:assembleDebug
```

### Connect from PC

- **Foxglove Studio / Lichtblick**: Open WebSocket connection to `ws://<phone-ip>:8765`
- **Download `.mcap` Recordings**: Open `http://<phone-ip>:8766` in browser or `curl -O http://<phone-ip>:8766/files/<name>.mcap`
- **ROS 2 / Zenoh / MAVLink Bridge**:
  ```bash
  python3 tools/ros2_bridge/nodedeck_bridge.py --mode foxglove --url ws://<phone-ip>:8765
  python3 tools/ros2_bridge/nodedeck_bridge.py --mode zenoh-tcp --listen 0.0.0.0:7448
  python3 tools/ros2_bridge/nodedeck_bridge.py --mode mavlink --listen 0.0.0.0:14550
  ```
- **Verify Recorded `.mcap` Files**:
  ```bash
  python3 tools/mcap_verify.py path/to/recording.mcap
  ```

---

## Safety & Privacy / 安全与隐私

- **Built-in Watchdog & Red E-STOP**: Any loss of `/cmd_vel` heartbeat triggers automatic zero-velocity stop on both the phone (`SafetyController`) and ESP32 firmware. Pressing the persistent red E-STOP button (or gamepad `B` / `Circle`) latches zero output immediately.
- **100% Local / LAN Only**: Camera, IMU, ARCore pose, and `.mcap` files never leave your device or local network. See [docs/PRIVACY.md](docs/PRIVACY.md).
