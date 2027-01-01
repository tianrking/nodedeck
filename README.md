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
| `:core-ai` | Pure-Kotlin YOLO11/v8 tensor decoder + NMS + IoU multi-object tracker, 16-bit depth 3D back-projection (`/vision/objects_3d`), **ArUco `DICT_4X4_50` detector & 6-DoF pose estimator**, and closed-loop `VisualServoController` |
| `:core-lerobot` | Zero-dependency pure-Kotlin **Apache Parquet** binary writer (verified by `tools/parquet_verify.py`), **LeRobot v2.1** dataset exporter (`.parquet` + `.mp4` + `meta/` + `.zip`), and **Multi-Phone LAN NTP 4-timestamp sync coordinator** (UDP `:8767`) |
| `:hardware-servo` | **Feetech STS3215 (SCServo)** and **Robotis Dynamixel Protocol 2.0** (CRC16 lookup + byte-stuffing + `SYNC_WRITE`) bus servo drivers with scanning, 30–50Hz `/joint_states` polling, and E-STOP torque-off |
| `:core-mcap` | Zero-JNI pure-Kotlin **MCAP v0** streaming binary writer (Header, Schema, Channel, Chunk, MessageIndex, ChunkIndex, Statistics, Metadata, SummaryOffset, DataEnd, Footer with IEEE CRC32) + LeRobot-ready episode sidecar JSON |
| `:protocol-foxglove` | Built-in `foxglove.websocket.v1` server (`:8765`) with bidirectional `clientAdvertise` (`/cmd_vel` teleop from Foxglove Studio) + LAN HTTP `.mcap` download server (`:8766`) |
| `:protocol-mavlink` | Pure-Kotlin **MAVLink v2** codec (X.25 CRC16 + `CRC_EXTRA`, zero-trim) supporting `HEARTBEAT`, `ATTITUDE`, `HIGHRES_IMU`, `VISION_POSITION_ESTIMATE`, `ODOMETRY`, `SET_POSITION_TARGET_LOCAL_NED`, `MANUAL_CONTROL`, `COMMAND_LONG` over UDP / TCP / Serial callback |
| `:protocol-zenoh` | **Zenoh** adapter supporting `zenoh-plugin-rest` (HTTP `PUT` + `text/event-stream` SSE `/cmd_vel` subscription) and compact framed LAN TCP/UDP streaming (`NodeDeck` and ROS 2 `rt/` key-expression profiles) |
| `:hardware-link` | Hot-swappable `HardwareTransport` abstraction (Wi-Fi TCP, Wi-Fi UDP, USB-OTG Serial, BLE NUS, Loopback), dual wire codecs (JSON-Lines & Binary CRC16-CCITT), `SafetyController` (speed clamp + Watchdog timeout auto-stop + latching E-STOP) |
| `:app` | Android 8.0–15 (`minSdk 26`, `targetSdk 35`) Foreground Service, ARCore + CameraX fallback, **MediaCodec H.264 + MediaMuxer MP4**, **ONNX Runtime Mobile**, **MediaPipe Pose/Hand**, **Google Play Billing v7**, Release Keystore signing + R8, Gamepad `/joy`, and 5-tab OLED Compose UI |
| `scripts/gen_release_keystore.sh` | Generates a 4096-bit RSA Google Play upload keystore and gitignored `keystore.properties` |
| `tools/parquet_verify.py` | Independent Python 3 stdlib Apache Parquet & Thrift Compact Protocol verifier |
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

# Run all JVM unit & protocol integration tests across all 9 library modules
./gradlew :core-model:test :core-mcap:test :core-ai:test :core-lerobot:test :protocol-foxglove:test :protocol-mavlink:test :protocol-zenoh:test :hardware-link:test :hardware-servo:test

# Build Android Debug APK, R8-minified Release APK, and Google Play AAB
./gradlew :app:assembleDebug :app:assembleRelease :app:bundleRelease

# Optional: generate a 4096-bit RSA upload keystore for Play Console
./scripts/gen_release_keystore.sh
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
