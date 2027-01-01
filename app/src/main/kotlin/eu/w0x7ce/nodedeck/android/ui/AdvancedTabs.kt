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
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PrecisionManufacturing
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import eu.w0x7ce.nodedeck.android.i18n.LocalStrings
import eu.w0x7ce.nodedeck.android.i18n.NodeDeckLocaleRegistry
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
                modifier = Modifier.weight(1f),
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
// Language Selector Card (Registry-driven, instant live recomposition)
// =============================================================================

@Composable
fun LanguageSelectorCard(state: NodeUiState, actions: NodeUiActions) {
    val s = LocalStrings.current
    val languages = remember { NodeDeckLocaleRegistry.supportedLanguages() }

    AdvCard(
        title = s.languageCardTitle,
        icon = Icons.Filled.Language,
        badge = NodeDeckLocaleRegistry.resolve(state.selectedLanguageTag).tag.uppercase(Locale.US),
        badgeColor = NodeDeckColors.CyberTeal,
    ) {
        Text(s.languageHint, fontSize = 11.sp, color = NodeDeckColors.TextSecondary)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            FilterChip(
                selected = state.selectedLanguageTag == NodeDeckLocaleRegistry.TAG_SYSTEM,
                onClick = { actions.setLanguageTag(NodeDeckLocaleRegistry.TAG_SYSTEM) },
                label = { Text(s.languageFollowSystem, fontSize = 12.sp) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = NodeDeckColors.CyberTeal.copy(alpha = 0.22f),
                    selectedLabelColor = NodeDeckColors.CyberTeal,
                ),
            )
            languages.forEach { pack ->
                FilterChip(
                    selected = state.selectedLanguageTag == pack.tag,
                    onClick = { actions.setLanguageTag(pack.tag) },
                    label = { Text(pack.nativeName, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = NodeDeckColors.CyberTeal.copy(alpha = 0.22f),
                        selectedLabelColor = NodeDeckColors.CyberTeal,
                    ),
                )
            }
        }
    }
}

// =============================================================================
// 1. Edge AI, Dual Raw+Annotated Streams, Model Downloader & Visual Servo Tab
// =============================================================================

@Composable
fun AiVisionTab(
    state: NodeUiState,
    actions: NodeUiActions,
    onPickOnnxModel: () -> Unit,
    onPickPoseModel: () -> Unit,
    onPickHandModel: () -> Unit,
) {
    val s = LocalStrings.current
    var targetLabel by remember(state.visualServoConfig.targetLabel) {
        mutableStateOf(state.visualServoConfig.targetLabel)
    }
    var targetArucoId by remember(state.visualServoConfig.targetArucoId) {
        mutableStateOf(state.visualServoConfig.targetArucoId.toString())
    }
    var markerSizeText by remember(state.arucoMarkerSizeM) {
        mutableStateOf(String.format(Locale.US, "%.2f", state.arucoMarkerSizeM))
    }
    var customUrl by remember { mutableStateOf("") }
    var customKind by remember { mutableStateOf(ModelKind.ONNX_YOLO) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Dual-Stream Publishing
        AdvCard(
            title = s.dualStreamTitle,
            icon = Icons.Filled.Videocam,
            badge = if (state.publishRawStream || state.publishAnnotatedStream) s.active else s.off,
            badgeColor = if (state.publishRawStream || state.publishAnnotatedStream) NodeDeckColors.RoboticsEmerald else NodeDeckColors.TextDim,
        ) {
            AdvSwitchRow(
                title = s.publishRawTitle,
                subtitle = s.publishRawSub,
                checked = state.publishRawStream,
                onCheckedChange = { actions.setDualStreamPublishing(it, state.publishAnnotatedStream) },
            )
            AdvSwitchRow(
                title = s.publishAnnTitle,
                subtitle = s.publishAnnSub,
                checked = state.publishAnnotatedStream,
                onCheckedChange = { actions.setDualStreamPublishing(state.publishRawStream, it) },
            )
            AdvSwitchRow(
                title = s.h264EnableTitle,
                subtitle = s.h264EnableSub,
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
                text = "${s.browserPreviewHeader}\n" +
                    "http://${state.localIp}:${state.httpDownloadPort}/stream/raw.mjpg\n" +
                    "http://${state.localIp}:${state.httpDownloadPort}/stream/annotated.mjpg",
                style = NodeDeckMono.Small,
                color = NodeDeckColors.TextSecondary,
            )
        }

        // On-Demand Model Downloader
        AdvCard(
            title = s.modelCenterTitle,
            icon = Icons.Filled.CloudDownload,
            badge = "ON-DEMAND",
            badgeColor = NodeDeckColors.CyberTeal,
        ) {
            Text(s.modelCenterDesc, fontSize = 11.sp, color = NodeDeckColors.TextSecondary)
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
                            ) { Text(s.cancel, fontSize = 10.sp, color = NodeDeckColors.EstopCrimson) }
                        } else if (st?.downloaded == true) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedButton(
                                    onClick = { actions.downloadCatalogModel(item.id) },
                                    border = BorderStroke(1.dp, NodeDeckColors.RoboticsEmerald),
                                ) { Text(s.reloadModelBtn, fontSize = 10.sp, color = NodeDeckColors.RoboticsEmerald) }
                                OutlinedButton(
                                    onClick = { actions.deleteCatalogModel(item.id) },
                                    border = BorderStroke(1.dp, NodeDeckColors.CardBorder),
                                ) { Icon(Icons.Filled.Delete, contentDescription = s.delete, modifier = Modifier.size(14.dp), tint = NodeDeckColors.TextSecondary) }
                            }
                        } else {
                            Button(
                                onClick = { actions.downloadCatalogModel(item.id) },
                                colors = ButtonDefaults.buttonColors(containerColor = NodeDeckColors.CyberTeal, contentColor = NodeDeckColors.PureBlack),
                            ) { Text(s.download, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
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
            Text(s.customUrlHeader, color = NodeDeckColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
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
                Text(s.downloadCustomBtn, fontSize = 12.sp, fontWeight = FontWeight.Bold)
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

        // ONNX Runtime
        AdvCard(
            title = s.onnxCardTitle,
            icon = Icons.Filled.Memory,
            badge = if (state.onnxEnabled) s.active else s.idle,
        ) {
            Text(state.onnxModelStatus, style = NodeDeckMono.Small, color = NodeDeckColors.TextSecondary)
            AdvSwitchRow(s.onnxEnableTitle, s.onnxEnableSub, state.onnxEnabled) {
                actions.setOnnxEnabled(it, state.onnxUseNnapi)
            }
            AdvSwitchRow(s.nnapiTitle, s.nnapiSub, state.onnxUseNnapi) {
                actions.setOnnxEnabled(state.onnxEnabled, it)
            }
            OutlinedButton(
                onClick = onPickOnnxModel,
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, NodeDeckColors.CyberTeal),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = NodeDeckColors.CyberTeal),
            ) {
                Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(s.importOnnxBtn, fontSize = 12.sp)
            }
            val dets = state.latestDetections
            if (dets != null && dets.detections.isNotEmpty()) {
                HorizontalDivider(color = NodeDeckColors.CardBorder)
                Text(
                    "${dets.detections.size} det · ${String.format(Locale.US, "%.1f", dets.infer_ms)} ms",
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
            title = s.mediapipeCardTitle,
            icon = Icons.Filled.AutoAwesome,
            badge = state.latestKeypoints?.gesture?.takeIf { it != "NONE" } ?: "KEYPOINTS",
            badgeColor = Color(0xFFB388FF),
        ) {
            Text(state.mediapipeStatus, style = NodeDeckMono.Small, color = NodeDeckColors.TextSecondary)
            AdvSwitchRow(s.poseEnableTitle, s.poseEnableSub, state.mediapipePoseEnabled) {
                actions.setMediaPipeEnabled(it, state.mediapipeHandEnabled)
            }
            AdvSwitchRow(s.handEnableTitle, s.handEnableSub, state.mediapipeHandEnabled) {
                actions.setMediaPipeEnabled(state.mediapipePoseEnabled, it)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onPickPoseModel,
                    modifier = Modifier.weight(1f),
                    border = BorderStroke(1.dp, NodeDeckColors.CardBorder),
                ) { Text(s.importPoseBtn, fontSize = 11.sp, color = NodeDeckColors.TextPrimary) }
                OutlinedButton(
                    onClick = onPickHandModel,
                    modifier = Modifier.weight(1f),
                    border = BorderStroke(1.dp, NodeDeckColors.CardBorder),
                ) { Text(s.importHandBtn, fontSize = 11.sp, color = NodeDeckColors.TextPrimary) }
            }
        }

        // ArUco 6-DoF
        AdvCard(
            title = s.arucoCardTitle,
            icon = Icons.Filled.QrCodeScanner,
            badge = "${state.latestAruco?.markers?.size ?: 0} TAG",
            badgeColor = NodeDeckColors.AmberWarning,
        ) {
            AdvSwitchRow(s.arucoEnableTitle, s.arucoEnableSub, state.arucoEnabled) {
                actions.setArucoEnabled(it, markerSizeText.toDoubleOrNull() ?: 0.05)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = markerSizeText,
                    onValueChange = { markerSizeText = it },
                    label = { Text(s.markerSizeLabel, fontSize = 11.sp) },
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
                ) { Text(s.arucoSelfTestBtn, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
            }
            state.latestAruco?.markers?.take(3)?.forEach { m ->
                Text(
                    String.format(Locale.US, "ID %d -> base(%.2f, %.2f, %.2f)m", m.id, m.pose_base.position.x, m.pose_base.position.y, m.pose_base.position.z),
                    style = NodeDeckMono.Small,
                    color = NodeDeckColors.AmberWarning,
                )
            }
        }

        // Visual Servo
        AdvCard(
            title = s.servoLoopTitle,
            icon = Icons.Filled.PrecisionManufacturing,
            badge = if (state.visualServoConfig.enabled) "CLOSED LOOP" else s.off,
            badgeColor = if (state.visualServoConfig.enabled) NodeDeckColors.EstopCrimson else NodeDeckColors.TextDim,
        ) {
            AdvSwitchRow(
                title = s.servoLoopEnableTitle,
                subtitle = String.format(Locale.US, s.servoLoopEnableSubFmt, state.visualServoConfig.lostTimeoutMs),
                checked = state.visualServoConfig.enabled,
                onCheckedChange = { actions.updateVisualServoConfig(state.visualServoConfig.copy(enabled = it)) },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ServoTargetMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.visualServoConfig.targetMode == mode,
                        onClick = { actions.updateVisualServoConfig(state.visualServoConfig.copy(targetMode = mode)) },
                        label = { Text(if (mode == ServoTargetMode.OBJECT_CLASS) s.targetModeYolo else s.targetModeAruco, fontSize = 11.sp) },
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
                    label = { Text(s.targetClassLabel, fontSize = 11.sp) },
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
                    label = { Text(s.targetArucoIdLabel, fontSize = 11.sp) },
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
                "${String.format(Locale.US, s.desiredDistFmt, state.visualServoConfig.targetDistanceM)}  ·  ${state.lastServoCmdText}",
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
// 2. Bus Servo Card
// =============================================================================

@Composable
fun BusServoCard(state: NodeUiState, actions: NodeUiActions) {
    val s = LocalStrings.current
    AdvCard(
        title = s.busServoCardTitle,
        icon = Icons.Filled.PrecisionManufacturing,
        badge = "${state.servos.count { it.online }} ${s.online}",
        badgeColor = if (state.servos.isNotEmpty()) NodeDeckColors.RoboticsEmerald else NodeDeckColors.TextDim,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ServoProtocolType.entries.forEach { proto ->
                FilterChip(
                    selected = state.servoProtocol == proto,
                    onClick = { actions.setServoProtocol(proto) },
                    label = { Text(if (proto == ServoProtocolType.FEETECH_STS3215) s.servoFeetech else s.servoDynamixel, fontSize = 11.sp) },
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
            ) { Text(s.scanServosBtn, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            OutlinedButton(
                onClick = { actions.setServoPolling(!state.servoPolling) },
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, NodeDeckColors.RoboticsEmerald),
            ) { Text(if (state.servoPolling) s.stopPollBtn else s.startPollBtn, fontSize = 11.sp, color = NodeDeckColors.RoboticsEmerald) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { actions.setServoTorqueAll(true) },
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, NodeDeckColors.AmberWarning),
            ) { Text(s.torqueOnAllBtn, fontSize = 11.sp, color = NodeDeckColors.AmberWarning) }
            OutlinedButton(
                onClick = { actions.setServoTorqueAll(false) },
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, NodeDeckColors.EstopCrimson),
            ) { Text(s.torqueOffAllBtn, fontSize = 11.sp, color = NodeDeckColors.EstopCrimson) }
        }

        state.servos.forEach { srv ->
            var sliderRad by remember(srv.id, srv.positionRad) { mutableFloatStateOf(srv.positionRad.toFloat().coerceIn(-3.14f, 3.14f)) }
            HorizontalDivider(color = NodeDeckColors.CardBorder)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    String.format(
                        Locale.US,
                        "ID %d (%s) · %.2f rad · %.1f°C · %.1fV · %s",
                        srv.id, if (srv.online) s.on else s.off, srv.positionRad, srv.temperatureC, srv.voltageV,
                        if (srv.torqueEnabled) "TORQUE" else "FREE",
                    ),
                    style = NodeDeckMono.Small,
                    color = if (srv.online) NodeDeckColors.TextPrimary else NodeDeckColors.TextDim,
                )
                Slider(
                    value = sliderRad,
                    onValueChange = {
                        sliderRad = it
                        actions.setServoPosition(srv.id, it.toDouble())
                    },
                    valueRange = -3.14f..3.14f,
                    colors = SliderDefaults.colors(thumbColor = NodeDeckColors.CyberTeal, activeTrackColor = NodeDeckColors.CyberTeal),
                )
            }
        }
    }
}

// =============================================================================
// 3. LeRobot v2.1 Export & Multi-Phone Sync Card
// =============================================================================

@Composable
fun LeRobotAndSyncCard(state: NodeUiState, actions: NodeUiActions) {
    val s = LocalStrings.current
    var peerHost by remember { mutableStateOf("192.168.1.101") }

    AdvCard(
        title = s.leRobotCardTitle,
        icon = Icons.Filled.Sync,
        badge = "${state.multiSyncPeers.size} PEER",
        badgeColor = if (state.multiSyncEnabled) NodeDeckColors.RoboticsEmerald else NodeDeckColors.CyberTeal,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(String.format(Locale.US, s.leRobotFramesFmt, state.leRobotFrameCount), style = NodeDeckMono.Small, color = NodeDeckColors.TextPrimary)
                Text(s.leRobotSubtitle, fontSize = 11.sp, color = NodeDeckColors.TextSecondary)
            }
            Button(
                onClick = { actions.exportLastEpisodeToLeRobot() },
                colors = ButtonDefaults.buttonColors(containerColor = NodeDeckColors.RoboticsEmerald, contentColor = NodeDeckColors.PureBlack),
            ) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(s.exportZip, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
        if (state.leRobotExportStatus.isNotBlank()) {
            Text(state.leRobotExportStatus, style = NodeDeckMono.Small, color = NodeDeckColors.RoboticsEmerald)
        }

        HorizontalDivider(color = NodeDeckColors.CardBorder)

        AdvSwitchRow(
            title = s.multiSyncTitle,
            subtitle = String.format(Locale.US, s.multiSyncSubFmt, state.multiSyncNodeId),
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
                label = { Text(s.peerIpLabel, fontSize = 11.sp) },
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
            ) { Text(s.pingSyncBtn, fontSize = 11.sp, color = NodeDeckColors.CyberTeal) }
        }
        state.multiSyncPeers.forEach { p ->
            Text(
                String.format(Locale.US, "● %s (%s) %s · offset=%.2f ms · rtt=%.2f ms", p.nodeId, p.role.key, p.host, p.clockOffsetNs / 1_000_000.0, p.rttMs),
                style = NodeDeckMono.Small,
                color = NodeDeckColors.CyberTeal,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { actions.triggerSyncedEpisodeStart(state.episodeTaskDescription) },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = NodeDeckColors.CyberTeal, contentColor = NodeDeckColors.PureBlack),
            ) { Text(s.syncedStartBtn, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            OutlinedButton(
                onClick = { actions.triggerSyncedEpisodeStop(true) },
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, NodeDeckColors.EstopCrimson),
            ) { Text(s.syncedStopBtn, fontSize = 11.sp, color = NodeDeckColors.EstopCrimson) }
        }
    }
}

// =============================================================================
// 4. Device Battery / GNSS / Barometer Health Card
// =============================================================================

@Composable
fun DeviceAndGnssHealthCard(state: NodeUiState) {
    val s = LocalStrings.current
    val dev = state.latestDeviceStatus
    val gnss = state.latestGnss
    val baro = state.latestBaro

    AdvCard(
        title = s.healthCardTitle,
        icon = Icons.Filled.SatelliteAlt,
        badge = dev?.thermal_status ?: s.ready,
        badgeColor = when (dev?.thermal_status) {
            "NONE", "LIGHT" -> NodeDeckColors.RoboticsEmerald
            "MODERATE" -> NodeDeckColors.AmberWarning
            "SEVERE", "CRITICAL", "EMERGENCY", "SHUTDOWN" -> NodeDeckColors.EstopCrimson
            else -> NodeDeckColors.CyberTeal
        },
    ) {
        if (dev != null) {
            Text(
                String.format(Locale.US, s.batteryFmt, dev.battery_pct, dev.voltage_mv, dev.current_ma, dev.battery_temp_c, dev.wifi_rssi_dbm, dev.free_storage_mb),
                style = NodeDeckMono.Small,
                color = NodeDeckColors.TextPrimary,
            )
        } else {
            Text(s.batteryCollecting, style = NodeDeckMono.Small, color = NodeDeckColors.TextSecondary)
        }
        HorizontalDivider(color = NodeDeckColors.CardBorder)
        if (gnss != null) {
            Text(
                String.format(Locale.US, s.gpsFixFmt, gnss.latitude, gnss.longitude, gnss.altitude, gnss.horizontal_accuracy_m, gnss.satellites),
                style = NodeDeckMono.Small,
                color = NodeDeckColors.RoboticsEmerald,
            )
        } else {
            Text(if (state.gnssEnabled) s.gpsWaiting else s.gpsOffHint, style = NodeDeckMono.Small, color = NodeDeckColors.TextSecondary)
        }
        if (baro != null) {
            Text(
                String.format(Locale.US, s.baroFmt, baro.pressure_hpa, baro.relative_altitude_m),
                style = NodeDeckMono.Small,
                color = NodeDeckColors.CyberTeal,
            )
        }
    }
}

// =============================================================================
// 5. Google Play Billing v7 Pro Paywall Card
// =============================================================================

@Composable
fun ProBillingCard(
    state: NodeUiState,
    actions: NodeUiActions,
    onBuyMonthly: () -> Unit,
    onBuyLifetime: () -> Unit,
) {
    val s = LocalStrings.current
    val b = state.billing
    AdvCard(
        title = s.proCardTitle,
        icon = Icons.Filled.WorkspacePremium,
        badge = b.activePlanLabel.uppercase(Locale.US),
        badgeColor = if (b.isProUnlocked) NodeDeckColors.RoboticsEmerald else NodeDeckColors.AmberWarning,
    ) {
        Text(s.proFeatureDesc, fontSize = 11.sp, color = NodeDeckColors.TextSecondary)
        Text(b.statusMessage, style = NodeDeckMono.Small, color = NodeDeckColors.TextDim)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onBuyMonthly,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, NodeDeckColors.CyberTeal),
            ) { Text(String.format(Locale.US, s.subscribeFmt, b.monthlyPrice), fontSize = 11.sp, color = NodeDeckColors.CyberTeal) }
            Button(
                onClick = onBuyLifetime,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = NodeDeckColors.AmberWarning, contentColor = NodeDeckColors.PureBlack),
            ) { Text(String.format(Locale.US, s.lifetimeFmt, b.lifetimePrice), fontSize = 11.sp, fontWeight = FontWeight.Bold) }
        }
        OutlinedButton(
            onClick = { actions.restorePurchases() },
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, NodeDeckColors.CardBorder),
        ) { Text(s.restorePurchasesBtn, fontSize = 11.sp, color = NodeDeckColors.TextPrimary) }
        if (BuildConfig.DEBUG) {
            HorizontalDivider(color = NodeDeckColors.CardBorder)
            AdvSwitchRow(s.devPreviewTitle, s.devPreviewSub, b.developerPreviewEnabled) {
                actions.setDeveloperPreviewPro(it)
            }
        }
    }
}
