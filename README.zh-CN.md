<div align="center">

<img src="docs/assets/icon-512.png" width="128" height="128" alt="NodeDeck Logo" />

# NodeDeck

**把任意一台 Android 手机（免 Root），变成机器人边缘大脑、6-DoF VIO 里程计与具身智能数采盒。**

`eu.w0x7ce.nodedeck` · 免 Root · 100% 本地与局域网优先

[![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Android](https://img.shields.io/badge/Android-8.0%E2%80%9315_(API_26%E2%80%9335)-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Protocols](https://img.shields.io/badge/Protocols-Foxglove_%7C_ROS2_%7C_MAVLink_v2_%7C_Zenoh-00E5FF)](#核心特性)
[![Datasets](https://img.shields.io/badge/Datasets-MCAP_v0_%7C_LeRobot_v2.1_Parquet-00E676)](#核心特性)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

[English](README.md) · **简体中文**

</div>

---

## 核心特性

- **视觉与 6-DoF 空间定位**：ARCore 6-DoF 里程计、16-bit 深度图、稀疏点云，非 ARCore 机型**自动降级 CameraX**，彻底避开摄像头独占冲突。
- **统一时间基准与 REP-103**：原生基于 `CLOCK_BOOTTIME`，自动补偿旧安卓机 `MONOTONIC_UNKNOWN` 时钟漂移；内置 4 种装机姿态与 `/tf_static` 自动发布。
- **高频全传感与设备健康**：200–400 Hz 未校准/融合 IMU、地磁、气压计、**多源融合 GNSS（GPS + Network + Fused + 卫星颗数）**、电池电量/电压/电流/温度/SoC 热状态/Wi-Fi RSSI/剩余存储（均在首页实时显示）。
- **双路图像与视频推流（原始 + AI 识别叠加）**：
  - 原始画面与硬件 `MediaCodec` H.264：`/camera/rgb/compressed`、`/camera/rgb/h264`
  - 识别标注叠加画面与 H.264：`/vision/image_annotated/compressed`、`/vision/video_annotated/h264`
  - **浏览器免装软件直看**：`http://<手机IP>:8766/stream/raw.mjpg` & `/stream/annotated.mjpg`
- **端侧 AI（APK 零权重膨胀，手机端按需下载）**：内置官方 MediaPipe Pose/Hand 一键下载（含进度条/取消/删除）与自定义 `.onnx`/`.task` URL 直链下载 + 本地文件导入；支持 **YOLO11/v8 + 3D 深度反投影**、**纯 Kotlin ArUco `DICT_4X4_50` 6-DoF** 与闭环 **视觉伺服 `/cmd_vel`**。
- **全协议并发互通**：**Foxglove WebSocket v1（`:8765` 双向遥操）** + Python **ROS 2 桥接** + **MAVLink v2（PX4/ArduPilot/QGC）** + **Zenoh（REST+SSE / LAN TCP/UDP）**。
- **多链路硬件控车与安全锁**：支持 **Wi-Fi UDP / TCP、USB-OTG 串口、BLE UART、Loopback**；支持 JSON-Lines 与 Binary CRC16-CCITT；内置 **飞特 STS3215 / Dynamixel Protocol 2.0 总线舵机直控**、蓝牙/USB 手柄 `/joy`、速度限幅、**Watchdog 断联急停**与醒目红色 **E-STOP**。
- **零锁定标准数据集**：零 JNI 纯 Kotlin **MCAP v0** 流式录制 + **LeRobot v2.1**（纯 Kotlin Apache Parquet + MP4 + `meta/` + `.zip`）一键导出 + **双机局域网 NTP 4-时间戳同步录制（UDP `:8767`）**。
- **商业化与上架就绪**：Google Play Billing v7（月度订阅 + 永久买断）、R8 混淆压缩、4096-bit 上传密钥生成脚本与中英双语本地隐私政策。

---

## 系统架构图

```mermaid
flowchart TB
    subgraph PHONE["Android 手机 (eu.w0x7ce.nodedeck · 免 Root)"]
        S["SensorHub\n200-400Hz IMU · 地磁 · 气压\nGNSS (GPS+Net+Fused) · 电量"]
        V["VisionCaptureEngine\nARCore 6-DoF/Depth -> CameraX\nMediaCodec H.264 + MP4 录轨"]
        AI["端侧 AI 与按需模型下载\nONNX YOLO11 + Depth3D\nMediaPipe 骨骼 · ArUco 6-DoF\n视觉伺服闭环"]
        UI["5-Tab OLED 纯黑仪表盘\n虚拟摇杆 · 手柄 /joy · 红色 E-STOP"]

        BUS["NodeBus (:core-model)\nCLOCK_BOOTTIME 同步 · REP-103 变换 · E-STOP 钳位"]

        FG["Foxglove WS v1 (:8765)"]
        HTTP["LAN HTTP (:8766)\n数据下载 & MJPEG 实时预览"]
        MAV["MAVLink v2 (UDP/TCP/串口)"]
        ZEN["Zenoh (REST+SSE / TCP / UDP)"]
        REC["MCAP v0 + LeRobot v2.1\nParquet + MP4 + ZIP"]
        SYNC["双机同步 (:8767)\nNTP 四时间戳对时"]
        HW["HardwareLink + Watchdog\nWi-Fi / USB-OTG / BLE"]
        SRV["总线舵机\n飞特 STS3215 / Dynamixel P2"]
    end

    S --> BUS
    V --> BUS
    V --> AI --> BUS
    UI --> BUS
    BUS --> FG & HTTP & MAV & ZEN & REC & HW & SRV
    SYNC <--> REC
```

---

## 快速开始

```bash
# 运行全部 9 个纯 Kotlin 模块单元测试（41/41 通过）
./gradlew :core-model:test :core-mcap:test :core-ai:test :core-lerobot:test \
  :protocol-foxglove:test :protocol-mavlink:test :protocol-zenoh:test \
  :hardware-link:test :hardware-servo:test

# 构建 Debug APK、R8 Release APK 和 Google Play AAB
./gradlew :app:assembleDebug :app:assembleRelease :app:bundleRelease

# 安装到真机（Android 8.0+）
adb install -r app/build/outputs/apk/debug/app-debug.apk

# USB 直连转发（无 Wi-Fi 也可联调）
adb forward tcp:8765 tcp:8765 && adb forward tcp:8766 tcp:8766
```

- **Foxglove Studio**：连接 `ws://<手机IP>:8765`
- **浏览器实时看原始画面**：`http://<手机IP>:8766/stream/raw.mjpg`
- **浏览器实时看 AI 标注画面**：`http://<手机IP>:8766/stream/annotated.mjpg`
- **一键下载 `.mcap` / LeRobot `.zip`**：`http://<手机IP>:8766`
- **ESP32 伴侣固件**：见 [firmware/esp32_nodedeck/](firmware/esp32_nodedeck/)
- **ROS 2 / Zenoh / MAVLink Python 桥接**：见 [tools/ros2_bridge/nodedeck_bridge.py](tools/ros2_bridge/nodedeck_bridge.py)
- **隐私政策**：见 [docs/PRIVACY.md](docs/PRIVACY.md)

## 开源协议

基于 [MIT License](LICENSE) 发布。
