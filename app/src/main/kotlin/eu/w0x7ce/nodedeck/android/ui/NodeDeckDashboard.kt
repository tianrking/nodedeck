package eu.w0x7ce.nodedeck.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.w0x7ce.nodedeck.android.i18n.LocalStrings
import eu.w0x7ce.nodedeck.android.theme.NodeDeckColors
import eu.w0x7ce.nodedeck.android.theme.NodeDeckMono
import eu.w0x7ce.nodedeck.core.bus.TopicStats
import eu.w0x7ce.nodedeck.core.math.MountOrientation
import eu.w0x7ce.nodedeck.core.model.TrackingState
import eu.w0x7ce.nodedeck.hardware.TransportState
import eu.w0x7ce.nodedeck.hardware.TransportType
import eu.w0x7ce.nodedeck.hardware.WireProtocolMode
import eu.w0x7ce.nodedeck.mavlink.MavlinkTransportMode
import eu.w0x7ce.nodedeck.zenoh.ZenohConfig
import eu.w0x7ce.nodedeck.zenoh.ZenohNamespaceProfile
import eu.w0x7ce.nodedeck.zenoh.ZenohTransportMode
import java.util.Locale
import kotlin.math.roundToInt

private enum class DashboardTab(
    val titleZh: String,
    val titleEn: String,
    val icon: ImageVector,
) {
    OVERVIEW("总览", "Overview", Icons.Filled.Dashboard),
    AI_VISION("AI视觉", "AI", Icons.Filled.Psychology),
    PROTOCOLS("协议", "Protocols", Icons.Filled.Hub),
    TELEOP("控车", "Teleop", Icons.Filled.SportsEsports),
    SETTINGS("设置", "Settings", Icons.Filled.Settings),
}

@Composable
fun NodeDeckDashboard(
    state: NodeUiState,
    actions: NodeUiActions,
    onRequestLocationPermission: () -> Unit = {},
    onPickOnnxModel: () -> Unit = {},
    onPickPoseModel: () -> Unit = {},
    onPickHandModel: () -> Unit = {},
    onBuyMonthly: () -> Unit = {},
    onBuyLifetime: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showReleaseEstopDialog by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(NodeDeckColors.PureBlack),
    ) {
        Scaffold(
            containerColor = NodeDeckColors.PureBlack,
            topBar = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(NodeDeckColors.PureBlack)
                        .statusBarsPadding(),
                ) {
                    PersistentTelemetryTopBar(
                        state = state,
                        onEstopClick = {
                            if (state.estopActive) {
                                showReleaseEstopDialog = true
                            } else {
                                actions.triggerEstop()
                            }
                        },
                        onToggleOled = { actions.toggleOledLowPower(!state.oledLowPowerMode) },
                    )
                    if (state.estopActive) {
                        EstopFlashingBanner(
                            onReleaseClick = { showReleaseEstopDialog = true },
                        )
                    }
                    HorizontalDivider(color = NodeDeckColors.CardBorder, thickness = 1.dp)
                }
            },
            bottomBar = {
                NavigationBar(
                    containerColor = NodeDeckColors.PureBlack,
                    tonalElevation = 0.dp,
                ) {
                    DashboardTab.entries.forEachIndexed { index, tab ->
                        val s = LocalStrings.current
                        val tabLabel = when (tab) {
                            DashboardTab.OVERVIEW -> s.tabOverview
                            DashboardTab.AI_VISION -> s.tabAiVision
                            DashboardTab.PROTOCOLS -> s.tabProtocols
                            DashboardTab.TELEOP -> s.tabTeleop
                            DashboardTab.SETTINGS -> s.tabSettings
                        }
                        val selected = selectedTab == index
                        NavigationBarItem(
                            selected = selected,
                            onClick = { selectedTab = index },
                            icon = {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tabLabel,
                                )
                            },
                            label = {
                                Text(
                                    text = tabLabel,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = NodeDeckColors.CyberTeal,
                                selectedTextColor = NodeDeckColors.CyberTeal,
                                indicatorColor = NodeDeckColors.CyberTealDim,
                                unselectedIconColor = NodeDeckColors.TextSecondary,
                                unselectedTextColor = NodeDeckColors.TextSecondary,
                            ),
                        )
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .background(NodeDeckColors.PureBlack),
            ) {
                when (DashboardTab.entries[selectedTab]) {
                    DashboardTab.OVERVIEW -> OverviewTab(state = state, actions = actions)
                    DashboardTab.AI_VISION -> AiVisionTab(
                        state = state,
                        actions = actions,
                        onPickOnnxModel = onPickOnnxModel,
                        onPickPoseModel = onPickPoseModel,
                        onPickHandModel = onPickHandModel,
                    )
                    DashboardTab.PROTOCOLS -> ProtocolsTab(state = state, actions = actions)
                    DashboardTab.TELEOP -> TeleopTab(state = state, actions = actions)
                    DashboardTab.SETTINGS -> SettingsTab(
                        state = state,
                        actions = actions,
                        onRequestLocationPermission = onRequestLocationPermission,
                        onBuyMonthly = onBuyMonthly,
                        onBuyLifetime = onBuyLifetime,
                    )
                }
            }
        }

        // OLED Ultra-Low-Power Mode full-screen pure-black overlay
        BackHandler(enabled = state.oledLowPowerMode) {
            actions.toggleOledLowPower(false)
        }
        if (state.oledLowPowerMode) {
            OledLowPowerOverlay(
                state = state,
                onExit = { actions.toggleOledLowPower(false) },
                onEstopClick = {
                    if (state.estopActive) {
                        showReleaseEstopDialog = true
                    } else {
                        actions.triggerEstop()
                    }
                },
            )
        }

        // Explicit confirmation dialog to release latched E-STOP
        if (showReleaseEstopDialog) {
            val s = LocalStrings.current
            AlertDialog(
                onDismissRequest = { showReleaseEstopDialog = false },
                containerColor = NodeDeckColors.CardSurface,
                titleContentColor = NodeDeckColors.TextPrimary,
                textContentColor = NodeDeckColors.TextSecondary,
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = NodeDeckColors.AmberWarning,
                    )
                },
                title = { Text(s.estopDialogTitle) },
                text = { Text(s.estopDialogBody) },
                confirmButton = {
                    Button(
                        onClick = {
                            showReleaseEstopDialog = false
                            actions.clearEstop()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NodeDeckColors.AmberWarning,
                            contentColor = NodeDeckColors.PureBlack,
                        ),
                    ) {
                        Text(s.estopDialogConfirm, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showReleaseEstopDialog = false }) {
                        Text(s.cancel, color = NodeDeckColors.TextPrimary)
                    }
                },
            )
        }
    }
}

// =============================================================================
// Persistent Top Telemetry Bar & E-STOP Banner
// =============================================================================

@Composable
private fun PersistentTelemetryTopBar(
    state: NodeUiState,
    onEstopClick: () -> Unit,
    onToggleOled: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val wsUrl = "ws://${state.localIp}:${state.foxglovePort}"
    val batteryText = state.latestDeviceStatus?.let { "${it.battery_pct}%" } ?: "--%"
    val tempText = state.latestDeviceStatus?.let {
        String.format(Locale.US, "%.1f°C", it.battery_temp_c)
    } ?: "--°C"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Left: status pill + IP + battery/temp
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                StatusPill(
                    text = if (state.serviceRunning) "NODE 运行中" else "NODE 待机",
                    color = if (state.serviceRunning) NodeDeckColors.RoboticsEmerald else NodeDeckColors.TextSecondary,
                    bgColor = if (state.serviceRunning) NodeDeckColors.EmeraldDim else NodeDeckColors.CardSurfaceElevated,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.BatteryChargingFull,
                        contentDescription = null,
                        tint = NodeDeckColors.TextSecondary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = batteryText,
                        style = NodeDeckMono.Small,
                        color = NodeDeckColors.TextPrimary,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Thermostat,
                        contentDescription = null,
                        tint = NodeDeckColors.TextSecondary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = tempText,
                        style = NodeDeckMono.Small,
                        color = NodeDeckColors.TextSecondary,
                    )
                }
            }
            Text(
                text = wsUrl,
                style = NodeDeckMono.Small,
                color = NodeDeckColors.CyberTeal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable {
                    clipboard.setText(AnnotatedString(wsUrl))
                },
            )
        }

        // Quick OLED low-power icon toggle
        IconButton(
            onClick = onToggleOled,
            modifier = Modifier
                .size(40.dp)
                .background(NodeDeckColors.CardSurface, RoundedCornerShape(10.dp))
                .border(1.dp, NodeDeckColors.CardBorder, RoundedCornerShape(10.dp)),
        ) {
            Icon(
                imageVector = Icons.Filled.DarkMode,
                contentDescription = LocalStrings.current.oledToggleDesc,
                tint = if (state.oledLowPowerMode) NodeDeckColors.CyberTeal else NodeDeckColors.TextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }

        // Always-accessible Giant Red E-STOP Button
        Button(
            onClick = onEstopClick,
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (state.estopActive) Color.White else NodeDeckColors.EstopCrimson,
                contentColor = if (state.estopActive) NodeDeckColors.EstopCrimson else Color.White,
            ),
            border = BorderStroke(
                width = 2.dp,
                color = if (state.estopActive) NodeDeckColors.EstopCrimson else Color(0xFFFF6E87),
            ),
            modifier = Modifier.height(48.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = "E-STOP",
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (state.estopActive) LocalStrings.current.estopActiveLabel else LocalStrings.current.estopButton,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 13.sp,
                letterSpacing = 0.5.sp,
            )
        }
    }
}

@Composable
private fun EstopFlashingBanner(
    onReleaseClick: () -> Unit,
) {
    val transition = rememberInfiniteTransition(label = "estopFlash")
    val bannerBg by transition.animateColor(
        initialValue = NodeDeckColors.EstopCrimson,
        targetValue = NodeDeckColors.EstopCrimsonDark,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 550),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "estopBgColor",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(bannerBg)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
        ) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = LocalStrings.current.estopBannerTitle,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp,
            )
        }
        Surface(
            onClick = onReleaseClick,
            shape = RoundedCornerShape(8.dp),
            color = Color.Black.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.8f)),
        ) {
            Text(
                text = "解除急停",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            )
        }
    }
}

// =============================================================================
// OLED Ultra-Low-Power Mode Full-Screen Overlay
// =============================================================================

@Composable
private fun OledLowPowerOverlay(
    state: NodeUiState,
    onExit: () -> Unit,
    onEstopClick: () -> Unit,
) {
    val totalHz = state.topicStats.sumOf { it.approxHz }
    val batteryText = state.latestDeviceStatus?.let {
        "${it.battery_pct}% · ${String.format(Locale.US, "%.1f°C", it.battery_temp_c)}"
    } ?: "--% · --°C"

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(NodeDeckColors.PureBlack)
            .pointerInput(onExit) {
                detectTapGestures(
                    onDoubleTap = { onExit() },
                )
            }
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
    ) {
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "NODEDECK · OLED 低功耗监控",
                style = NodeDeckMono.Label,
                color = Color(0xFF8FA3B8),
            )
            Text(
                text = if (state.serviceRunning) "NODE ONLINE" else "NODE STANDBY",
                style = NodeDeckMono.Large,
                color = if (state.serviceRunning) NodeDeckColors.RoboticsEmerald else Color(0xFFB0BEC5),
            )
            Text(
                text = "ws://${state.localIp}:${state.foxglovePort}",
                style = NodeDeckMono.Medium,
                color = NodeDeckColors.CyberTeal,
            )
            Text(
                text = String.format(
                    Locale.US,
                    "BUS %.1f Hz · %d TOPICS · FG %d CLI",
                    totalHz,
                    state.topicStats.size,
                    state.foxgloveClients,
                ),
                style = NodeDeckMono.Small,
                color = Color(0xFFA0B0C0),
            )
            if (state.recordingStatus.isRecording) {
                Text(
                    text = "REC ${formatDurationMs(state.recordingStatus.durationMs)} · ${state.recordingStatus.messageCount} MSGS · ${formatBytes(state.recordingStatus.bytesWritten)}",
                    style = NodeDeckMono.Medium,
                    color = Color(0xFFFF526F),
                )
            }
            Text(
                text = "PWR $batteryText · HW ${state.hardwareState.name}",
                style = NodeDeckMono.Small,
                color = Color(0xFFA0B0C0),
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Safety E-STOP remains accessible even in ultra-low-power mode
            OutlinedButton(
                onClick = onEstopClick,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(
                    width = 2.dp,
                    color = if (state.estopActive) NodeDeckColors.EstopCrimson else Color(0xFFD50032),
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (state.estopActive) NodeDeckColors.EstopBannerBg else NodeDeckColors.PureBlack,
                    contentColor = Color(0xFFFF4D6D),
                ),
                modifier = Modifier
                    .fillMaxWidth(0.82f)
                    .height(56.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (state.estopActive) LocalStrings.current.oledEstopRelease else LocalStrings.current.oledEstopTrigger,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // High-visibility exit button on pure black OLED background
            OutlinedButton(
                onClick = onExit,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.5.dp, NodeDeckColors.CyberTeal),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = Color(0xFF0A141A),
                    contentColor = NodeDeckColors.CyberTeal,
                ),
                modifier = Modifier
                    .fillMaxWidth(0.82f)
                    .height(52.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.LightMode,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = LocalStrings.current.oledExitButton,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
            }

            Text(
                text = LocalStrings.current.oledExitHint,
                fontSize = 12.sp,
                color = Color(0xFF7D90A3),
                textAlign = TextAlign.Center,
            )
        }
    }
}

// =============================================================================
// Tab 1: 总览 (Overview)
// =============================================================================

@Composable
private fun OverviewTab(
    state: NodeUiState,
    actions: NodeUiActions,
) {
    val clipboard = LocalClipboardManager.current
    val s = LocalStrings.current
    var taskDesc by rememberSaveable { mutableStateOf(state.episodeTaskDescription) }
    val foxgloveUrl = "ws://${state.localIp}:${state.foxglovePort}"
    val httpDownloadUrl = "http://${state.localIp}:${state.httpDownloadPort}/"

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Node Runtime Control Card
        item {
            GeekCard(title = s.nodeRuntimeTitle) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = {
                            if (state.serviceRunning) {
                                actions.stopNodeService()
                            } else {
                                actions.startNodeService()
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (state.serviceRunning) {
                                NodeDeckColors.AmberDim
                            } else {
                                NodeDeckColors.RoboticsEmerald
                            },
                            contentColor = if (state.serviceRunning) {
                                NodeDeckColors.AmberWarning
                            } else {
                                NodeDeckColors.PureBlack
                            },
                        ),
                    ) {
                        Icon(
                            imageVector = if (state.serviceRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                            contentDescription = null,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (state.serviceRunning) s.stopNode else s.startNode,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    OutlinedButton(
                        onClick = { actions.toggleOledLowPower(true) },
                        modifier = Modifier.height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, NodeDeckColors.CardBorder),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DarkMode,
                            contentDescription = null,
                            tint = NodeDeckColors.CyberTeal,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(s.oledLowPowerShort, color = NodeDeckColors.TextPrimary, fontSize = 12.sp)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Active protocol & subsystem badges
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusPill(
                        text = "Foxglove ${if (state.foxgloveEnabled) "(${state.foxgloveClients})" else "OFF"}",
                        color = if (state.foxgloveEnabled) NodeDeckColors.CyberTeal else NodeDeckColors.TextDim,
                        bgColor = if (state.foxgloveEnabled) NodeDeckColors.CyberTealDim else NodeDeckColors.PureBlack,
                    )
                    StatusPill(
                        text = "MAVLink ${if (state.mavlinkEnabled) state.mavlinkMode.name else "OFF"}",
                        color = if (state.mavlinkEnabled) NodeDeckColors.RoboticsEmerald else NodeDeckColors.TextDim,
                        bgColor = if (state.mavlinkEnabled) NodeDeckColors.EmeraldDim else NodeDeckColors.PureBlack,
                    )
                    StatusPill(
                        text = "Zenoh ${if (state.zenohEnabled) (if (state.zenohStats.connected) "ONLINE" else "ON") else "OFF"}",
                        color = if (state.zenohEnabled) NodeDeckColors.AmberWarning else NodeDeckColors.TextDim,
                        bgColor = if (state.zenohEnabled) NodeDeckColors.AmberDim else NodeDeckColors.PureBlack,
                    )
                    StatusPill(
                        text = "Vision: ${state.activeVisionBackend}",
                        color = NodeDeckColors.TextPrimary,
                        bgColor = NodeDeckColors.CardSurfaceElevated,
                    )
                }
            }
        }

        // 2. Quick Connect Cards
        item {
            val s = LocalStrings.current
            GeekCard(title = s.lanQuickConnect) {
                CopyableEndpointRow(
                    label = s.foxgloveWsLabel,
                    url = foxgloveUrl,
                    badge = String.format(Locale.US, s.clientsCountFmt, state.foxgloveClients),
                    onCopy = { clipboard.setText(AnnotatedString(foxgloveUrl)) },
                )
                Spacer(modifier = Modifier.height(8.dp))
                CopyableEndpointRow(
                    label = s.httpDownloadLabel,
                    url = httpDownloadUrl,
                    badge = String.format(Locale.US, s.filesCountFmt, state.recordedFiles.size),
                    onCopy = { clipboard.setText(AnnotatedString(httpDownloadUrl)) },
                )
            }
        }

        // 2b. LeRobot v2.1 Export & Multi-Phone LAN Sync
        item {
            DeviceAndGnssHealthCard(state = state)
        }

        item {
            LeRobotAndSyncCard(state = state, actions = actions)
        }

        // 3. MCAP Episode Recording Bar
        item {
            val rec = state.recordingStatus
            GeekCard(
                title = s.mcapCardTitle,
                trailing = {
                    if (rec.isRecording) {
                        StatusPill(
                            text = "REC ${formatDurationMs(rec.durationMs)}",
                            color = NodeDeckColors.EstopCrimson,
                            bgColor = NodeDeckColors.EstopBannerBg,
                        )
                    } else {
                        Text(
                            text = s.mcapIdle,
                            style = NodeDeckMono.Small,
                            color = NodeDeckColors.TextSecondary,
                        )
                    }
                },
            ) {
                OutlinedTextField(
                    value = taskDesc,
                    onValueChange = { taskDesc = it },
                    label = { Text("任务描述 (Episode Task Description)", fontSize = 11.sp) },
                    singleLine = true,
                    enabled = !rec.isRecording,
                    modifier = Modifier.fillMaxWidth(),
                    colors = geekTextFieldColors(),
                    textStyle = NodeDeckMono.Medium.copy(color = NodeDeckColors.TextPrimary),
                )

                if (rec.isRecording) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(NodeDeckColors.PureBlack, RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "ID: ${rec.activeEpisodeId ?: "-"}",
                            style = NodeDeckMono.Small,
                            color = NodeDeckColors.TextSecondary,
                        )
                        Text(
                            text = "${rec.messageCount} msgs · ${formatBytes(rec.bytesWritten)}",
                            style = NodeDeckMono.Small,
                            color = NodeDeckColors.CyberTeal,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (!rec.isRecording) {
                    Button(
                        onClick = { actions.startRecording(taskDesc.ifBlank { "teleop demonstration" }) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NodeDeckColors.EstopCrimson,
                            contentColor = Color.White,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.FiberManualRecord,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("开始录制 MCAP Episode", fontWeight = FontWeight.Bold)
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { actions.stopRecording(success = true) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NodeDeckColors.RoboticsEmerald,
                                contentColor = NodeDeckColors.PureBlack,
                            ),
                        ) {
                            Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("保存结束", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { actions.discardRecording() },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, NodeDeckColors.EstopCrimson.copy(alpha = 0.6f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = NodeDeckColors.EstopCrimson),
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("丢弃")
                        }
                    }
                }
            }
        }

        // 4. Live 6-DoF Pose & IMU Telemetry Readout
        item {
            GeekCard(
                title = "实时 6-DoF 位姿与 IMU (REP-103)",
                trailing = {
                    val tracking = state.latestOdom?.tracking_state ?: TrackingState.UNAVAILABLE
                    val color = when (tracking) {
                        TrackingState.TRACKING -> NodeDeckColors.RoboticsEmerald
                        TrackingState.PAUSED -> NodeDeckColors.AmberWarning
                        TrackingState.LOST -> NodeDeckColors.EstopCrimson
                        TrackingState.UNAVAILABLE -> NodeDeckColors.TextDim
                    }
                    StatusPill(text = tracking.name, color = color, bgColor = NodeDeckColors.PureBlack)
                },
            ) {
                val pos = state.latestOdom?.pose?.position
                val rpyDeg = state.latestOdom?.pose?.orientation?.toEulerRpy()?.let {
                    Triple(
                        Math.toDegrees(it.x),
                        Math.toDegrees(it.y),
                        Math.toDegrees(it.z),
                    )
                }
                val accel = state.latestImu?.accel
                val gyro = state.latestImu?.gyro

                TelemetryTripletRow(
                    title = "位置 Position (m)",
                    aLabel = "X",
                    aVal = pos?.x,
                    bLabel = "Y",
                    bVal = pos?.y,
                    cLabel = "Z",
                    cVal = pos?.z,
                    accent = NodeDeckColors.CyberTeal,
                )
                Spacer(modifier = Modifier.height(6.dp))
                TelemetryTripletRow(
                    title = "姿态 Euler RPY (°)",
                    aLabel = "R",
                    aVal = rpyDeg?.first,
                    bLabel = "P",
                    bVal = rpyDeg?.second,
                    cLabel = "Y",
                    cVal = rpyDeg?.third,
                    accent = NodeDeckColors.RoboticsEmerald,
                )
                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = NodeDeckColors.CardBorder)
                Spacer(modifier = Modifier.height(8.dp))
                TelemetryTripletRow(
                    title = "加速度 Accel (m/s²)",
                    aLabel = "ax",
                    aVal = accel?.x,
                    bLabel = "ay",
                    bVal = accel?.y,
                    cLabel = "az",
                    cVal = accel?.z,
                    accent = NodeDeckColors.AmberWarning,
                )
                Spacer(modifier = Modifier.height(6.dp))
                TelemetryTripletRow(
                    title = "陀螺仪 Gyro (rad/s)",
                    aLabel = "gx",
                    aVal = gyro?.x,
                    bLabel = "gy",
                    bVal = gyro?.y,
                    cLabel = "gz",
                    cVal = gyro?.z,
                    accent = NodeDeckColors.TextPrimary,
                )
            }
        }

        // 5. Live Topic Hz Monitor
        item {
            GeekCard(
                title = "Topic 实时频率监控 (NodeBus Hz)",
                trailing = {
                    Text(
                        text = "${state.topicStats.size} 活跃",
                        style = NodeDeckMono.Small,
                        color = NodeDeckColors.CyberTeal,
                    )
                },
            ) {
                if (state.topicStats.isEmpty()) {
                    Text(
                        text = "暂无数据流，请点击上方「启动节点」开始采集传感器与总线数据。",
                        style = NodeDeckMono.Small,
                        color = NodeDeckColors.TextDim,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.topicStats.forEach { stat ->
                            TopicStatRow(stat = stat)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CopyableEndpointRow(
    label: String,
    url: String,
    badge: String,
    onCopy: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(NodeDeckColors.PureBlack, RoundedCornerShape(10.dp))
            .border(1.dp, NodeDeckColors.CardBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = label,
                    fontSize = 11.sp,
                    color = NodeDeckColors.TextSecondary,
                )
                Text(
                    text = badge,
                    style = NodeDeckMono.Label,
                    color = NodeDeckColors.RoboticsEmerald,
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = url,
                style = NodeDeckMono.Medium,
                color = NodeDeckColors.CyberTeal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onCopy, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = Icons.Filled.ContentCopy,
                contentDescription = "复制地址",
                tint = NodeDeckColors.TextSecondary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun TelemetryTripletRow(
    title: String,
    aLabel: String,
    aVal: Double?,
    bLabel: String,
    bVal: Double?,
    cLabel: String,
    cVal: Double?,
    accent: Color,
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = title,
            style = NodeDeckMono.Label,
            color = NodeDeckColors.TextSecondary,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TelemetryCell(label = aLabel, value = aVal, accent = accent, modifier = Modifier.weight(1f))
            TelemetryCell(label = bLabel, value = bVal, accent = accent, modifier = Modifier.weight(1f))
            TelemetryCell(label = cLabel, value = cVal, accent = accent, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun TelemetryCell(
    label: String,
    value: Double?,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(NodeDeckColors.PureBlack, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = NodeDeckMono.Small, color = NodeDeckColors.TextDim)
        Text(
            text = value?.let { String.format(Locale.US, "%+.2f", it) } ?: "--",
            style = NodeDeckMono.Medium,
            color = if (value != null) accent else NodeDeckColors.TextDim,
        )
    }
}

@Composable
private fun TopicStatRow(stat: TopicStats) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(NodeDeckColors.PureBlack, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stat.topic,
                style = NodeDeckMono.Small,
                color = NodeDeckColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${stat.messageCount} msgs · ${formatBytes(stat.bytesTotal)}",
                style = NodeDeckMono.Label,
                color = NodeDeckColors.TextDim,
            )
        }
        Text(
            text = String.format(Locale.US, "%5.1f Hz", stat.approxHz),
            style = NodeDeckMono.Medium,
            color = if (stat.approxHz >= 1.0) NodeDeckColors.RoboticsEmerald else NodeDeckColors.AmberWarning,
        )
    }
}

// =============================================================================
// Tab 2: 协议 (Protocols)
// =============================================================================

@Composable
private fun ProtocolsTab(
    state: NodeUiState,
    actions: NodeUiActions,
) {
    val clipboard = LocalClipboardManager.current

    // Local draft state for MAVLink
    var mavEnabled by remember(state.mavlinkEnabled) { mutableStateOf(state.mavlinkEnabled) }
    var mavMode by remember(state.mavlinkMode) { mutableStateOf(state.mavlinkMode) }
    var mavHost by remember(state.mavlinkTargetHost) { mutableStateOf(state.mavlinkTargetHost) }
    var mavTargetPort by remember(state.mavlinkTargetPort) { mutableStateOf(state.mavlinkTargetPort.toString()) }
    var mavLocalPort by remember(state.mavlinkLocalPort) { mutableStateOf(state.mavlinkLocalPort.toString()) }

    // Local draft state for Zenoh
    var zenohEnabled by remember(state.zenohEnabled) { mutableStateOf(state.zenohEnabled) }
    var zenohMode by remember(state.zenohMode) { mutableStateOf(state.zenohMode) }
    var zenohHost by remember(state.zenohHost) { mutableStateOf(state.zenohHost) }
    var zenohPort by remember(state.zenohPort) { mutableStateOf(state.zenohPort.toString()) }
    var zenohRobotId by remember(state.zenohRobotId) { mutableStateOf(state.zenohRobotId) }
    var zenohProfile by remember(state.zenohProfile) { mutableStateOf(state.zenohProfile) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Foxglove WebSocket + HTTP .mcap Server Card
        GeekCard(
            title = "1. Foxglove WebSocket & HTTP .mcap",
            trailing = {
                Switch(
                    checked = state.foxgloveEnabled,
                    onCheckedChange = { actions.setFoxgloveEnabled(it) },
                    colors = geekSwitchColors(),
                )
            },
        ) {
            val wsUrl = "ws://${state.localIp}:${state.foxglovePort}"
            val httpUrl = "http://${state.localIp}:${state.httpDownloadPort}/"
            Text(
                text = "协议: foxglove.websocket.v1 · 已连客户端: ${state.foxgloveClients}",
                style = NodeDeckMono.Small,
                color = NodeDeckColors.TextSecondary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            CopyableEndpointRow(
                label = "WebSocket 实时流",
                url = wsUrl,
                badge = if (state.foxgloveEnabled) "ACTIVE" else "OFF",
                onCopy = { clipboard.setText(AnnotatedString(wsUrl)) },
            )
            Spacer(modifier = Modifier.height(6.dp))
            CopyableEndpointRow(
                label = "LAN HTTP .mcap 下载服务",
                url = httpUrl,
                badge = "${state.recordedFiles.size} 录包",
                onCopy = { clipboard.setText(AnnotatedString(httpUrl)) },
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Folder,
                        contentDescription = null,
                        tint = NodeDeckColors.CyberTeal,
                        modifier = Modifier.size(16.dp),
                    )
                    Text("本地已录制 .mcap 文件", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                IconButton(
                    onClick = { actions.refreshRecordedFiles() },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "刷新文件列表",
                        tint = NodeDeckColors.TextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (state.recordedFiles.isEmpty()) {
                Text(
                    text = "暂无录制文件",
                    style = NodeDeckMono.Small,
                    color = NodeDeckColors.TextDim,
                    modifier = Modifier.padding(top = 4.dp),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(NodeDeckColors.PureBlack, RoundedCornerShape(8.dp))
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    state.recordedFiles.take(8).forEach { fileName ->
                        Text(
                            text = "• $fileName",
                            style = NodeDeckMono.Small,
                            color = NodeDeckColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // 2. MAVLink v2 Card
        GeekCard(
            title = "2. MAVLink v2 (PX4 / ArduPilot)",
            trailing = {
                Switch(
                    checked = mavEnabled,
                    onCheckedChange = { mavEnabled = it },
                    colors = geekSwitchColors(),
                )
            },
        ) {
            Text(
                text = "传输模式 (Transport Mode)",
                style = NodeDeckMono.Label,
                color = NodeDeckColors.TextSecondary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MavlinkTransportMode.entries.forEach { mode ->
                    val label = when (mode) {
                        MavlinkTransportMode.UDP -> "UDP"
                        MavlinkTransportMode.TCP -> "TCP"
                        MavlinkTransportMode.CALLBACK -> "Serial / Callback"
                    }
                    GeekFilterChip(
                        selected = mavMode == mode,
                        label = label,
                        onClick = { mavMode = mode },
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = mavHost,
                onValueChange = { mavHost = it },
                label = { Text("目标 IP / Host", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = geekTextFieldColors(),
                textStyle = NodeDeckMono.Medium.copy(color = NodeDeckColors.TextPrimary),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = mavTargetPort,
                    onValueChange = { mavTargetPort = it.filter(Char::isDigit) },
                    label = { Text("目标端口 (14550)", fontSize = 11.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                    colors = geekTextFieldColors(),
                    textStyle = NodeDeckMono.Medium.copy(color = NodeDeckColors.TextPrimary),
                )
                OutlinedTextField(
                    value = mavLocalPort,
                    onValueChange = { mavLocalPort = it.filter(Char::isDigit) },
                    label = { Text("本地端口 (14540)", fontSize = 11.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                    colors = geekTextFieldColors(),
                    textStyle = NodeDeckMono.Medium.copy(color = NodeDeckColors.TextPrimary),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = {
                    actions.configureMavlink(
                        enabled = mavEnabled,
                        mode = mavMode,
                        host = mavHost.trim().ifBlank { "192.168.1.100" },
                        targetPort = mavTargetPort.toIntOrNull()?.coerceIn(1, 65535) ?: 14550,
                        localPort = mavLocalPort.toIntOrNull()?.coerceIn(1, 65535) ?: 14540,
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = NodeDeckColors.CyberTeal,
                    contentColor = NodeDeckColors.PureBlack,
                ),
            ) {
                Text("应用 MAVLink 配置 (Apply)", fontWeight = FontWeight.Bold)
            }
        }

        // 3. Zenoh Card
        GeekCard(
            title = "3. Zenoh / ROS 2 桥接",
            trailing = {
                Switch(
                    checked = zenohEnabled,
                    onCheckedChange = { zenohEnabled = it },
                    colors = geekSwitchColors(),
                )
            },
        ) {
            Text(
                text = "传输方式 (Transport Mode)",
                style = NodeDeckMono.Label,
                color = NodeDeckColors.TextSecondary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ZenohTransportMode.entries.forEach { mode ->
                    val label = when (mode) {
                        ZenohTransportMode.REST_BRIDGE -> "REST + SSE"
                        ZenohTransportMode.LAN_TCP_BRIDGE -> "LAN TCP"
                        ZenohTransportMode.LAN_UDP_BRIDGE -> "LAN UDP"
                    }
                    GeekFilterChip(
                        selected = zenohMode == mode,
                        label = label,
                        onClick = {
                            zenohMode = mode
                            zenohPort = ZenohConfig.defaultPortFor(mode).toString()
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "命名空间规范 (Namespace Profile)",
                style = NodeDeckMono.Label,
                color = NodeDeckColors.TextSecondary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GeekFilterChip(
                    selected = zenohProfile == ZenohNamespaceProfile.NODEDECK_STANDARD,
                    label = "NodeDeck 标准",
                    onClick = { zenohProfile = ZenohNamespaceProfile.NODEDECK_STANDARD },
                )
                GeekFilterChip(
                    selected = zenohProfile == ZenohNamespaceProfile.ROS2_ZENOH_BRIDGE,
                    label = "ROS2 rt/",
                    onClick = { zenohProfile = ZenohNamespaceProfile.ROS2_ZENOH_BRIDGE },
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = zenohHost,
                    onValueChange = { zenohHost = it },
                    label = { Text("Router Host", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1.4f),
                    colors = geekTextFieldColors(),
                    textStyle = NodeDeckMono.Medium.copy(color = NodeDeckColors.TextPrimary),
                )
                OutlinedTextField(
                    value = zenohPort,
                    onValueChange = { zenohPort = it.filter(Char::isDigit) },
                    label = { Text("Port", fontSize = 11.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(0.8f),
                    colors = geekTextFieldColors(),
                    textStyle = NodeDeckMono.Medium.copy(color = NodeDeckColors.TextPrimary),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = zenohRobotId,
                onValueChange = { zenohRobotId = it },
                label = { Text("Robot ID (用于 nodedeck/<id>/...)", fontSize = 11.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = geekTextFieldColors(),
                textStyle = NodeDeckMono.Medium.copy(color = NodeDeckColors.TextPrimary),
            )

            // Live Zenoh TX / RX / Drop stats
            Spacer(modifier = Modifier.height(8.dp))
            val zStats = state.zenohStats
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(NodeDeckColors.PureBlack, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    text = if (zStats.connected) "CONNECTED" else "IDLE",
                    color = if (zStats.connected) NodeDeckColors.RoboticsEmerald else NodeDeckColors.TextDim,
                    bgColor = if (zStats.connected) NodeDeckColors.EmeraldDim else NodeDeckColors.CardSurfaceElevated,
                )
                Text(
                    text = "TX ${zStats.txCount} · RX ${zStats.rxCount} · DROP ${zStats.droppedByRateLimit}",
                    style = NodeDeckMono.Small,
                    color = NodeDeckColors.CyberTeal,
                )
            }
            if (!zStats.lastError.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "ERR: ${zStats.lastError}",
                    style = NodeDeckMono.Small,
                    color = NodeDeckColors.EstopCrimson,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = {
                    actions.configureZenoh(
                        enabled = zenohEnabled,
                        mode = zenohMode,
                        host = zenohHost.trim().ifBlank { "192.168.1.100" },
                        port = zenohPort.toIntOrNull()?.coerceIn(1, 65535) ?: ZenohConfig.defaultPortFor(zenohMode),
                        robotId = zenohRobotId.trim().ifBlank { "nodedeck01" },
                        profile = zenohProfile,
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = NodeDeckColors.CyberTeal,
                    contentColor = NodeDeckColors.PureBlack,
                ),
            ) {
                Text("应用 Zenoh 配置 (Apply)", fontWeight = FontWeight.Bold)
            }
        }
    }
}

// =============================================================================
// Tab 3: 控车 (Teleop & Hardware)
// =============================================================================

@Composable
private fun TeleopTab(
    state: NodeUiState,
    actions: NodeUiActions,
) {
    var selectedTransport by remember(state.hardwareTransportType) { mutableStateOf(state.hardwareTransportType) }
    var selectedWireMode by remember(state.wireProtocolMode) { mutableStateOf(state.wireProtocolMode) }
    var remoteHost by remember(state.hardwareRemoteHost) { mutableStateOf(state.hardwareRemoteHost) }
    var remotePort by remember(state.hardwareRemotePort) { mutableStateOf(state.hardwareRemotePort.toString()) }
    var usbBaud by remember(state.usbBaudRate) { mutableStateOf(state.usbBaudRate.toString()) }
    var bleAddress by remember(state.bleDeviceAddress) { mutableStateOf(state.bleDeviceAddress) }

    var maxLinSlider by remember(state.maxLinearMps) { mutableFloatStateOf(state.maxLinearMps.toFloat()) }
    var maxAngSlider by remember(state.maxAngularRadPs) { mutableFloatStateOf(state.maxAngularRadPs.toFloat()) }
    var watchdogSlider by remember(state.watchdogTimeoutMs) { mutableFloatStateOf(state.watchdogTimeoutMs.toFloat()) }

    var serialMonitorExpanded by rememberSaveable { mutableStateOf(false) }

    val isConnected = state.hardwareState == TransportState.CONNECTED ||
        state.hardwareState == TransportState.CONNECTING

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Hardware Link Configuration Card
        GeekCard(
            title = "下位机硬件直连 (Hardware Link)",
            trailing = {
                val (badgeColor, badgeBg) = when (state.hardwareState) {
                    TransportState.CONNECTED -> NodeDeckColors.RoboticsEmerald to NodeDeckColors.EmeraldDim
                    TransportState.CONNECTING -> NodeDeckColors.AmberWarning to NodeDeckColors.AmberDim
                    TransportState.ERROR -> NodeDeckColors.EstopCrimson to NodeDeckColors.EstopBannerBg
                    TransportState.DISCONNECTED -> NodeDeckColors.TextSecondary to NodeDeckColors.PureBlack
                }
                StatusPill(
                    text = state.hardwareLabel.ifBlank { state.hardwareState.name },
                    color = badgeColor,
                    bgColor = badgeBg,
                )
            },
        ) {
            Text(
                text = "链路方式 (Transport)",
                style = NodeDeckMono.Label,
                color = NodeDeckColors.TextSecondary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val transportOptions = listOf(
                    TransportType.WIFI_UDP to "Wi-Fi UDP",
                    TransportType.WIFI_TCP to "Wi-Fi TCP",
                    TransportType.USB_SERIAL to "USB-OTG 串口",
                    TransportType.BLE_NUS to "BLE UART",
                    TransportType.LOOPBACK to "Loopback",
                )
                transportOptions.forEach { (type, label) ->
                    GeekFilterChip(
                        selected = selectedTransport == type,
                        label = label,
                        onClick = { selectedTransport = type },
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "线协议编码 (Wire Protocol)",
                style = NodeDeckMono.Label,
                color = NodeDeckColors.TextSecondary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GeekFilterChip(
                    selected = selectedWireMode == WireProtocolMode.JSON_LINES,
                    label = "JSON-Lines (ESP32/Arduino)",
                    onClick = { selectedWireMode = WireProtocolMode.JSON_LINES },
                )
                GeekFilterChip(
                    selected = selectedWireMode == WireProtocolMode.BINARY_CRC16,
                    label = "Binary CRC16 (STM32)",
                    onClick = { selectedWireMode = WireProtocolMode.BINARY_CRC16 },
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Dynamic fields for selected transport
            when (selectedTransport) {
                TransportType.WIFI_UDP, TransportType.WIFI_TCP -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = remoteHost,
                            onValueChange = { remoteHost = it },
                            label = { Text("MCU IP 地址", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1.4f),
                            colors = geekTextFieldColors(),
                            textStyle = NodeDeckMono.Medium.copy(color = NodeDeckColors.TextPrimary),
                        )
                        OutlinedTextField(
                            value = remotePort,
                            onValueChange = { remotePort = it.filter(Char::isDigit) },
                            label = { Text("端口", fontSize = 11.sp) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(0.8f),
                            colors = geekTextFieldColors(),
                            textStyle = NodeDeckMono.Medium.copy(color = NodeDeckColors.TextPrimary),
                        )
                    }
                }

                TransportType.USB_SERIAL -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(115200, 230400, 460800, 921600).forEach { baud ->
                            GeekFilterChip(
                                selected = usbBaud == baud.toString(),
                                label = "$baud bps",
                                onClick = { usbBaud = baud.toString() },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedTextField(
                        value = usbBaud,
                        onValueChange = { usbBaud = it.filter(Char::isDigit) },
                        label = { Text("自定义波特率 (Baud Rate)", fontSize = 11.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                        colors = geekTextFieldColors(),
                        textStyle = NodeDeckMono.Medium.copy(color = NodeDeckColors.TextPrimary),
                    )
                }

                TransportType.BLE_NUS -> {
                    OutlinedTextField(
                        value = bleAddress,
                        onValueChange = { bleAddress = it },
                        label = { Text("BLE MAC 地址或设备名 (Nordic UART)", fontSize = 11.sp) },
                        placeholder = { Text("AA:BB:CC:DD:EE:FF 或留空自动扫描", fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = geekTextFieldColors(),
                        textStyle = NodeDeckMono.Medium.copy(color = NodeDeckColors.TextPrimary),
                    )
                }

                TransportType.LOOPBACK -> {
                    Text(
                        text = "Loopback 干跑环回模式：所有 TX 指令将直接回显至串口监控器，适合无硬件调试。",
                        style = NodeDeckMono.Small,
                        color = NodeDeckColors.TextSecondary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = {
                    if (isConnected) {
                        actions.disconnectHardware()
                    } else {
                        actions.connectHardware(
                            type = selectedTransport,
                            wireMode = selectedWireMode,
                            remoteHost = remoteHost.trim().ifBlank { "192.168.1.50" },
                            remotePort = remotePort.toIntOrNull()?.coerceIn(1, 65535) ?: 9000,
                            usbBaudRate = usbBaud.toIntOrNull()?.coerceAtLeast(9600) ?: 115200,
                            bleAddress = bleAddress.trim(),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isConnected) NodeDeckColors.AmberDim else NodeDeckColors.RoboticsEmerald,
                    contentColor = if (isConnected) NodeDeckColors.AmberWarning else NodeDeckColors.PureBlack,
                ),
            ) {
                Icon(
                    imageVector = if (isConnected) Icons.Filled.LinkOff else Icons.Filled.Link,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isConnected) "断开硬件连接 (Disconnect)" else "连接下位机 (Connect)",
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // 2. Virtual Joystick Card
        GeekCard(
            title = "虚拟摇杆控车 (/cmd_vel · 20Hz)",
            trailing = {
                Text(
                    text = "支持蓝牙/USB手柄 (B键急停)",
                    style = NodeDeckMono.Label,
                    color = NodeDeckColors.TextSecondary,
                )
            },
        ) {
            VirtualJoystick(
                maxLinearMps = state.maxLinearMps,
                maxAngularRadPs = state.maxAngularRadPs,
                enabled = !state.estopActive,
                estopActive = state.estopActive,
                onVelocityCommand = { vx, wz ->
                    actions.sendTeleopCmdVel(
                        linearX = vx,
                        linearY = 0.0,
                        angularZ = wz,
                        source = "joystick",
                    )
                },
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = { actions.sendTeleopCmdVel(0.0, 0.0, 0.0, source = "joystick_zero") },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, NodeDeckColors.CardBorder),
            ) {
                Text("发送零速指令 (Zero Velocity)", color = NodeDeckColors.TextPrimary, fontSize = 12.sp)
            }
        }

        // 3. Safety Limits & Watchdog Sliders Card
        GeekCard(title = "安全限幅与看门狗 (Safety & Watchdog)") {
            SafetySliderRow(
                label = "最大线速度 (Max Linear)",
                valueText = String.format(Locale.US, "%.2f m/s", maxLinSlider),
                value = maxLinSlider,
                valueRange = 0.1f..3.0f,
                onValueChange = { maxLinSlider = it },
                onValueChangeFinished = {
                    actions.updateSafetyLimits(
                        maxLinearMps = maxLinSlider.toDouble(),
                        maxAngularRadPs = maxAngSlider.toDouble(),
                        watchdogTimeoutMs = watchdogSlider.toLong(),
                    )
                },
            )
            SafetySliderRow(
                label = "最大角速度 (Max Angular)",
                valueText = String.format(Locale.US, "%.2f rad/s", maxAngSlider),
                value = maxAngSlider,
                valueRange = 0.2f..5.0f,
                onValueChange = { maxAngSlider = it },
                onValueChangeFinished = {
                    actions.updateSafetyLimits(
                        maxLinearMps = maxLinSlider.toDouble(),
                        maxAngularRadPs = maxAngSlider.toDouble(),
                        watchdogTimeoutMs = watchdogSlider.toLong(),
                    )
                },
            )
            SafetySliderRow(
                label = "通信看门狗超时 (Watchdog)",
                valueText = "${(watchdogSlider / 50f).roundToInt() * 50} ms",
                value = watchdogSlider,
                valueRange = 100f..2000f,
                onValueChange = { watchdogSlider = it },
                onValueChangeFinished = {
                    val snappedMs = ((watchdogSlider / 50f).roundToInt() * 50).toLong()
                    watchdogSlider = snappedMs.toFloat()
                    actions.updateSafetyLimits(
                        maxLinearMps = maxLinSlider.toDouble(),
                        maxAngularRadPs = maxAngSlider.toDouble(),
                        watchdogTimeoutMs = snappedMs,
                    )
                },
            )
        }

        // 4. Collapsible Live Serial TX/RX Monitor
        GeekCard(
            title = "串口 / 链路实时报文 (Serial TX/RX)",
            trailing = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.clickable { serialMonitorExpanded = !serialMonitorExpanded },
                ) {
                    Text(
                        text = "${state.serialLogs.size} 条",
                        style = NodeDeckMono.Small,
                        color = NodeDeckColors.CyberTeal,
                    )
                    Icon(
                        imageVector = if (serialMonitorExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                        tint = NodeDeckColors.TextSecondary,
                    )
                }
            },
        ) {
            if (!serialMonitorExpanded) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { serialMonitorExpanded = true }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Terminal,
                        contentDescription = null,
                        tint = NodeDeckColors.TextDim,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = state.serialLogs.lastOrNull() ?: "点击展开查看实时 TX/RX 原始帧...",
                        style = NodeDeckMono.Small,
                        color = NodeDeckColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            AnimatedVisibility(visible = serialMonitorExpanded) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 240.dp)
                        .background(NodeDeckColors.PureBlack, RoundedCornerShape(8.dp))
                        .border(1.dp, NodeDeckColors.CardBorder, RoundedCornerShape(8.dp))
                        .padding(8.dp),
                ) {
                    if (state.serialLogs.isEmpty()) {
                        Text(
                            text = "暂无串口收发记录",
                            style = NodeDeckMono.Small,
                            color = NodeDeckColors.TextDim,
                        )
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                            reverseLayout = true,
                        ) {
                            items(state.serialLogs.asReversed()) { line ->
                                val lineColor = when {
                                    line.contains("TX", ignoreCase = true) -> NodeDeckColors.CyberTeal
                                    line.contains("RX", ignoreCase = true) -> NodeDeckColors.RoboticsEmerald
                                    line.contains("ERR", ignoreCase = true) -> NodeDeckColors.EstopCrimson
                                    else -> NodeDeckColors.TextSecondary
                                }
                                Text(
                                    text = line,
                                    style = NodeDeckMono.Small,
                                    color = lineColor,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bus Servo Direct Control (Feetech STS3215 / Dynamixel P2)
        BusServoCard(state = state, actions = actions)
    }
}

@Composable
private fun SafetySliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = label, fontSize = 12.sp, color = NodeDeckColors.TextSecondary)
            Text(text = valueText, style = NodeDeckMono.Medium, color = NodeDeckColors.CyberTeal)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = NodeDeckColors.CyberTeal,
                activeTrackColor = NodeDeckColors.CyberTeal,
                inactiveTrackColor = NodeDeckColors.CardBorder,
            ),
        )
    }
}

// =============================================================================
// Tab 4: 设置 (Settings)
// =============================================================================

@Composable
private fun SettingsTab(
    state: NodeUiState,
    actions: NodeUiActions,
    onRequestLocationPermission: () -> Unit,
    onBuyMonthly: () -> Unit = {},
    onBuyLifetime: () -> Unit = {},
) {
    val s = LocalStrings.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 0. Language Selector (Registry-driven i18n)
        LanguageSelectorCard(state = state, actions = actions)

        // 1. Mount Orientation Picker + REP-103 Legend
        GeekCard(title = s.mountCardTitle) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(NodeDeckColors.PureBlack, RoundedCornerShape(8.dp))
                    .border(1.dp, NodeDeckColors.CardBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("+X 前 Forward", style = NodeDeckMono.Small, color = NodeDeckColors.EstopCrimson)
                Text("+Y 左 Left", style = NodeDeckMono.Small, color = NodeDeckColors.RoboticsEmerald)
                Text("+Z 上 Up", style = NodeDeckMono.Small, color = NodeDeckColors.CyberTeal)
            }
            Spacer(modifier = Modifier.height(8.dp))

            val mountDescriptions = mapOf(
                MountOrientation.PORTRAIT_UPRIGHT to ("竖屏直立 (PORTRAIT_UPRIGHT)" to "后摄朝机器人前方 +X，屏幕朝后"),
                MountOrientation.LANDSCAPE_LEFT to ("横屏左转 (LANDSCAPE_LEFT)" to "后摄朝前方 +X，USB 接口在右侧"),
                MountOrientation.LANDSCAPE_RIGHT to ("横屏右转 (LANDSCAPE_RIGHT)" to "后摄朝前方 +X，USB 接口在左侧"),
                MountOrientation.FLAT_SCREEN_UP to ("平放屏幕朝上 (FLAT_SCREEN_UP)" to "手机顶部朝前方 +X，屏幕朝上 +Z"),
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MountOrientation.entries.forEach { mount ->
                    val (title, subtitle) = mountDescriptions[mount] ?: (mount.name to mount.label)
                    SelectableOptionRow(
                        title = title,
                        subtitle = subtitle,
                        selected = state.mountOrientation == mount,
                        onClick = { actions.setMountOrientation(mount) },
                    )
                }
            }
        }

        // 2. Vision Backend Picker
        GeekCard(
            title = "视觉里程计与相机后端 (Vision Backend)",
            trailing = {
                StatusPill(
                    text = state.activeVisionBackend,
                    color = NodeDeckColors.CyberTeal,
                    bgColor = NodeDeckColors.CyberTealDim,
                )
            },
        ) {
            val visionOptions = listOf(
                VisionBackendMode.AUTO_ARCORE_FALLBACK to ("自动 ARCore VIO -> CameraX 降级" to "优先 6-DoF ARCore 视觉里程计，不支持机型自动切换 CameraX"),
                VisionBackendMode.CAMERAX_ONLY to ("仅 CameraX 低功耗相机" to "跳过 ARCore VIO，仅采集压缩 RGB 图像以大幅降低发热与功耗"),
                VisionBackendMode.DISABLED to ("关闭视觉采集 (Vision Off)" to "仅运行 IMU/协议/控车，适合纯导航或超长续航场景"),
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                visionOptions.forEach { (mode, desc) ->
                    SelectableOptionRow(
                        title = desc.first,
                        subtitle = desc.second,
                        selected = state.visionMode == mode,
                        onClick = { actions.setVisionMode(mode) },
                    )
                }
            }
        }

        // 3. Sensor & Power Toggles
        GeekCard(title = s.sensorTogglesTitle) {
            SettingToggleRow(
                title = s.imuToggleTitle,
                subtitle = s.imuToggleSub,
                checked = state.imuEnabled,
                onCheckedChange = { actions.setImuEnabled(it) },
            )
            HorizontalDivider(color = NodeDeckColors.CardBorder, modifier = Modifier.padding(vertical = 8.dp))
            SettingToggleRow(
                title = s.gnssToggleTitle,
                subtitle = s.gnssToggleSub,
                checked = state.gnssEnabled,
                onCheckedChange = { enabled ->
                    if (enabled) {
                        onRequestLocationPermission()
                    }
                    actions.setGnssEnabled(enabled)
                },
            )
            HorizontalDivider(color = NodeDeckColors.CardBorder, modifier = Modifier.padding(vertical = 8.dp))
            SettingToggleRow(
                title = s.oledToggleTitle,
                subtitle = s.oledToggleSub,
                checked = state.oledLowPowerMode,
                onCheckedChange = { actions.toggleOledLowPower(it) },
            )
        }

        // 4. Google Play Billing Pro Paywall
        ProBillingCard(
            state = state,
            actions = actions,
            onBuyMonthly = onBuyMonthly,
            onBuyLifetime = onBuyLifetime,
        )

        // 5. Privacy & Compliance Note
        GeekCard(
            title = s.privacyCardTitle,
            trailing = {
                Icon(
                    imageVector = Icons.Filled.Security,
                    contentDescription = null,
                    tint = NodeDeckColors.RoboticsEmerald,
                    modifier = Modifier.size(18.dp),
                )
            },
        ) {
            Text(
                text = s.privacyBody,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = NodeDeckColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun SelectableOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val borderColor = if (selected) NodeDeckColors.CyberTeal else NodeDeckColors.CardBorder
    val bgColor = if (selected) NodeDeckColors.CyberTealDim.copy(alpha = 0.35f) else NodeDeckColors.PureBlack

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(14.dp)
                .clip(CircleShape)
                .border(2.dp, if (selected) NodeDeckColors.CyberTeal else NodeDeckColors.TextDim, CircleShape)
                .padding(3.dp),
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(NodeDeckColors.CyberTeal),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) NodeDeckColors.CyberTeal else NodeDeckColors.TextPrimary,
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = NodeDeckColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun SettingToggleRow(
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
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = NodeDeckColors.TextPrimary)
            Text(text = subtitle, fontSize = 11.sp, color = NodeDeckColors.TextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = geekSwitchColors(),
        )
    }
}

// =============================================================================
// Shared Geek Dashboard Building Blocks
// =============================================================================

@Composable
private fun GeekCard(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = NodeDeckColors.CardSurface,
        border = BorderStroke(1.dp, NodeDeckColors.CardBorder),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = NodeDeckColors.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (trailing != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    trailing()
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun StatusPill(
    text: String,
    color: Color,
    bgColor: Color,
) {
    Row(
        modifier = Modifier
            .background(bgColor, RoundedCornerShape(999.dp))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = text,
            style = NodeDeckMono.Label,
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
private fun GeekFilterChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = NodeDeckColors.PureBlack,
            labelColor = NodeDeckColors.TextSecondary,
            selectedContainerColor = NodeDeckColors.CyberTealDim,
            selectedLabelColor = NodeDeckColors.CyberTeal,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = NodeDeckColors.CardBorder,
            selectedBorderColor = NodeDeckColors.CyberTeal,
        ),
    )
}

@Composable
private fun geekSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = NodeDeckColors.PureBlack,
    checkedTrackColor = NodeDeckColors.CyberTeal,
    uncheckedThumbColor = NodeDeckColors.TextSecondary,
    uncheckedTrackColor = NodeDeckColors.PureBlack,
    uncheckedBorderColor = NodeDeckColors.CardBorder,
)

@Composable
private fun geekTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = NodeDeckColors.CyberTeal,
    unfocusedBorderColor = NodeDeckColors.CardBorder,
    focusedContainerColor = NodeDeckColors.PureBlack,
    unfocusedContainerColor = NodeDeckColors.PureBlack,
    focusedLabelColor = NodeDeckColors.CyberTeal,
    unfocusedLabelColor = NodeDeckColors.TextSecondary,
    cursorColor = NodeDeckColors.CyberTeal,
)

private fun formatDurationMs(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", min, sec)
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
