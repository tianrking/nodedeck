package eu.w0x7ce.nodedeck.android.i18n

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Strongly-typed, zero-reflection UI string contract for NodeDeck.
 * To add a new language (e.g. Japanese, German, Korean, Spanish):
 *   1. Define a `NodeDeckStrings` instance (e.g. `JapaneseStrings`).
 *   2. Register it in `NodeDeckLocaleRegistry.register(LanguagePack("ja", "日本語", "Japanese", JapaneseStrings))`.
 *   3. Add `res/values-ja/strings.xml` and list `ja` in `res/xml/locales_config.xml`.
 */
data class NodeDeckStrings(
    // Common
    val online: String,
    val standby: String,
    val active: String,
    val idle: String,
    val off: String,
    val on: String,
    val copy: String,
    val copied: String,
    val cancel: String,
    val confirm: String,
    val delete: String,
    val download: String,
    val apply: String,
    val connect: String,
    val disconnect: String,
    val connected: String,
    val disconnected: String,
    val ready: String,

    // Top bar & E-STOP
    val estopButton: String,
    val estopActiveLabel: String,
    val estopBannerTitle: String,
    val estopReleaseAction: String,
    val estopDialogTitle: String,
    val estopDialogBody: String,
    val estopDialogConfirm: String,
    val oledToggleDesc: String,

    // OLED Overlay
    val oledHeader: String,
    val oledNodeOnline: String,
    val oledNodeStandby: String,
    val oledEstopTrigger: String,
    val oledEstopRelease: String,
    val oledExitButton: String,
    val oledExitHint: String,

    // Bottom Tabs
    val tabOverview: String,
    val tabAiVision: String,
    val tabProtocols: String,
    val tabTeleop: String,
    val tabSettings: String,

    // Overview Tab
    val nodeRuntimeTitle: String,
    val startNode: String,
    val stopNode: String,
    val oledLowPowerShort: String,
    val lanQuickConnect: String,
    val foxgloveWsLabel: String,
    val httpDownloadLabel: String,
    val clientsCountFmt: String,
    val filesCountFmt: String,
    val mcapCardTitle: String,
    val mcapIdle: String,
    val taskDescLabel: String,
    val startRec: String,
    val stopSaveRec: String,
    val discardRec: String,
    val poseAndImuTitle: String,
    val topicMonitorTitle: String,
    val noTopicsYet: String,
    val healthCardTitle: String,
    val batteryCollecting: String,
    val batteryFmt: String,
    val gpsFixFmt: String,
    val gpsWaiting: String,
    val gpsOffHint: String,
    val baroFmt: String,
    val leRobotCardTitle: String,
    val leRobotFramesFmt: String,
    val leRobotSubtitle: String,
    val exportZip: String,
    val multiSyncTitle: String,
    val multiSyncSubFmt: String,
    val peerIpLabel: String,
    val pingSyncBtn: String,
    val syncedStartBtn: String,
    val syncedStopBtn: String,

    // AI Vision Tab
    val dualStreamTitle: String,
    val publishRawTitle: String,
    val publishRawSub: String,
    val publishAnnTitle: String,
    val publishAnnSub: String,
    val h264EnableTitle: String,
    val h264EnableSub: String,
    val browserPreviewHeader: String,
    val modelCenterTitle: String,
    val modelCenterDesc: String,
    val reloadModelBtn: String,
    val customUrlHeader: String,
    val downloadCustomBtn: String,
    val onnxCardTitle: String,
    val onnxEnableTitle: String,
    val onnxEnableSub: String,
    val nnapiTitle: String,
    val nnapiSub: String,
    val importOnnxBtn: String,
    val mediapipeCardTitle: String,
    val poseEnableTitle: String,
    val poseEnableSub: String,
    val handEnableTitle: String,
    val handEnableSub: String,
    val importPoseBtn: String,
    val importHandBtn: String,
    val arucoCardTitle: String,
    val arucoEnableTitle: String,
    val arucoEnableSub: String,
    val markerSizeLabel: String,
    val arucoSelfTestBtn: String,
    val servoLoopTitle: String,
    val servoLoopEnableTitle: String,
    val servoLoopEnableSubFmt: String,
    val targetModeYolo: String,
    val targetModeAruco: String,
    val targetClassLabel: String,
    val targetArucoIdLabel: String,
    val desiredDistFmt: String,

    // Protocols Tab
    val foxgloveCardTitle: String,
    val mavlinkCardTitle: String,
    val zenohCardTitle: String,
    val recordedFilesTitle: String,
    val refreshBtn: String,

    // Teleop & Servo Tab
    val hwLinkTitle: String,
    val wireProtocolLabel: String,
    val remoteHostLabel: String,
    val remotePortLabel: String,
    val baudRateLabel: String,
    val bleAddrLabel: String,
    val joystickTitle: String,
    val safetyLimitsTitle: String,
    val maxLinearLabel: String,
    val maxAngularLabel: String,
    val watchdogLabel: String,
    val serialMonitorTitle: String,
    val busServoCardTitle: String,
    val servoFeetech: String,
    val servoDynamixel: String,
    val scanServosBtn: String,
    val startPollBtn: String,
    val stopPollBtn: String,
    val torqueOnAllBtn: String,
    val torqueOffAllBtn: String,

    // Settings Tab
    val languageCardTitle: String,
    val languageFollowSystem: String,
    val languageHint: String,
    val mountCardTitle: String,
    val visionBackendTitle: String,
    val sensorTogglesTitle: String,
    val imuToggleTitle: String,
    val imuToggleSub: String,
    val gnssToggleTitle: String,
    val gnssToggleSub: String,
    val oledToggleTitle: String,
    val oledToggleSub: String,
    val proCardTitle: String,
    val proFeatureDesc: String,
    val subscribeFmt: String,
    val lifetimeFmt: String,
    val restorePurchasesBtn: String,
    val devPreviewTitle: String,
    val devPreviewSub: String,
    val privacyCardTitle: String,
    val privacyBody: String,
)

data class LanguagePack(
    val tag: String,
    val nativeName: String,
    val englishName: String,
    val strings: NodeDeckStrings,
)

val EnglishStrings = NodeDeckStrings(
    online = "ONLINE",
    standby = "STANDBY",
    active = "ACTIVE",
    idle = "IDLE",
    off = "OFF",
    on = "ON",
    copy = "Copy",
    copied = "Copied",
    cancel = "Cancel",
    confirm = "Confirm",
    delete = "Delete",
    download = "Download",
    apply = "Apply",
    connect = "Connect",
    disconnect = "Disconnect",
    connected = "Connected",
    disconnected = "Disconnected",
    ready = "READY",

    estopButton = "E-STOP",
    estopActiveLabel = "STOPPED",
    estopBannerTitle = "EMERGENCY STOP ACTIVE — ALL MOTION CLAMPED TO ZERO",
    estopReleaseAction = "Release",
    estopDialogTitle = "Release Emergency Stop?",
    estopDialogBody = "Verify the robot chassis, wheels, and arms are clear before re-enabling motion commands.",
    estopDialogConfirm = "Release E-STOP",
    oledToggleDesc = "OLED Low-Power Mode",

    oledHeader = "NODEDECK · OLED LOW POWER",
    oledNodeOnline = "NODE ONLINE",
    oledNodeStandby = "NODE STANDBY",
    oledEstopTrigger = "E-STOP",
    oledEstopRelease = "E-STOP ACTIVE · Tap to Release",
    oledExitButton = "Exit OLED Low-Power Mode",
    oledExitHint = "Or double-tap anywhere / Back key / Volume keys",

    tabOverview = "Overview",
    tabAiVision = "AI Vision",
    tabProtocols = "Protocols",
    tabTeleop = "Teleop",
    tabSettings = "Settings",

    nodeRuntimeTitle = "Node Runtime",
    startNode = "Start Node",
    stopNode = "Stop Node",
    oledLowPowerShort = "OLED Dim",
    lanQuickConnect = "LAN Quick Connect",
    foxgloveWsLabel = "Foxglove WebSocket (foxglove.websocket.v1)",
    httpDownloadLabel = "HTTP .mcap / LeRobot .zip Downloads",
    clientsCountFmt = "%d clients",
    filesCountFmt = "%d files",
    mcapCardTitle = "MCAP Episode Recorder",
    mcapIdle = "Idle",
    taskDescLabel = "Episode Task Description",
    startRec = "Record",
    stopSaveRec = "Stop & Save",
    discardRec = "Discard",
    poseAndImuTitle = "6-DoF Pose & IMU Telemetry",
    topicMonitorTitle = "Live Topic Rates",
    noTopicsYet = "No active topics yet — tap Start Node above.",
    healthCardTitle = "Battery / GNSS / Barometer",
    batteryCollecting = "Reading device telemetry…",
    batteryFmt = "Battery: %d%% · %d mV · %d mA · %.1f°C\nWi-Fi: %d dBm · Free Storage: %d MB",
    gpsFixFmt = "GNSS (/gnss/fix): %.6f, %.6f\nAlt: %.1fm · Acc: ±%.1fm · Sats: %d",
    gpsWaiting = "GNSS enabled — awaiting fix (GPS + Network/Fused)…",
    gpsOffHint = "GNSS disabled by default (enable /gnss/fix in Settings)",
    baroFmt = "Barometer (/env/barometer): %.2f hPa · Rel Alt: %.2f m",
    leRobotCardTitle = "LeRobot v2.1 Export & Multi-Phone Sync",
    leRobotFramesFmt = "Aligned frames buffered: %d rows",
    leRobotSubtitle = "Includes .parquet + .mp4 + meta/info.json + .zip",
    exportZip = "Export ZIP",
    multiSyncTitle = "Multi-Phone LAN Sync (UDP 8767)",
    multiSyncSubFmt = "Node ID: %s · NTP 4-timestamp ns sync",
    peerIpLabel = "Peer Phone IP",
    pingSyncBtn = "Ping Sync",
    syncedStartBtn = "Synced Record",
    syncedStopBtn = "Synced Stop",

    dualStreamTitle = "Dual-Stream Image & Video (Raw + AI Overlay)",
    publishRawTitle = "Publish Raw Image / Video",
    publishRawSub = "/camera/rgb/compressed (JPEG) + /camera/rgb/h264",
    publishAnnTitle = "Publish AI Annotated Image / Video",
    publishAnnSub = "/vision/image_annotated/compressed + /vision/video_annotated/h264",
    h264EnableTitle = "Hardware MediaCodec H.264",
    h264EnableSub = "Also records synced .mp4 for LeRobot v2.1",
    browserPreviewHeader = "Browser Live MJPEG Preview:",
    modelCenterTitle = "On-Demand Model Downloader",
    modelCenterDesc = "No large weights bundled inside the APK. Download official open-source models on demand and auto-load.",
    reloadModelBtn = "Load / Retry",
    customUrlHeader = "Custom Direct URL (.onnx / .task)",
    downloadCustomBtn = "Download & Auto-Load from URL",
    onnxCardTitle = "ONNX Runtime (YOLO11 / 3D Fusion)",
    onnxEnableTitle = "Object Detection (/vision/detections + objects_3d)",
    onnxEnableSub = "Fuses ARCore 16-bit Depth for 3D coordinates",
    nnapiTitle = "NNAPI Hardware Acceleration",
    nnapiSub = "Lower latency on supported NPU/GPU devices",
    importOnnxBtn = "Import Local .onnx Model (YOLO11n / v8n)",
    mediapipeCardTitle = "MediaPipe Pose & Hand Landmarks",
    poseEnableTitle = "17-pt Body Pose (/vision/keypoints pose_17)",
    poseEnableSub = "Human following & imitation learning",
    handEnableTitle = "21-pt Hand + Gestures (STOP/FORWARD/FOLLOW)",
    handEnableSub = "Open palm stop, index forward, peace follow",
    importPoseBtn = "Import Pose .task",
    importHandBtn = "Import Hand .task",
    arucoCardTitle = "ArUco DICT_4X4_50 6-DoF",
    arucoEnableTitle = "Pure-Kotlin Marker Detector (/vision/aruco)",
    arucoEnableSub = "Direct Y-plane luma processing, zero OpenCV",
    markerSizeLabel = "Size (m)",
    arucoSelfTestBtn = "Test ID=7",
    servoLoopTitle = "Visual Servo Closed-Loop (/cmd_vel)",
    servoLoopEnableTitle = "Auto-Output /cmd_vel",
    servoLoopEnableSubFmt = "Auto-stops after %dms lost target; clamped by E-STOP",
    targetModeYolo = "YOLO Class",
    targetModeAruco = "ArUco ID",
    targetClassLabel = "Target Class (e.g. person / cup / bottle)",
    targetArucoIdLabel = "Target ArUco Marker ID (0..49)",
    desiredDistFmt = "Target Distance: %.2f m",

    foxgloveCardTitle = "Foxglove WebSocket Server",
    mavlinkCardTitle = "MAVLink v2 Bridge",
    zenohCardTitle = "Zenoh Pub/Sub Bridge",
    recordedFilesTitle = "Recorded Files (:8766)",
    refreshBtn = "Refresh",

    hwLinkTitle = "Hardware Link Transport",
    wireProtocolLabel = "Wire Protocol",
    remoteHostLabel = "Target Host / IP",
    remotePortLabel = "Port",
    baudRateLabel = "USB Baud Rate",
    bleAddrLabel = "BLE Device MAC / Name",
    joystickTitle = "Virtual Joystick (/cmd_vel)",
    safetyLimitsTitle = "Safety Limits & Watchdog",
    maxLinearLabel = "Max Linear Speed",
    maxAngularLabel = "Max Angular Speed",
    watchdogLabel = "Watchdog Timeout",
    serialMonitorTitle = "Serial TX/RX Monitor",
    busServoCardTitle = "Bus Servo Control (SO-ARM100 / LeRobot)",
    servoFeetech = "Feetech STS3215",
    servoDynamixel = "Dynamixel P2",
    scanServosBtn = "Scan ID 1..12",
    startPollBtn = "Start 30Hz Poll",
    stopPollBtn = "Stop Poll",
    torqueOnAllBtn = "Torque ON All",
    torqueOffAllBtn = "Torque OFF All",

    languageCardTitle = "Language / 语言",
    languageFollowSystem = "System",
    languageHint = "Registry-driven i18n — switches live with zero restart or stream interruption.",
    mountCardTitle = "Phone Mount Orientation (REP-103)",
    visionBackendTitle = "Vision Backend",
    sensorTogglesTitle = "Sensors & Power",
    imuToggleTitle = "High-Rate IMU (200–400 Hz)",
    imuToggleSub = "Uncalibrated accel/gyro, rotation vector, mag & barometer",
    gnssToggleTitle = "GNSS / GPS (/gnss/fix)",
    gnssToggleSub = "Multi-provider GPS + Network + Fused with satellite count",
    oledToggleTitle = "OLED Ultra-Low-Power Mode",
    oledToggleSub = "Pure black #000000 + legible 18% brightness with E-STOP",
    proCardTitle = "NodeDeck Pro",
    proFeatureDesc = "Unlocks unlimited .mcap recording, LeRobot v2.1 Parquet/MP4 export, custom ONNX/MediaPipe models, bus servos, and multi-phone sync.",
    subscribeFmt = "Sub %s",
    lifetimeFmt = "Lifetime %s",
    restorePurchasesBtn = "Restore Purchases / Sync Play Status",
    devPreviewTitle = "Debug Preview: Unlock Pro",
    devPreviewSub = "Visible in Debug builds only for full local verification",
    privacyCardTitle = "Privacy & Local-First Compliance",
    privacyBody = "• 100% Local & LAN Processing: Camera, IMU, GNSS, and datasets stay on your device or user-initiated LAN endpoints.\n• Zero Cloud Telemetry / Analytics: No third-party tracking SDKs.\n• Minimal Permissions: Camera, BLE, USB, and optional GNSS are requested only for active robotics features.",
)

val ChineseStrings = NodeDeckStrings(
    online = "在线",
    standby = "待机",
    active = "运行中",
    idle = "空闲",
    off = "关闭",
    on = "开启",
    copy = "复制",
    copied = "已复制",
    cancel = "取消",
    confirm = "确认",
    delete = "删除",
    download = "下载",
    apply = "应用",
    connect = "连接",
    disconnect = "断开",
    connected = "已连接",
    disconnected = "未连接",
    ready = "就绪",

    estopButton = "急停 E-STOP",
    estopActiveLabel = "已急停",
    estopBannerTitle = "急停已激活 — 所有运动指令已强制钳位为零",
    estopReleaseAction = "解除急停",
    estopDialogTitle = "确认解除急停 (E-STOP)？",
    estopDialogBody = "重新允许运动输出前，请确认机器人底盘、车轮与机械臂周围环境安全。",
    estopDialogConfirm = "确认解除",
    oledToggleDesc = "OLED 低功耗模式",

    oledHeader = "NODEDECK · OLED 低功耗监控",
    oledNodeOnline = "节点在线",
    oledNodeStandby = "节点待机",
    oledEstopTrigger = "E-STOP 急停",
    oledEstopRelease = "急停已激活 · 点击解除",
    oledExitButton = "退出 OLED 低功耗模式",
    oledExitHint = "也可双击屏幕任意处 / 系统返回键 / 音量键 立即退出",

    tabOverview = "总览",
    tabAiVision = "AI视觉",
    tabProtocols = "协议",
    tabTeleop = "控车",
    tabSettings = "设置",

    nodeRuntimeTitle = "节点运行控制 (Node Runtime)",
    startNode = "启动节点 (Start)",
    stopNode = "停止节点 (Stop)",
    oledLowPowerShort = "低功耗",
    lanQuickConnect = "局域网快速连接 (LAN Quick Connect)",
    foxgloveWsLabel = "Foxglove WebSocket (foxglove.websocket.v1)",
    httpDownloadLabel = "HTTP .mcap / LeRobot .zip 离线下载",
    clientsCountFmt = "%d 客户端",
    filesCountFmt = "%d 文件",
    mcapCardTitle = "MCAP Episode 数据录包",
    mcapIdle = "待录制",
    taskDescLabel = "任务描述 (Episode Task Description)",
    startRec = "开始录制",
    stopSaveRec = "停止保存",
    discardRec = "丢弃",
    poseAndImuTitle = "6-DoF 位姿与 IMU 遥测",
    topicMonitorTitle = "实时 Topic 频率监控",
    noTopicsYet = "暂无活跃话题 — 请先点击上方「启动节点」",
    healthCardTitle = "设备电量 / GPS / 气压实时遥测",
    batteryCollecting = "电池遥测采集中…",
    batteryFmt = "电池: %d%% · %d mV · %d mA · %.1f°C\nWi-Fi: %d dBm · 可用存储: %d MB",
    gpsFixFmt = "GPS (/gnss/fix): %.6f, %.6f\n海拔: %.1fm · 精度: ±%.1fm · 卫星: %d 颗",
    gpsWaiting = "GPS 已开启，等待定位（支持室内 Network/Fused 回退）…",
    gpsOffHint = "GPS 默认关闭（可在「设置」打开 /gnss/fix）",
    baroFmt = "气压 (/env/barometer): %.2f hPa · 相对高度: %.2f m",
    leRobotCardTitle = "LeRobot v2.1 导出 & 双机同步数采",
    leRobotFramesFmt = "已采样对齐帧: %d 行",
    leRobotSubtitle = "含 .parquet + .mp4 + meta/info.json + .zip",
    exportZip = "导出 ZIP",
    multiSyncTitle = "双机局域网多视角同步 (UDP 8767)",
    multiSyncSubFmt = "本机 ID: %s · NTP 四时间戳纳秒级对齐",
    peerIpLabel = "对端手机 IP",
    pingSyncBtn = "对时 Ping",
    syncedStartBtn = "多机同步开录",
    syncedStopBtn = "多机同步停止",

    dualStreamTitle = "双路图像与视频推流 (原始 + 识别叠加)",
    publishRawTitle = "发布原始图像 / 视频",
    publishRawSub = "/camera/rgb/compressed (JPEG) + /camera/rgb/h264",
    publishAnnTitle = "发布 AI 识别标注图像 / 视频",
    publishAnnSub = "/vision/image_annotated/compressed + /vision/video_annotated/h264",
    h264EnableTitle = "启用 MediaCodec H.264 硬件编码",
    h264EnableSub = "同时支持录包同步写 .mp4 (LeRobot v2.1 视频轨)",
    browserPreviewHeader = "浏览器实时预览:",
    modelCenterTitle = "模型按需下载中心（免打包体积）",
    modelCenterDesc = "APK 不内置大模型权重以保持精简；点击即可在手机端按需下载官方开源模型并自动加载。",
    reloadModelBtn = "加载/重下",
    customUrlHeader = "自定义直链下载 (.onnx / .task)",
    downloadCustomBtn = "从 URL 下载并自动加载",
    onnxCardTitle = "ONNX Runtime (YOLO11 / 3D 融合)",
    onnxEnableTitle = "启用目标检测 (/vision/detections + objects_3d)",
    onnxEnableSub = "自动融合 ARCore 16-bit Depth 反投影 3D 坐标",
    nnapiTitle = "启用 NNAPI NPU/GPU 加速",
    nnapiSub = "在支持设备上显著降低推理延迟",
    importOnnxBtn = "导入自定义 .onnx 模型（YOLO11n / v8n）",
    mediapipeCardTitle = "MediaPipe 姿态与手势骨骼",
    poseEnableTitle = "人体 17 点骨骼 (/vision/keypoints pose_17)",
    poseEnableSub = "动作模仿与人体跟随",
    handEnableTitle = "手部 21 点 + 手势控制 (STOP/FORWARD/FOLLOW)",
    handEnableSub = "张掌急停、食指前进、比耶跟随",
    importPoseBtn = "导入 Pose .task",
    importHandBtn = "导入 Hand .task",
    arucoCardTitle = "ArUco DICT_4X4_50 6-DoF 定位",
    arucoEnableTitle = "启用纯 Kotlin 标定板检测 (/vision/aruco)",
    arucoEnableSub = "直接处理 Y 亮度平面，零 OpenCV 依赖，实时解算 6-DoF 位姿",
    markerSizeLabel = "边长 (m)",
    arucoSelfTestBtn = "自测 ID=7",
    servoLoopTitle = "视觉伺服自动追踪闭环 (/cmd_vel)",
    servoLoopEnableTitle = "启用自动输出 /cmd_vel",
    servoLoopEnableSubFmt = "目标丢失超 %dms 自动零速急停；受红色 E-STOP 最高优先钳位",
    targetModeYolo = "YOLO 类别",
    targetModeAruco = "ArUco ID",
    targetClassLabel = "追踪目标类别 (如 person / cup / bottle)",
    targetArucoIdLabel = "追踪 ArUco Marker ID (0..49)",
    desiredDistFmt = "期望距离: %.2f m",

    foxgloveCardTitle = "Foxglove WebSocket 推流服务",
    mavlinkCardTitle = "MAVLink v2 协议桥接",
    zenohCardTitle = "Zenoh 发布/订阅桥接",
    recordedFilesTitle = "已录数据文件 (:8766)",
    refreshBtn = "刷新",

    hwLinkTitle = "下位机硬件传输链路",
    wireProtocolLabel = "线协议",
    remoteHostLabel = "目标主机 / IP",
    remotePortLabel = "端口",
    baudRateLabel = "USB 波特率",
    bleAddrLabel = "BLE 设备 MAC / 名称",
    joystickTitle = "虚拟摇杆 (/cmd_vel)",
    safetyLimitsTitle = "安全限幅与看门狗",
    maxLinearLabel = "最大线速度",
    maxAngularLabel = "最大角速度",
    watchdogLabel = "看门狗超时",
    serialMonitorTitle = "串口 TX/RX 终端监视",
    busServoCardTitle = "总线舵机直控 (SO-ARM100 / LeRobot)",
    servoFeetech = "飞特 STS3215",
    servoDynamixel = "Dynamixel P2",
    scanServosBtn = "扫描 1..12",
    startPollBtn = "30Hz 轮询",
    stopPollBtn = "停止轮询",
    torqueOnAllBtn = "全局上扭矩",
    torqueOffAllBtn = "释放扭矩",

    languageCardTitle = "语言 / Language",
    languageFollowSystem = "跟随系统",
    languageHint = "注册式多语言架构 — 实时切换，不重启 App、不断开数据流。",
    mountCardTitle = "手机装机姿态 (REP-103)",
    visionBackendTitle = "视觉采集后端",
    sensorTogglesTitle = "传感器与功耗",
    imuToggleTitle = "高频 IMU 采集 (200–400 Hz)",
    imuToggleSub = "未校准加速度/陀螺仪、旋转矢量、磁力计与气压计",
    gnssToggleTitle = "GNSS / GPS 定位 (/gnss/fix)",
    gnssToggleSub = "GPS + Network + Fused 多源融合与真实卫星颗数",
    oledToggleTitle = "OLED 超低功耗监控模式",
    oledToggleSub = "纯黑 #000000 + 清晰可读 18% 亮度，保留状态与 E-STOP",
    proCardTitle = "NodeDeck Pro 专业版",
    proFeatureDesc = "解锁：无限时长 .mcap 录制、LeRobot v2.1 Parquet/MP4 导出、自定义 ONNX/MediaPipe 模型导入、飞特/Dynamixel 总线舵机直控、双机局域网同步录制。",
    subscribeFmt = "订阅 %s",
    lifetimeFmt = "买断 %s",
    restorePurchasesBtn = "恢复购买 / 同步 Play 订阅状态",
    devPreviewTitle = "Debug 开发者预览解锁 Pro",
    devPreviewSub = "仅 Debug 包可见，方便真机完整测试全部 Pro 功能",
    privacyCardTitle = "隐私与合规说明 (Privacy & Local-First)",
    privacyBody = "• 100% 本地与局域网运行：所有视觉图像、IMU、里程计与 MCAP 录包均仅保存在设备本地或局域网内传输。\n• 零云端上传 / 零遥测追踪：不接入任何第三方分析 SDK，不向公网服务器上传传感器数据。\n• 最小化按需权限：相机、蓝牙串口与可选 GNSS 仅在用户主动启用对应机器人功能时使用。",
)

/**
 * Registry-driven localization engine.
 * Holds language packs keyed by normalized BCP-47 tag (e.g. `"en"`, `"zh"`).
 */
object NodeDeckLocaleRegistry {
    const val TAG_SYSTEM = "system"
    private const val PREFS_NAME = "nodedeck_i18n_prefs"
    private const val KEY_LANG_TAG = "selected_language_tag"

    private val registry = ConcurrentHashMap<String, LanguagePack>()
    private val insertionOrder = ArrayList<String>()

    init {
        register(LanguagePack("en", "English", "English", EnglishStrings))
        register(LanguagePack("zh", "简体中文", "Simplified Chinese", ChineseStrings))
    }

    @Synchronized
    fun register(pack: LanguagePack) {
        val key = normalizeTag(pack.tag)
        if (!registry.containsKey(key)) {
            insertionOrder.add(key)
        }
        registry[key] = pack.copy(tag = key)
    }

    @Synchronized
    fun supportedLanguages(): List<LanguagePack> =
        insertionOrder.mapNotNull { registry[it] }

    fun resolve(selectedTag: String, systemLocale: Locale = Locale.getDefault()): LanguagePack {
        val normalized = normalizeTag(selectedTag)
        if (normalized != TAG_SYSTEM) {
            registry[normalized]?.let { return it }
            val prefix = normalized.substringBefore('-')
            registry[prefix]?.let { return it }
        }

        // System locale resolution: exact tag -> base language -> English fallback
        val sysFull = normalizeTag(systemLocale.toLanguageTag())
        registry[sysFull]?.let { return it }
        val sysLang = normalizeTag(systemLocale.language)
        registry[sysLang]?.let { return it }
        return registry["en"] ?: LanguagePack("en", "English", "English", EnglishStrings)
    }

    fun saveSelectedTag(context: Context, tag: String) {
        val clean = normalizeTag(tag)
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANG_TAG, clean)
            .apply()
    }

    fun loadSelectedTag(context: Context): String =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LANG_TAG, TAG_SYSTEM)
            ?.takeIf { it.isNotBlank() }
            ?: TAG_SYSTEM

    private fun normalizeTag(raw: String): String =
        raw.trim().lowercase(Locale.US).replace('_', '-')
}

val LocalStrings = staticCompositionLocalOf<NodeDeckStrings> { EnglishStrings }
