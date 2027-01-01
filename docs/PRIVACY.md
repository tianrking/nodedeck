# Privacy Policy / 隐私政策 — NodeDeck

**Application**: NodeDeck (`eu.w0x7ce.nodedeck`)  
**Effective Date / 生效日期**: 2027-01-01  
**Processing Model / 数据处理模式**: 100% On-Device & User-Initiated Local Network (LAN) Only / 100% 端侧本地处理与用户主动发起的局域网直连

[English](#english-privacy-policy) | [简体中文](#简体中文隐私政策)

---

<a id="english-privacy-policy"></a>
## English Privacy Policy

### 1. Core Commitment: Local-Only, Zero Cloud Telemetry
NodeDeck (`eu.w0x7ce.nodedeck`) is a robotics sensor hub, MCAP data recorder, and hardware link tool designed to operate **entirely on your Android device and your local network**.

- **Zero Cloud Servers**: The developer does not operate any cloud backend, account system, or remote telemetry ingestion server for NodeDeck.
- **Zero Analytics or Ads**: NodeDeck contains **no** third-party analytics SDKs, crash-reporting trackers, advertising SDKs, or user profiling libraries.
- **Zero Background Uploads**: Sensor streams, camera frames, poses, logs, and MCAP files never leave your device unless **you** explicitly start a local network stream (Foxglove WebSocket, Zenoh LAN TCP, MAVLink UDP, or ESP32 UDP) to an IP/port you configure, or manually export/share a locally saved `.mcap` recording.

### 2. Google Play Data Safety Summary

| Data Safety Category | Declaration |
| --- | --- |
| Data collected by developer | **None** |
| Data shared with third parties | **None** |
| Cloud storage / remote sync | **None** |
| Account creation / login required | **No** |
| Local recordings & exports | Stored solely on user-controlled device storage; deleted whenever you delete the files or uninstall the app |

### 3. Permissions & Minimal Purpose Disclosure
NodeDeck requests only the minimum Android permissions required for the robotics features you choose to enable:

1. **Camera (`android.permission.CAMERA`)**
   - *Purpose*: Capturing RGB/depth frames, running ARCore visual-inertial odometry (VIO), performing optional on-device vision inference, recording local `.mcap` datasets, and streaming to your own local workstation over LAN when you enable streaming.
   - *Data handling*: Processed strictly in device memory, local storage (when recording), or sent directly to your user-specified LAN client. Never sent to the developer or any third party.

2. **Bluetooth (`android.permission.BLUETOOTH_SCAN`, `android.permission.BLUETOOTH_CONNECT`)**
   - *Purpose*: Discovering and connecting to user-selected Bluetooth Low Energy (BLE) robot controllers, Nordic UART Service (NUS) bridges, or telemetry peripherals.
   - *Data handling*: Used strictly for direct peer-to-peer robot communication. NodeDeck sets `neverForLocation` on BLE scanning where supported and does not collect or infer location from Bluetooth scans.

3. **Precise Location (`android.permission.ACCESS_FINE_LOCATION`, Optional)**
   - *Purpose*: Requested **only** if you explicitly enable the GNSS sensor node (`/gnss/fix`) to log or stream robot GPS coordinates during field robotics sessions.
   - *Data handling*: Disabled by default. When enabled by you, coordinates are written only to your local MCAP file or local LAN stream while an active foreground session is running. Never transmitted to the developer.

4. **USB Host (`android.hardware.usb.host`)**
   - *Purpose*: Direct USB-OTG serial communication with microcontrollers and flight/motor controllers you physically attach (e.g., ESP32, STM32, Arduino, FTDI, CP210x, CH340, CDC-ACM).
   - *Data handling*: Local wired serial I/O only.

5. **Local Network & Foreground Service (`INTERNET`, `ACCESS_WIFI_STATE`, `FOREGROUND_SERVICE`)**
   - *Purpose*: Running local LAN servers/clients (Foxglove WebSocket, Zenoh TCP, MAVLink UDP, ESP32 UDP) on your Wi-Fi/hotspot and keeping sensor recording alive reliably when the screen locks or switches apps.
   - *Data handling*: NodeDeck makes no unsolicited outbound Internet requests.

### 4. Data Retention & User Control
- All MCAP recordings, episode metadata, and app settings remain exclusively on your device.
- You can inspect, export, or permanently delete any recording at any time from within NodeDeck or your device file manager. Uninstalling NodeDeck removes all app-private configuration and data.

### 5. Children's Privacy
NodeDeck does not collect personal information from any user, including children under the age of 13 (or the applicable age of digital consent in your jurisdiction).

### 6. Changes & Contact
If this policy is updated (for example, when adding a new local sensor capability), the updated version will be published in the project repository and bundled with app releases. For privacy questions, please open an issue on the NodeDeck open-source repository or contact the developer via the Google Play store listing support email.

---

<a id="简体中文隐私政策"></a>
## 简体中文隐私政策

### 1. 核心承诺：100% 本地处理，零云端遥测
NodeDeck（`eu.w0x7ce.nodedeck`）是一款面向机器人开发的端侧传感器中枢、MCAP 数据录制与硬件直连工具，**完全在您的 Android 设备与本地局域网内运行**。

- **零云端服务器**：开发者不运营任何用于收集、存储或同步 NodeDeck 数据的云端后端或账号系统。
- **零第三方统计与广告**：应用内**不包含**任何第三方数据分析 SDK、广告 SDK、行为追踪或隐蔽崩溃上报组件。
- **零后台上传**：除非您**主动**开启局域网推流（Foxglove WebSocket、Zenoh 局域网 TCP、MAVLink UDP 或 ESP32 UDP）到您自行指定的局域网地址，或手动导出本地 `.mcap` 文件，否则任何图像、传感器、位姿与日志数据均不会离开您的设备。

### 2. Google Play 数据安全（Data Safety）声明摘要

| 数据安全项目 | 声明 |
| --- | --- |
| 开发者收集的数据 | **无（0 收集）** |
| 与第三方共享的数据 | **无（0 共享）** |
| 云端存储 / 远程同步 | **无** |
| 是否需要注册或登录账号 | **否** |
| 本地录制文件与导出 | 仅保存在用户可控的本机存储中，可随时手动删除或随卸载一并清除 |

### 3. 最小权限清单与用途说明
NodeDeck 仅在您启用对应机器人功能时申请所需的最小 Android 权限：

1. **相机权限（`android.permission.CAMERA`）**
   - **用途**：采集 RGB/深度画面、运行 ARCore 视觉惯性里程计（VIO）、执行端侧视觉推理、录制本地 `.mcap` 数据集，以及在您主动开启时向局域网工作站推流。
   - **处理方式**：仅在设备内存、本地录制文件或您指定的局域网端点中流转，绝不上传至开发者或第三方服务器。

2. **蓝牙权限（`android.permission.BLUETOOTH_SCAN`、`android.permission.BLUETOOTH_CONNECT`）**
   - **用途**：扫描并连接由您选择的 BLE 机器人控制器、Nordic UART Service（NUS）透传模块或遥测外设。
   - **处理方式**：仅用于点对点硬件通信；在支持的 Android 版本中声明 `neverForLocation`，不借助蓝牙扫描收集或推算地理位置。

3. **精确位置权限（`android.permission.ACCESS_FINE_LOCATION`，可选）**
   - **用途**：**仅当您主动开启** GNSS 传感器节点（`/gnss/fix`）用于室外机器人定位录制或局域网推流时才会申请。
   - **处理方式**：默认关闭；开启后仅在前台服务运行期间写入本地 MCAP 文件或您指定的局域网流，绝不发送给开发者。

4. **USB Host 权限（`android.hardware.usb.host`）**
   - **用途**：通过 USB-OTG 与您物理连接的微控制器或电控/飞控板（如 ESP32、STM32、Arduino、FTDI、CP210x、CH340、CDC-ACM）进行串口通信。
   - **处理方式**：纯本地有线串口数据交互。

5. **局域网与前台服务权限（`INTERNET`、`ACCESS_WIFI_STATE`、`FOREGROUND_SERVICE`）**
   - **用途**：在本地 Wi-Fi 或热点中运行 Foxglove WebSocket、Zenoh TCP、MAVLink UDP、ESP32 UDP 服务，并确保熄屏或切后台时传感器录制不中断。
   - **处理方式**：应用不会发起任何未经用户触发的公网访问。

### 4. 数据保留与删除
- 所有 MCAP 录制文件、Episode 元数据与配置均完全保留在您的设备本地。
- 您可随时在应用内或系统文件管理器中导出、清空或删除本地录制文件；卸载应用即会清除全部应用私有数据。

### 5. 儿童隐私保护
NodeDeck 不向任何用户（包括未满 13 周岁或您所在司法辖区法定年龄的儿童）收集任何个人身份信息。

### 6. 政策更新与联系方式
若因新增本地传感器能力而修订本隐私政策，更新版本将随开源代码仓库及应用发布同步说明。如有任何隐私相关疑问，请通过 NodeDeck 开源仓库 Issue 或 Google Play 应用商店页面列出的开发者支持邮箱与我们联系。
