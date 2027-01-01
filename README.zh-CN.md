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

## 实机截图与功能导览

以下截图全部直接采集自 **Android 15 真机（NodeDeck v2.0.0）** 在线运行态（纯黑 OLED 低功耗界面，实时开启原始 + AI 标注双路图像与 H.264 视频推流）。

<table>
  <tr>
    <td align="center" width="20%">
      <img src="docs/screenshots/01-overview.png" width="100%" alt="总览页面" /><br/>
      <b>1. 总览</b><br/>
      <sub>启停节点、局域网连接、电量/GPS/气压遥测、MCAP 与 LeRobot v2.1 同步导出</sub>
    </td>
    <td align="center" width="20%">
      <img src="docs/screenshots/02-ai-vision.png" width="100%" alt="AI视觉页面" /><br/>
      <b>2. AI 视觉</b><br/>
      <sub>原始+标注双路 JPEG/H.264、按需模型下载、YOLO11、MediaPipe、ArUco 与视觉伺服</sub>
    </td>
    <td align="center" width="20%">
      <img src="docs/screenshots/03-protocols.png" width="100%" alt="协议页面" /><br/>
      <b>3. 协议</b><br/>
      <sub>Foxglove WS v1 (:8765)、HTTP 下载/MJPEG (:8766)、MAVLink v2 与 Zenoh 桥接</sub>
    </td>
    <td align="center" width="20%">
      <img src="docs/screenshots/04-teleop.png" width="100%" alt="控车页面" /><br/>
      <b>4. 控车与舵机</b><br/>
      <sub>Wi-Fi UDP/TCP、USB-OTG、BLE、20Hz 虚拟摇杆、手柄 /joy、看门狗与总线舵机</sub>
    </td>
    <td align="center" width="20%">
      <img src="docs/screenshots/05-settings.png" width="100%" alt="设置页面" /><br/>
      <b>5. 设置与多语言</b><br/>
      <sub>实时切换中英文、REP-103 装机姿态、ARCore/CameraX、Pro 订阅与隐私说明</sub>
    </td>
  </tr>
</table>

| 页面 | 核心功能说明 |
|---|---|
| **总览 (Overview)** | 一键启停后台节点、快速复制 Foxglove WS 与 HTTP 下载地址、实时监控 **电量/电压/电流/温度/热状态/存储 + GPS 经纬度与卫星数 + 气压高度**、MCAP Episode 录包、**LeRobot v2.1 `.parquet` + `.mp4` + `.zip` 一键导出**及**双机 NTP 同步开停录（UDP `:8767`）**。 |
| **AI 视觉 (AI Vision)** | 独立开关 **原始图/视频**（`/camera/rgb/compressed`、`/h264`）与 **AI 识别叠加图/视频**（`/vision/image_annotated/compressed`、`/video_annotated/h264`），附实时帧计数和浏览器 MJPEG 预览地址；**APK 免内置权重，手机端按需下载 MediaPipe 官方 `.task` 或自定义 `.onnx` 直链**；支持 YOLO11+3D 深度融合、骨骼手势、纯 Kotlin ArUco 6-DoF 自测与闭环视觉伺服 `/cmd_vel`。 |
| **协议 (Protocols)** | 独立配置 **Foxglove WebSocket v1**（支持双向反向 `/cmd_vel` 遥操）、**MAVLink v2**（UDP / TCP / 串口回调直连 PX4/ArduPilot/QGC）、**Zenoh**（`REST+SSE` / `LAN TCP` / `LAN UDP`，兼容 `nodedeck/` 与 ROS 2 `rt/` 命名空间）及本地录包浏览。 |
| **控车与舵机 (Teleop)** | 支持 **Wi-Fi UDP/TCP、USB-OTG 串口、BLE UART、Loopback** 热切换；支持 JSON-Lines（ESP32/Arduino）与 Binary CRC16-CCITT（STM32）；20Hz 虚拟摇杆 + 蓝牙/USB 手柄 `/joy`（B 键急停）；速度限幅与 Watchdog 超时保护；实时串口 TX/RX 终端；**飞特 STS3215 / Dynamixel P2 总线舵机扫描、30Hz 轮询与滑块直控（急停自动断扭矩）**。 |
| **设置与多语言 (Settings)** | 基于 `NodeDeckLocaleRegistry` 的**实时多语言切换**（跟随系统 / `English` / `简体中文`，零重启不断流）；4 种 REP-103 装机姿态 presets；ARCore → CameraX 降级策略；可选 GNSS 开关；清晰可读的 OLED 低功耗纯黑模式（按钮/双击/返回键/音量键 4 种秒退）；Google Play Billing v7 Pro 卡片与本地隐私声明。 |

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
