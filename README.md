<div align="center">

<img src="docs/assets/icon-512.png" width="128" height="128" alt="NodeDeck Logo" />

# NodeDeck

**Turn any Android phone into a Robotics Brain, 6-DoF VIO Sensor Hub & Embodied AI Data Collector.**

`eu.w0x7ce.nodedeck` · No Root Required · 100% Local & LAN-First

[![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Android](https://img.shields.io/badge/Android-8.0%E2%80%9315_(API_26%E2%80%9335)-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Protocols](https://img.shields.io/badge/Protocols-Foxglove_%7C_ROS2_%7C_MAVLink_v2_%7C_Zenoh-00E5FF)](#multi-protocol-matrix)
[![Datasets](https://img.shields.io/badge/Datasets-MCAP_v0_%7C_LeRobot_v2.1_Parquet-00E676)](#recording--dataset-formats)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

**English** · [简体中文](README.zh-CN.md)

</div>

---

## Why NodeDeck?

Building or testing a mobile robot, open-source arm (**SO-ARM100 / LeRobot**), or MAVLink rover usually requires a Jetson Orin, RealSense depth camera, IMU board, serial adapter, and a Linux laptop just to debug sensors and record datasets.

**NodeDeck** repurposes any spare or active Android phone into a unified, zero-root robotics edge compute node:

- **Vision & 6-DoF VIO** — ARCore 6-DoF odometry, dense 16-bit depth, sparse point cloud (with automatic **CameraX fallback** on non-ARCore phones).
- **Unified `CLOCK_BOOTTIME` & REP-103** — Single monotonic nanosecond clock domain with `MONOTONIC_UNKNOWN` HAL drift calibration and 4 chassis mounting presets.
- **Dual Raw + AI-Annotated Video/Image Streams** — Hardware `MediaCodec` H.264 + JPEG for both raw camera frames and live detection/skeleton/ArUco overlay frames (viewable in Foxglove Studio or **any browser** via MJPEG).
- **On-Demand Edge AI (Zero Weight Bloat)** — APK ships lightweight; download official MediaPipe `.task` models or custom YOLO11n/v8n `.onnx` URLs directly on-device, plus zero-OpenCV pure-Kotlin **ArUco `DICT_4X4_50` 6-DoF** and closed-loop **Visual Servoing**.
- **Speak Every Robotics Protocol Simultaneously** — Foxglove WebSocket v1 (`:8765`, bidirectional `/cmd_vel`), ROS 2 bridge, **MAVLink v2** (PX4/ArduPilot/QGC), and **Zenoh** (REST+SSE & LAN TCP/UDP).
- **Multi-Transport Hardware Control + Safety** — Wi-Fi UDP/TCP, USB-OTG Serial, BLE Nordic UART, **Feetech STS3215 / Dynamixel P2** bus servos, Gamepad `/joy`, speed limits, **Watchdog auto-stop**, and persistent red **E-STOP**.
- **Open Standards Only** — Zero-JNI pure-Kotlin **MCAP v0** streaming recorder + **LeRobot v2.1** (`.parquet` + `.mp4` + `meta/` + `.zip`) exporter + **Multi-Phone LAN NTP Sync** (`UDP :8767`) for synchronized main + wrist camera capture.

---

## Screenshots & Feature Tour

Captured directly from a real **Android 15** device running **NodeDeck v2.0.0** in pure-black OLED mode (`NODE ONLINE`, live dual raw + annotated image/video streams).

<table>
  <tr>
    <td align="center" width="20%">
      <img src="docs/screenshots/01-overview.png" width="100%" alt="Overview Tab" /><br/>
      <b>1. Overview</b><br/>
      <sub>Start/Stop Node, LAN endpoints, Battery/GNSS/Baro telemetry, MCAP &amp; LeRobot v2.1 sync export</sub>
    </td>
    <td align="center" width="20%">
      <img src="docs/screenshots/02-ai-vision.png" width="100%" alt="AI Vision Tab" /><br/>
      <b>2. AI Vision</b><br/>
      <sub>Dual raw &amp; annotated JPEG/H.264 streams, on-demand model downloader, YOLO11, MediaPipe, ArUco &amp; Servo</sub>
    </td>
    <td align="center" width="20%">
      <img src="docs/screenshots/03-protocols.png" width="100%" alt="Protocols Tab" /><br/>
      <b>3. Protocols</b><br/>
      <sub>Foxglove WS v1 (:8765), HTTP files/MJPEG (:8766), MAVLink v2 (PX4/ArduPilot) &amp; Zenoh bridge</sub>
    </td>
    <td align="center" width="20%">
      <img src="docs/screenshots/04-teleop.png" width="100%" alt="Teleop Tab" /><br/>
      <b>4. Teleop &amp; Hardware</b><br/>
      <sub>Wi-Fi UDP/TCP, USB-OTG, BLE UART, 20Hz joystick, gamepad /joy, Watchdog &amp; Bus Servos</sub>
    </td>
    <td align="center" width="20%">
      <img src="docs/screenshots/05-settings.png" width="100%" alt="Settings Tab" /><br/>
      <b>5. Settings &amp; i18n</b><br/>
      <sub>Live Language Switcher (en/zh-CN), REP-103 mounts, ARCore/CameraX fallback, Pro &amp; privacy</sub>
    </td>
  </tr>
</table>

| Tab | What You Can Do |
|---|---|
| **Overview** | One-tap node start/stop, copyable Foxglove WS & HTTP download URLs, live battery/voltage/current/temp/thermal/storage + GNSS + barometer telemetry, MCAP episode recording, **LeRobot v2.1 ZIP export** (`.parquet` + `.mp4` + `meta/`), and **multi-phone NTP sync** (`UDP :8767`). |
| **AI Vision** | Independently toggle **Raw** (`/camera/rgb/compressed` & `/h264`) and **AI-Annotated** (`/vision/image_annotated/compressed` & `/video_annotated/h264`) streams with live counters and browser MJPEG links; **download official MediaPipe `.task` models or custom `.onnx` URLs on-demand** (zero weight bloat in APK); run YOLO11 + Depth3D, Pose-17/Hand-21 gestures, pure-Kotlin ArUco 6-DoF, and closed-loop Visual Servoing. |
| **Protocols** | Independently configure **Foxglove WebSocket v1** (with bidirectional `clientPublish` for `/cmd_vel`), **MAVLink v2** (UDP/TCP/Serial callback), and **Zenoh** (`REST+SSE` / `LAN TCP` / `LAN UDP` with `nodedeck/` and ROS 2 `rt/` key profiles), plus browse recorded files. |
| **Teleop & Hardware** | Hot-swap between **Wi-Fi UDP / TCP, USB-OTG Serial, BLE Nordic UART, and Loopback**; switch JSON-Lines (ESP32/Arduino) or Binary CRC16-CCITT (STM32); drive via 20 Hz virtual joystick or Bluetooth/USB gamepad (`/joy`); adjust Watchdog & speed clamps; inspect raw TX/RX logs; scan & control **Feetech STS3215 / Dynamixel P2** bus servos (auto torque-off on E-STOP). |
| **Settings & i18n** | Instant registry-driven **Language Switcher** (`System` / `English` / `简体中文`, zero restart); 4 physical REP-103 mount presets; ARCore → CameraX fallback selector; optional GNSS toggle; OLED low-power mode (4 instant exit triggers: button, double-tap, back key, volume keys); Google Play Billing v7 Pro status; local-first privacy summary. |

---

## System Architecture

```mermaid
flowchart TB
    subgraph PHONE["Android Device (eu.w0x7ce.nodedeck, No Root)"]
        direction TB
        subgraph PRODUCERS["Perception, Sensing & Control Inputs"]
            S["SensorHub\n200-400Hz IMU · Mag · Baro\nGNSS (GPS+Net+Fused) · Battery"]
            V["VisionCaptureEngine\nARCore 6-DoF/Depth -> CameraX\nMediaCodec H.264 + MP4 Muxer"]
            AI["Edge AI Pipeline\nONNX YOLO11 + Depth3D\nMediaPipe Pose/Hand · ArUco\nVisual Servo + On-Demand Downloader"]
            JOY["Input & UI\n5-Tab OLED Compose UI\nVirtual Joystick · Gamepad /joy\nPersistent Red E-STOP"]
        end

        BUS["NodeBus (:core-model)\nCLOCK_BOOTTIME Sync · REP-103 Transforms · E-STOP Clamping"]

        subgraph SINKS["Protocol Bridges, Recorders & Hardware Layer"]
            FG["Foxglove WS v1 (:8765)\nBidirectional clientPublish"]
            HTTP["LAN HTTP Server (:8766)\n.mcap / .zip Download\nLive /stream/raw & annotated.mjpg"]
            MAV["MAVLink v2\nUDP / TCP / Serial Callback"]
            ZEN["Zenoh\nREST+SSE · LAN TCP/UDP\nNodeDeck & ROS2 rt/ Profiles"]
            REC["MCAP v0 + LeRobot v2.1\nPure-Kotlin Chunk/CRC32\nPure-Kotlin Apache Parquet"]
            SYNC["Multi-Node Sync (:8767)\nNTP 4-Timestamp Offset\nSynced Start/Stop Episodes"]
            HW["HardwareLink + Safety\nWi-Fi UDP/TCP · USB-OTG · BLE\nJSON-Lines / Binary CRC16\nWatchdog Timeout Auto-Stop"]
            SRV["ServoBusManager\nFeetech STS3215\nDynamixel Protocol 2.0\nE-STOP Torque-Off"]
        end
    end

    S --> BUS
    V --> BUS
    V --> AI
    AI --> BUS
    JOY --> BUS

    BUS --> FG
    BUS --> HTTP
    BUS --> MAV
    BUS --> ZEN
    BUS --> REC
    BUS --> HW
    BUS --> SRV
    SYNC <--> REC

    FG <--> PC["Foxglove Studio / Lichtblick\nROS 2 Bridge (Python)"]
    HTTP --> WEB["Browser / curl\nOne-click Datasets & MJPEG"]
    MAV <--> FC["PX4 / ArduPilot / QGroundControl"]
    ZEN <--> ZD["zenohd / zenoh-bridge-ros2dds"]
    HW <--> MCU["ESP32 / STM32 / Arduino"]
    SRV <--> ARM["SO-ARM100 / LeRobot Arm"]
```

---

## Multi-Module Repository Structure

| Module / Path | Responsibility |
|---|---|
| `:core-model` | Unified `CLOCK_BOOTTIME` clock sync (`TimeSyncClock`), REP-103 transforms (`Rep103Transform`, 4 mount presets), canonical Topic/Schema catalog, and lock-free `NodeBus` with E-STOP clamping |
| `:core-mcap` | Pure-Kotlin zero-JNI **MCAP v0** streaming binary writer (Header, Schema, Channel, Chunk, MessageIndex, ChunkIndex, Statistics, Metadata, SummaryOffset, DataEnd, Footer with IEEE CRC-32) + episode sidecar manifest |
| `:core-ai` | Pure-Kotlin YOLO11/v8 tensor decoder + NMS + IoU multi-object tracker, 16-bit depth 3D back-projection (`/vision/objects_3d`), **ArUco `DICT_4X4_50` 6-DoF detector**, and closed-loop `VisualServoController` |
| `:core-lerobot` | Zero-dependency pure-Kotlin **Apache Parquet** binary writer (Thrift `TCompactProtocol`), **LeRobot v2.1** dataset exporter (`.parquet` + `.mp4` + `meta/` + `.zip`), and **Multi-Phone LAN NTP Sync** (`UDP :8767`) |
| `:protocol-foxglove` | Built-in `foxglove.websocket.v1` server (`:8765`, bidirectional `/cmd_vel`) + LAN HTTP server (`:8766`, dataset browser & live MJPEG raw/annotated streams) |
| `:protocol-mavlink` | Pure-Kotlin **MAVLink v2** codec (X.25 CRC16 + `CRC_EXTRA`, zero-trim) for `HEARTBEAT`, `ATTITUDE`, `HIGHRES_IMU`, `VISION_POSITION_ESTIMATE`, `ODOMETRY`, `SET_POSITION_TARGET_LOCAL_NED`, `MANUAL_CONTROL`, `COMMAND_LONG` |
| `:protocol-zenoh` | **Zenoh** adapter supporting `zenoh-plugin-rest` (HTTP `PUT` + SSE `/cmd_vel`) and compact framed LAN TCP/UDP streaming (`nodedeck/<id>/...` & ROS 2 `rt/...` profiles) |
| `:hardware-link` | Hot-swappable `HardwareTransport` (Wi-Fi UDP/TCP, USB-OTG Serial, BLE NUS, Loopback), JSON-Lines & Binary CRC16-CCITT codecs, and `SafetyController` (speed clamp + Watchdog + E-STOP) |
| `:hardware-servo` | **Feetech STS3215 (SCServo)** and **Dynamixel Protocol 2.0** (CRC16 lookup + byte-stuffing + `SYNC_WRITE`) bus servo drivers with scanning, 30–50 Hz `/joint_states` polling, and E-STOP torque-off |
| `:app` | Android 8.0–15 (`minSdk 26`, `targetSdk 35`) Foreground Service, `SensorHub`, ARCore/CameraX engine, `MediaCodec` H.264/MP4, ONNX Runtime, MediaPipe, On-Demand Model Downloader, Annotated Dual-Stream Renderer, Google Play Billing v7, R8 Release signing, and 5-tab OLED Compose UI |
| `firmware/esp32_nodedeck/` | Ready-to-flash ESP32 differential-drive firmware (USB Serial + Wi-Fi UDP `:9000` + 500 ms hardware Watchdog) |
| `tools/ros2_bridge/` | Standalone Python bridge (`nodedeck_bridge.py`) for Foxglove WS → ROS 2, Zenoh LAN TCP → `eclipse-zenoh`, and MAVLink v2 UDP inspection |
| `tools/mcap_verify.py` | Pure Python 3 stdlib MCAP v0 spec & CRC-32 validator |
| `tools/parquet_verify.py` | Pure Python 3 stdlib Apache Parquet & Thrift Compact Protocol validator |
| `scripts/gen_release_keystore.sh` | Generates a 4096-bit RSA Google Play upload keystore and gitignored `keystore.properties` |
| `docs/PRIVACY.md` | Bilingual Google Play Data Safety local-only privacy policy |

---

## Key Topics & Schemas

| Domain | Topics | Format / Notes |
|---|---|---|
| **Vision (Raw)** | `/camera/rgb/compressed`, `/camera/rgb/h264`, `/camera/rgb/camera_info`, `/camera/depth/image_raw` | `foxglove.CompressedImage` (JPEG), `foxglove.CompressedVideo` (H.264 Annex-B), 16-bit depth (`16UC1`) |
| **Vision (AI Annotated)** | `/vision/image_annotated/compressed`, `/vision/video_annotated/h264` | Live boxes, `#track_id`, 3D depth, Pose/Hand skeleton, ArUco quads & HUD |
| **Spatial / VIO** | `/arcore/odom`, `/arcore/pose`, `/arcore/point_cloud`, `/tf`, `/tf_static` | REP-103 right-handed (`+X` forward, `+Y` left, `+Z` up) |
| **Inertial & Env** | `/imu/data_raw`, `/imu/data`, `/imu/mag`, `/env/barometer`, `/gnss/fix`, `/device/status` | 200–400 Hz IMU, GPS+Network+Fused GNSS with satellite count, battery/thermal/RSSI/storage |
| **Edge AI** | `/vision/detections`, `/vision/objects_3d`, `/vision/keypoints`, `/vision/aruco` | YOLO11n/v8n, 3D depth projection, MediaPipe Pose-17 / Hand-21, ArUco `DICT_4X4_50` |
| **Control & Hardware** | `/cmd_vel`, `/joint_commands`, `/joint_states`, `/wheel_odom`, `/robot/telemetry`, `/serial/tx_raw`, `/serial/rx_raw`, `/joy`, `/episode/meta` | Watchdog-guarded motion, bus servo feedback, gamepad teleop, episode markers |

---

## Quick Start

### 1. Build & Run All Tests

```bash
# Run all 41 unit & protocol integration tests across 9 pure-Kotlin modules
./gradlew :core-model:test :core-mcap:test :core-ai:test :core-lerobot:test \
  :protocol-foxglove:test :protocol-mavlink:test :protocol-zenoh:test \
  :hardware-link:test :hardware-servo:test

# Build Debug APK, R8-minified Release APK, and Google Play App Bundle (AAB)
./gradlew :app:assembleDebug :app:assembleRelease :app:bundleRelease

# Install onto a connected Android 8.0+ device
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 2. Connect Immediately (Zero Extra Software Required for Preview)

| Target | URL / Command |
|---|---|
| **Foxglove Studio / Lichtblick** | `ws://<phone-ip>:8765` |
| **Live Browser Raw Camera (MJPEG)** | `http://<phone-ip>:8766/stream/raw.mjpg` |
| **Live Browser AI Annotated Stream** | `http://<phone-ip>:8766/stream/annotated.mjpg` |
| **Download `.mcap` & LeRobot `.zip`** | `http://<phone-ip>:8766` |
| **Python ROS 2 / Zenoh / MAVLink Bridge** | `python3 tools/ros2_bridge/nodedeck_bridge.py --mode foxglove --url ws://<phone-ip>:8765` |
| **Verify `.mcap` Recording** | `python3 tools/mcap_verify.py recording.mcap` |
| **Verify LeRobot `.parquet`** | `python3 tools/parquet_verify.py episode_000000.parquet` |

*(Over USB without Wi-Fi: run `adb forward tcp:8765 tcp:8765 && adb forward tcp:8766 tcp:8766` and use `127.0.0.1`.)*

---

## Release Signing & Monetization

```bash
# Generate a 4096-bit RSA upload keystore + gitignored keystore.properties
./scripts/gen_release_keystore.sh
./gradlew :app:bundleRelease
```

Play Billing v7 product IDs (`eu.w0x7ce.nodedeck` namespace):
- `eu.w0x7ce.nodedeck.pro.monthly` (Monthly Subscription)
- `eu.w0x7ce.nodedeck.pro.lifetime` (One-Time Lifetime Unlock)

---

## Safety & Privacy

- **Hardware-First Safety**: Watchdog auto-stop on missed `/cmd_vel`, speed clamping, latching red **E-STOP** (instant zero velocity + servo torque-off, requires confirmation to release), and OLED low-power mode with 4 instant exit triggers (button, double-tap, back key, volume keys).
- **100% Local / LAN-Only**: Camera frames, IMU, GNSS, and datasets stay on-device or on your user-initiated LAN endpoints. Zero cloud telemetry or analytics. See [docs/PRIVACY.md](docs/PRIVACY.md).

## License

Released under the [MIT License](LICENSE).
