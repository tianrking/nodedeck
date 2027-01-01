package eu.w0x7ce.nodedeck.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PrecisionManufacturing
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.w0x7ce.nodedeck.BuildConfig
import eu.w0x7ce.nodedeck.ai.ServoTargetMode
import eu.w0x7ce.nodedeck.android.ai.ModelDownloadManager
import eu.w0x7ce.nodedeck.android.ai.ModelKind
import eu.w0x7ce.nodedeck.android.theme.NodeDeckColors
import eu.w0x7ce.nodedeck.android.theme.NodeDeckMono
import eu.w0x7ce.nodedeck.lerobot.CameraSyncRole
import eu.w0x7ce.nodedeck.servo.ServoProtocolType
import java.util.Locale

@Composable
private fun AdvCard(
    title: String,
    icon: ImageVector,
    badge: String? = null,
    badgeColor: Color = NodeDeckColors.CyberTeal,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(NodeDeckColors.CardSurface, RoundedCornerShape(14.dp))
            .border(1.dp, NodeDeckColors.CardBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(icon, contentDescription = null, tint = badgeColor, modifier = Modifier.size(18.dp))
                Text(title, color = NodeDeckColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
            if (!badge.isNullOrBlank()) {
                Text(
                    text = badge,
                    color = badgeColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(badgeColor.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        content()
    }
}

@Composable
private fun AdvSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, color = NodeDeckColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = NodeDeckColors.TextSecondary, fontSize = 11.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = NodeDeckColors.PureBlack,
                checkedTrackColor = NodeDeckColors.CyberTeal,
            ),
        )
    }
}

// =============================================================================
// 1. Edge AI, H.264, 3D Depth, MediaPipe, ArUco & Visual Servo Tab
// =============================================================================

@Composable
fun AiVisionTab(
    state: NodeUiState,
    actions: NodeUiActions,
    onPickOnnxModel: () -> Unit,
    onPickPoseModel: () -> Unit,
    onPickHandModel: () -> Unit,
) {
    var targetLabel by remember(state.visualServoConfig.targetLabel) {
        mutableStateOf(state.visualServoConfig.targetLabel)
    }
    var targetArucoId by remember(state.visualServoConfig.targetArucoId) {
        mutableStateOf(state.visualServoConfig.targetArucoId.toString())
    }
    var markerSizeText by remember(state.arucoMarkerSizeM) {
        mutableStateOf(String.format(Locale.US, "%.2f", state.arucoMarkerSizeM))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Dual-Stream Publishing: Raw Image/Video + AI-Annotated Image/Video
        AdvCard(
            title = "双路图像与视频推流 (原始 + 识别叠加)",
            icon = Icons.Filled.Videocam,
            badge = if (state.publishRawStream || state.publishAnnotatedStream) "LIVE" else "OFF",
            badgeColor = if (state.publishRawStream || state.publishAnnotatedStream) NodeDeckColors.RoboticsEmerald else NodeDeckColors.TextDim,
        ) {
            AdvSwitchRow(
                title = "发布原始图像 / 视频",
                subtitle = "/camera/rgb/compressed (JPEG) + /camera/rgb/h264",
                checked = state.publishRawStream,
                onCheckedChange = { actions.setDualStreamPublishing(it, state.publishAnnotatedStream) },
            )
            AdvSwitchRow(
                title = "发布 AI 识别标注图像 / 视频",
                subtitle = "/vision/image_annotated/compressed + /vision/video_annotated/h264",
                checked = state.publishAnnotatedStream,
                onCheckedChange = { actions.setDualStreamPublishing(state.publishRawStream, it) },
            )
            AdvSwitchRow(
                title = "启用 MediaCodec H.264 硬件编码",
                subtitle = "同时支持录包同步写 .mp4 (LeRobot v2.1 视频轨)",
                checked = state.h264StreamEnabled,
                onCheckedChange = { actions.setH264StreamEnabled(it) },
            )
            HorizontalDivider(color = NodeDeckColors.CardBorder)
            Text(
                text = "RAW JPEG: ${state.rawJpegFramesSent}  ·  RAW H.264: ${state.h264FramesSent}\n" +
                    "ANN JPEG: ${state.annotatedJpegFramesSent}  ·  ANN H.264: ${state.annotatedH264FramesSent}",
                style = NodeDeckMono.Small,
                color = NodeDeckColors.CyberTeal,
            )
            Text(
                text = "浏览器实时预览:\n" +
                    "http://${state.localIp}:${state.httpDownloadPort}/stream/raw.mjpg\n" +
                    "http://${state.localIp}:${state.httpDownloadPort}/stream/annotated.mjpg",
                style = NodeDeckMono.Small,
                color = NodeDeckColors.TextSecondary,
            )
        }

        // On-Demand In-App Model Downloader (No weights bundled in APK)
        var customUrl by remember { mutableStateOf("") }
        var customKind by remember { mutableStateOf(ModelKind.ONNX_YOLO) }
        AdvCard(
            title = "模型按需下载中心（免打包体积）",
            icon = Icons.Filled.CloudDownload,
            badge = "ON-DEMAND",
            badgeColor = NodeDeckColors.CyberTeal,
        ) {
            Text(
                "APK 不内置大模型权重以保持精简；点击即可在手机端按需下载官方开源模型并自动加载。",
                fontSize = 11.sp,
                color = NodeDeckColors.TextSecondary,
            )
            ModelDownloadManager.BUILT_IN_CATALOG.forEach { item ->
                val st = state.modelCatalogStates[item.id]
                HorizontalDivider(color = NodeDeckColors.CardBorder)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("${item.name} (${item.approxSizeMb})", color = NodeDeckColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text(item.description, color = NodeDeckColors.TextSecondary, fontSize = 10.sp)
                        }
                        if (st?.downloading == true) {
                            OutlinedButton(
                                onClick = { actions.cancelCatalogModelDownload(item.id) },
                                border = BorderStroke(1.dp, NodeDeckColors.EstopCrimson),
                            ) { Text("取消", fontSize = 10.sp, color = NodeDeckColors.EstopCrimson) }
                        } else if (st?.downloaded == true) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedButton(
                                    onClick = { actions.downloadCatalogModel(item.id) },
                                    border = BorderStroke(1.dp, NodeDeckColors.RoboticsEmerald),
                                ) { Text("加载/重下", fontSize = 10.sp, color = NodeDeckColors.RoboticsEmerald) }
                                OutlinedButton(
                                    onClick = { actions.deleteCatalogModel(item.id) },
                                    border = BorderStroke(1.dp, NodeDeckColors.CardBorder),
                                ) { Icon(Icons.Filled.Delete, contentDescription = "删除", modifier = Modifier.size(14.dp), tint = NodeDeckColors.TextSecondary) }
                            }
                        } else {
                            Button(
                                onClick = { actions.downloadCatalogModel(item.id) },
                                colors = ButtonDefaults.buttonColors(containerColor = NodeDeckColors.CyberTeal, contentColor = NodeDeckColors.PureBlack),
                            ) { Text("下载", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                    if (st?.downloading == true) {
                        LinearProgressIndicator(
                            progress = { st.progress },
                            modifier = Modifier.fillMaxWidth(),
                            color = NodeDeckColors.CyberTeal,
                            trackColor = NodeDeckColors.CardBorder,
                        )
                    }
                    if (!st?.error.isNullOrBlank()) {
                        Text(st!!.error!!, style = NodeDeckMono.Small, color = NodeDeckColors.EstopCrimson)
                    }
                }
            }

            HorizontalDivider(color = NodeDeckColors.CardBorder)
            Text("自定义直链下载 (.onnx / .task)", color = NodeDeckColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ModelKind.entries.forEach { k ->
                    FilterChip(
                        selected = customKind == k,
                        onClick = { customKind = k },
                        label = { Text(k.label, fontSize = 10.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = NodeDeckColors.CyberTeal.copy(alpha = 0.22f),
                            selectedLabelColor = NodeDeckColors.CyberTeal,
                        ),
                    )
                }
            }
            OutlinedTextField(
                value = customUrl,
                onValueChange = { customUrl = it },
                label = { Text("https://.../yolo11n.onnx", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = NodeDeckColors.CyberTeal,
                    unfocusedBorderColor = NodeDeckColors.CardBorder,
                    focusedTextColor = NodeDeckColors.TextPrimary,
                    unfocusedTextColor = NodeDeckColors.TextPrimary,
                ),
            )
            Button(
                onClick = { actions.downloadCustomModelUrl(customUrl, customKind) },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = NodeDeckColors.RoboticsEmerald, contentColor = NodeDeckColors.PureBlack),
            ) {
                Icon(Icons.Filled.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("从 URL 下载并自动加载", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            if (state.customModelDownloadProgress in 0.01f..0.99f) {
                LinearProgressIndicator(
                    progress = { state.customModelDownloadProgress },
                    modifier = Modifier.fillMaxWidth(),
                    color = NodeDeckColors.RoboticsEmerald,
                    trackColor = NodeDeckColors.CardBorder,
                )
            }
            if (state.customModelDownloadStatus.isNotBlank()) {
                Text(state.customModelDownloadStatus, style = NodeDeckMono.Small, color = NodeDeckColors.TextSecondary)
            }
        }

        // ONNX Runtime Mobile (YOLO11n / v8n / Custom) + Depth 3D
        AdvCard(
            title = "ONNX Runtime (YOLO11 / 3D 融合)",
            icon = Icons.Filled.Memory,
            badge = if (state.onnxEnabled) "ACTIVE" else "IDLE",
        ) {
            Text(state.onnxModelStatus, style = NodeDeckMono.Small, color = NodeDeckColors.TextSecondary)
            AdvSwitchRow(
                title = "启用目标检测 (/vision/detections + objects_3d)",
                subtitle = "自动融合 ARCore 16-bit Depth 反投影 3D 坐标",
                checked = state.onnxEnabled,
                onCheckedChange = { actions.setOnnxEnabled(it, state.onnxUseNnapi) },
            )
            AdvSwitchRow(
                title = "启用 NNAPI NPU/GPU 加速",
                subtitle = "在支持设备上显著降低推理延迟",
                checked = state.onnxUseNnapi,
                onCheckedChange = { actions.setOnnxEnabled(state.onnxEnabled, it) },
            )
            OutlinedButton(
                onClick = onPickOnnxModel,
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, NodeDeckColors.CyberTeal),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = NodeDeckColors.CyberTeal),
            ) {
                Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("导入自定义 .onnx 模型（YOLO11n / v8n）", fontSize = 12.sp)
            }
            val dets = state.latestDetections
            if (dets != null && dets.detections.isNotEmpty()) {
                HorizontalDivider(color = NodeDeckColors.CardBorder)
                Text(
                    "最新检测 ${dets.detections.size} 个 · 耗时 ${String.format(Locale.US, "%.1f", dets.infer_ms)} ms",
                    style = NodeDeckMono.Label,
                    color = NodeDeckColors.RoboticsEmerald,
                )
                dets.detections.take(4).forEach { d ->
                    val o3 = state.latestObjects3D?.objects?.firstOrNull { it.track_id == d.track_id && d.track_id > 0 }
                    val depthStr = o3?.let { String.format(Locale.US, " · 3D=(%.2f, %.2f, %.2f)m", it.position_base.x, it.position_base.y, it.position_base.z) } ?: ""
                    Text(
                        "#${d.track_id} ${d.label} ${String.format(Locale.US, "%.0f%%", d.score * 100f)}$depthStr",
                        style = NodeDeckMono.Small,
                        color = NodeDeckColors.TextPrimary,
                    )
                }
            }
        }

        // MediaPipe Pose / Hand
        AdvCard(
            title = "MediaPipe 姿态与手势骨骼",
            icon = Icons.Filled.AutoAwesome,
            badge = state.latestKeypoints?.gesture?.takeIf { it != "NONE" } ?: "KEYPOINTS",
            badgeColor = Color(0xFFB388FF),
        ) {
            Text(state.mediapipeStatus, style = NodeDeckMono.Small, color = NodeDeckColors.TextSecondary)
            AdvSwitchRow(
                title = "人体 17 点骨骼 (/vision/keypoints pose_17)",
                subtitle = "动作模仿与人体跟随",
                checked = state.mediapipePoseEnabled,
                onCheckedChange = { actions.setMediaPipeEnabled(it, state.mediapipeHandEnabled) },
            )
            AdvSwitchRow(
                title = "手部 21 点 + 手势控制 (STOP/FORWARD/FOLLOW)",
                subtitle = "张掌急停、食指前进、比耶跟随",
                checked = state.mediapipeHandEnabled,
                onCheckedChange = { actions.setMediaPipeEnabled(state.mediapipePoseEnabled, it) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onPickPoseModel,
                    modifier = Modifier.weight(1f),
                    border = BorderStroke(1.dp, NodeDeckColors.CardBorder),
                ) {
                    Text("导入 Pose .task", fontSize = 11.sp, color = NodeDeckColors.TextPrimary)
                }
                OutlinedButton(
                    onClick = onPickHandModel,
                    modifier = Modifier.weight(1f),
                    border = BorderStroke(1.dp, NodeDeckColors.CardBorder),
                ) {
                    Text("导入 Hand .task", fontSize = 11.sp, color = NodeDeckColors.TextPrimary)
                }
            }
        }

        // ArUco / AprilTag 6-DoF
        AdvCard(
            title = "ArUco DICT_4X4_50 6-DoF 定位",
            icon = Icons.Filled.QrCodeScanner,
            badge = "${state.latestAruco?.markers?.size ?: 0} TAG",
            badgeColor = NodeDeckColors.AmberWarning,
        ) {
            AdvSwitchRow(
                title = "启用纯 Kotlin 标定板检测 (/vision/aruco)",
                subtitle = "直接处理 Y 亮度平面，零 OpenCV 依赖，实时解算 6-DoF 位姿",
                checked = state.arucoEnabled,
                onCheckedChange = { actions.setArucoEnabled(it, markerSizeText.toDoubleOrNull() ?: 0.05) },
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = markerSizeText,
                    onValueChange = { markerSizeText = it },
                    label = { Text("边长 (m)", fontSize = 11.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NodeDeckColors.AmberWarning,
                        unfocusedBorderColor = NodeDeckColors.CardBorder,
                        focusedTextColor = NodeDeckColors.TextPrimary,
                        unfocusedTextColor = NodeDeckColors.TextPrimary,
                    ),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        actions.setArucoEnabled(state.arucoEnabled, markerSizeText.toDoubleOrNull() ?: 0.05)
                        actions.runSyntheticArucoSelfTest(7)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = NodeDeckColors.AmberWarning, contentColor = NodeDeckColors.PureBlack),
                ) {
                    Text("自测 ID=7", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
            state.latestAruco?.markers?.take(3)?.forEach { m ->
                Text(
                    String.format(
                        Locale.US,
                        "ID %d -> base(%.2f, %.2f, %.2f)m",
                        m.id, m.pose_base.position.x, m.pose_base.position.y, m.pose_base.position.z,
                    ),
                    style = NodeDeckMono.Small,
                    color = NodeDeckColors.AmberWarning,
                )
            }
        }

        // Visual Servo Closed-Loop
        AdvCard(
            title = "视觉伺服自动追踪闭环 (/cmd_vel)",
            icon = Icons.Filled.PrecisionManufacturing,
            badge = if (state.visualServoConfig.enabled) "CLOSED LOOP" else "OFF",
            badgeColor = if (state.visualServoConfig.enabled) NodeDeckColors.EstopCrimson else NodeDeckColors.TextDim,
        ) {
            AdvSwitchRow(
                title = "启用自动输出 /cmd_vel",
                subtitle = "目标丢失超 ${state.visualServoConfig.lostTimeoutMs}ms 自动零速急停；受红色 E-STOP 最高优先钳位",
                checked = state.visualServoConfig.enabled,
                onCheckedChange = { actions.updateVisualServoConfig(state.visualServoConfig.copy(enabled = it)) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ServoTargetMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.visualServoConfig.targetMode == mode,
                        onClick = { actions.updateVisualServoConfig(state.visualServoConfig.copy(targetMode = mode)) },
                        label = { Text(if (mode == ServoTargetMode.OBJECT_CLASS) "YOLO 类别" else "ArUco ID", fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = NodeDeckColors.CyberTeal.copy(alpha = 0.22f),
                            selectedLabelColor = NodeDeckColors.CyberTeal,
                        ),
                    )
                }
            }
            if (state.visualServoConfig.targetMode == ServoTargetMode.OBJECT_CLASS) {
                OutlinedTextField(
                    value = targetLabel,
                    onValueChange = {
                        targetLabel = it
                        actions.updateVisualServoConfig(state.visualServoConfig.copy(targetLabel = it.trim()))
                    },
                    label = { Text("追踪目标类别 (如 person / cup / bottle)", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NodeDeckColors.CyberTeal,
                        unfocusedBorderColor = NodeDeckColors.CardBorder,
                        focusedTextColor = NodeDeckColors.TextPrimary,
                        unfocusedTextColor = NodeDeckColors.TextPrimary,
                    ),
                )
            } else {
                OutlinedTextField(
                    value = targetArucoId,
                    onValueChange = {
                        targetArucoId = it
                        it.toIntOrNull()?.let { id ->
                            actions.updateVisualServoConfig(state.visualServoConfig.copy(targetArucoId = id))
                        }
                    },
                    label = { Text("追踪 ArUco Marker ID (0..49)", fontSize = 11.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NodeDeckColors.AmberWarning,
                        unfocusedBorderColor = NodeDeckColors.CardBorder,
                        focusedTextColor = NodeDeckColors.TextPrimary,
                        unfocusedTextColor = NodeDeckColors.TextPrimary,
                    ),
                )
            }
            Text(
                "期望距离: ${String.format(Locale.US, "%.2f m", state.visualServoConfig.targetDistanceM)}  ·  ${state.lastServoCmdText}",
                style = NodeDeckMono.Small,
                color = NodeDeckColors.TextSecondary,
            )
            Slider(
                value = state.visualServoConfig.targetDistanceM.toFloat(),
                onValueChange = { actions.updateVisualServoConfig(state.visualServoConfig.copy(targetDistanceM = it.toDouble())) },
                valueRange = 0.2f..3.0f,
                colors = SliderDefaults.colors(thumbColor = NodeDeckColors.CyberTeal, activeTrackColor = NodeDeckColors.CyberTeal),
            )
        }
        Spacer(Modifier.height(16.dp))
    }
}

// =============================================================================
// 2. Feetech STS3215 / Dynamixel P2 Bus Servo Card (mounted in Teleop tab)
// =============================================================================

@Composable
fun BusServoCard(state: NodeUiState, actions: NodeUiActions) {
    AdvCard(
        title = "总线舵机直控 (SO-ARM100 / LeRobot)",
        icon = Icons.Filled.PrecisionManufacturing,
        badge = "${state.servos.count { it.online }} ONLINE",
        badgeColor = if (state.servos.isNotEmpty()) NodeDeckColors.RoboticsEmerald else NodeDeckColors.TextDim,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ServoProtocolType.entries.forEach { proto ->
                FilterChip(
                    selected = state.servoProtocol == proto,
                    onClick = { actions.setServoProtocol(proto) },
                    label = { Text(if (proto == ServoProtocolType.FEETECH_STS3215) "飞特 STS3215" else "Dynamixel P2", fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = NodeDeckColors.CyberTeal.copy(alpha = 0.22f),
                        selectedLabelColor = NodeDeckColors.CyberTeal,
                    ),
                )
            }
        }
        Text(state.servoStatusMessage, style = NodeDeckMono.Small, color = NodeDeckColors.TextSecondary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { actions.scanServos() },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = NodeDeckColors.CyberTeal, contentColor = NodeDeckColors.PureBlack),
            ) {
                Text("扫描 1..12", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = { actions.setServoPolling(!state.servoPolling) },
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, NodeDeckColors.RoboticsEmerald),
            ) {
                Text(if (state.servoPolling) "停止轮询" else "30Hz 轮询", fontSize = 11.sp, color = NodeDeckColors.RoboticsEmerald)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { actions.setServoTorqueAll(true) },
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, NodeDeckColors.AmberWarning),
            ) {
                Text("全局上扭矩", fontSize = 11.sp, color = NodeDeckColors.AmberWarning)
            }
            OutlinedButton(
                onClick = { actions.setServoTorqueAll(false) },
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, NodeDeckColors.EstopCrimson),
            ) {
                Text("释放扭矩", fontSize = 11.sp, color = NodeDeckColors.EstopCrimson)
            }
        }

        state.servos.forEach { s ->
            var sliderRad by remember(s.id, s.positionRad) { mutableFloatStateOf(s.positionRad.toFloat().coerceIn(-3.14f, 3.14f)) }
            HorizontalDivider(color = NodeDeckColors.CardBorder)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    String.format(
                        Locale.US,
                        "ID %d (%s) · %.2f rad · %.1f°C · %.1fV · %s",
                        s.id, if (s.online) "ON" else "OFF", s.positionRad, s.temperatureC, s.voltageV,
                        if (s.torqueEnabled) "TORQUE" else "FREE",
                    ),
                    style = NodeDeckMono.Small,
                    color = if (s.online) NodeDeckColors.TextPrimary else NodeDeckColors.TextDim,
                )
                Slider(
                    value = sliderRad,
                    onValueChange = {
                        sliderRad = it
                        actions.setServoPosition(s.id, it.toDouble())
                    },
                    valueRange = -3.14f..3.14f,
                    colors = SliderDefaults.colors(thumbColor = NodeDeckColors.CyberTeal, activeTrackColor = NodeDeckColors.CyberTeal),
                )
            }
        }
    }
}

// =============================================================================
// 3. LeRobot v2.1 Export + Multi-Phone Sync Card (mounted in Overview tab)
// =============================================================================

@Composable
fun LeRobotAndSyncCard(state: NodeUiState, actions: NodeUiActions) {
    var peerHost by remember { mutableStateOf("192.168.1.101") }

    AdvCard(
        title = "LeRobot v2.1 导出 & 双机同步数采",
        icon = Icons.Filled.Sync,
        badge = "${state.multiSyncPeers.size} PEER",
        badgeColor = if (state.multiSyncEnabled) NodeDeckColors.RoboticsEmerald else NodeDeckColors.CyberTeal,
    ) {
        // LeRobot export
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("已采样对齐帧: ${state.leRobotFrameCount} 行", style = NodeDeckMono.Small, color = NodeDeckColors.TextPrimary)
                Text("含 .parquet + .mp4 + meta/info.json + .zip", fontSize = 11.sp, color = NodeDeckColors.TextSecondary)
            }
            Button(
                onClick = { actions.exportLastEpisodeToLeRobot() },
                colors = ButtonDefaults.buttonColors(containerColor = NodeDeckColors.RoboticsEmerald, contentColor = NodeDeckColors.PureBlack),
            ) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("导出 ZIP", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (state.leRobotExportStatus.isNotBlank()) {
            Text(state.leRobotExportStatus, style = NodeDeckMono.Small, color = NodeDeckColors.RoboticsEmerald)
        }

        HorizontalDivider(color = NodeDeckColors.CardBorder)

        // Multi-phone LAN sync
        AdvSwitchRow(
            title = "双机局域网多视角同步 (UDP 8767)",
            subtitle = "本机 ID: ${state.multiSyncNodeId} · NTP 四时间戳纳秒级对齐",
            checked = state.multiSyncEnabled,
            onCheckedChange = { actions.setMultiSyncEnabled(it, state.multiSyncRole) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CameraSyncRole.entries.forEach { role ->
                FilterChip(
                    selected = state.multiSyncRole == role,
                    onClick = { actions.setMultiSyncEnabled(state.multiSyncEnabled, role) },
                    label = { Text(role.key, fontSize = 10.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = NodeDeckColors.CyberTeal.copy(alpha = 0.22f),
                        selectedLabelColor = NodeDeckColors.CyberTeal,
                    ),
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = peerHost,
                onValueChange = { peerHost = it },
                label = { Text("对端手机 IP", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = NodeDeckColors.CyberTeal,
                    unfocusedBorderColor = NodeDeckColors.CardBorder,
                    focusedTextColor = NodeDeckColors.TextPrimary,
                    unfocusedTextColor = NodeDeckColors.TextPrimary,
                ),
            )
            OutlinedButton(
                onClick = { actions.pingSyncPeer(peerHost, 8767) },
                border = BorderStroke(1.dp, NodeDeckColors.CyberTeal),
            ) {
                Text("对时 Ping", fontSize = 11.sp, color = NodeDeckColors.CyberTeal)
            }
        }
        state.multiSyncPeers.forEach { p ->
            Text(
                String.format(
                    Locale.US,
                    "● %s (%s) %s · offset=%.2f ms · rtt=%.2f ms",
                    p.nodeId, p.role.key, p.host, p.clockOffsetNs / 1_000_000.0, p.rttMs,
                ),
                style = NodeDeckMono.Small,
                color = NodeDeckColors.CyberTeal,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { actions.triggerSyncedEpisodeStart(state.episodeTaskDescription) },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = NodeDeckColors.CyberTeal, contentColor = NodeDeckColors.PureBlack),
            ) {
                Text("多机同步开录", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = { actions.triggerSyncedEpisodeStop(true) },
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, NodeDeckColors.EstopCrimson),
            ) {
                Text("多机同步停止", fontSize = 11.sp, color = NodeDeckColors.EstopCrimson)
            }
        }
    }
}

// =============================================================================
// 5. Reliable GNSS / Barometer / Battery Health Card (mounted in Overview tab)
// =============================================================================

@Composable
fun DeviceAndGnssHealthCard(state: NodeUiState) {
    val dev = state.latestDeviceStatus
    val gnss = state.latestGnss
    val baro = state.latestBaro

    AdvCard(
        title = "设备电量 / GPS / 气压实时遥测",
        icon = Icons.Filled.SatelliteAlt,
        badge = dev?.thermal_status ?: "READY",
        badgeColor = when (dev?.thermal_status) {
            "NONE", "LIGHT" -> NodeDeckColors.RoboticsEmerald
            "MODERATE" -> NodeDeckColors.AmberWarning
            "SEVERE", "CRITICAL", "EMERGENCY", "SHUTDOWN" -> NodeDeckColors.EstopCrimson
            else -> NodeDeckColors.CyberTeal
        },
    ) {
        if (dev != null) {
            Text(
                String.format(
                    Locale.US,
                    "电池: %d%% · %d mV · %d mA · %.1f°C\nWi-Fi: %d dBm · 可用存储: %d MB",
                    dev.battery_pct, dev.voltage_mv, dev.current_ma, dev.battery_temp_c,
                    dev.wifi_rssi_dbm, dev.free_storage_mb,
                ),
                style = NodeDeckMono.Small,
                color = NodeDeckColors.TextPrimary,
            )
        } else {
            Text("电池遥测采集中…", style = NodeDeckMono.Small, color = NodeDeckColors.TextSecondary)
        }
        HorizontalDivider(color = NodeDeckColors.CardBorder)
        if (gnss != null) {
            Text(
                String.format(
                    Locale.US,
                    "GPS (/gnss/fix): %.6f, %.6f\n海拔: %.1fm · 精度: ±%.1fm · 卫星: %d 颗",
                    gnss.latitude, gnss.longitude, gnss.altitude, gnss.horizontal_accuracy_m, gnss.satellites,
                ),
                style = NodeDeckMono.Small,
                color = NodeDeckColors.RoboticsEmerald,
            )
        } else {
            Text(
                if (state.gnssEnabled) "GPS 已开启，等待定位（支持室内 Network/Fused 回退）…" else "GPS 默认关闭（可在「设置」打开 /gnss/fix）",
                style = NodeDeckMono.Small,
                color = NodeDeckColors.TextSecondary,
            )
        }
        if (baro != null) {
            Text(
                String.format(
                    Locale.US,
                    "气压 (/env/barometer): %.2f hPa · 相对高度: %.2f m",
                    baro.pressure_hpa, baro.relative_altitude_m,
                ),
                style = NodeDeckMono.Small,
                color = NodeDeckColors.CyberTeal,
            )
        }
    }
}

// =============================================================================
// 4. Google Play Billing v7 Pro Paywall Card (mounted in Settings tab)
// =============================================================================

@Composable
fun ProBillingCard(
    state: NodeUiState,
    actions: NodeUiActions,
    onBuyMonthly: () -> Unit,
    onBuyLifetime: () -> Unit,
) {
    val b = state.billing
    AdvCard(
        title = "NodeDeck Pro 专业版",
        icon = Icons.Filled.WorkspacePremium,
        badge = b.activePlanLabel.uppercase(Locale.US),
        badgeColor = if (b.isProUnlocked) NodeDeckColors.RoboticsEmerald else NodeDeckColors.AmberWarning,
    ) {
        Text(
            "解锁：无限时长 .mcap 录制、LeRobot v2.1 Parquet/MP4 导出、自定义 ONNX/MediaPipe 模型导入、飞特/Dynamixel 总线舵机直控、双机局域网同步录制。",
            fontSize = 11.sp,
            color = NodeDeckColors.TextSecondary,
        )
        Text(b.statusMessage, style = NodeDeckMono.Small, color = NodeDeckColors.TextDim)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onBuyMonthly,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, NodeDeckColors.CyberTeal),
            ) {
                Text("订阅 ${b.monthlyPrice}", fontSize = 11.sp, color = NodeDeckColors.CyberTeal)
            }
            Button(
                onClick = onBuyLifetime,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = NodeDeckColors.AmberWarning, contentColor = NodeDeckColors.PureBlack),
            ) {
                Text("买断 ${b.lifetimePrice}", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        OutlinedButton(
            onClick = { actions.restorePurchases() },
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, NodeDeckColors.CardBorder),
        ) {
            Text("恢复购买 / 同步 Play 订阅状态", fontSize = 11.sp, color = NodeDeckColors.TextPrimary)
        }
        if (BuildConfig.DEBUG) {
            HorizontalDivider(color = NodeDeckColors.CardBorder)
            AdvSwitchRow(
                title = "Debug 开发者预览解锁 Pro",
                subtitle = "仅 Debug 包可见，方便真机完整测试全部 Pro 功能",
                checked = b.developerPreviewEnabled,
                onCheckedChange = { actions.setDeveloperPreviewPro(it) },
            )
        }
    }
}
