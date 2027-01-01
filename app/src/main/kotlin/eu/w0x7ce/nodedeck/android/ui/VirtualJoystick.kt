package eu.w0x7ce.nodedeck.android.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import eu.w0x7ce.nodedeck.android.theme.NodeDeckColors
import eu.w0x7ce.nodedeck.android.theme.NodeDeckMono
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.hypot

/**
 * Multi-touch friendly virtual joystick for robot teleoperation.
 *
 * Emits normalized `(x, y)` in `[-1f, 1f]` mapped to ROS REP-103 velocities:
 * - Up (`+y`) -> `+linearX` (forward, m/s)
 * - Left (`-x`) -> `+angularZ` (CCW yaw rate, rad/s)
 *
 * While held, streams velocity commands at ~20 Hz to satisfy hardware safety watchdogs.
 * On release, cancel, E-STOP activation, or disposal, immediately emits zero velocity `(0.0, 0.0)`.
 */
@Composable
fun VirtualJoystick(
    maxLinearMps: Double,
    maxAngularRadPs: Double,
    enabled: Boolean,
    estopActive: Boolean,
    onVelocityCommand: (linearX: Double, angularZ: Double) -> Unit,
    modifier: Modifier = Modifier,
    deadzone: Float = 0.08f,
    joystickSize: Dp = 216.dp,
    publishIntervalMs: Long = 50L,
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var isPressed by remember { mutableStateOf(false) }
    // Normalized stick vector: x in [-1, 1] (right positive), y in [-1, 1] (up positive).
    var normalizedVec by remember { mutableStateOf(Offset.Zero) }

    val latestOnVelocity by rememberUpdatedState(onVelocityCommand)
    val latestMaxLin by rememberUpdatedState(maxLinearMps)
    val latestMaxAng by rememberUpdatedState(maxAngularRadPs)
    val interactive = enabled && !estopActive

    fun mapToVelocity(vec: Offset): Pair<Double, Double> {
        val mag = hypot(vec.x.toDouble(), vec.y.toDouble()).toFloat()
        if (mag <= deadzone || !interactive) {
            return 0.0 to 0.0
        }
        val rescaled = ((mag - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
        val nx = (vec.x / mag) * rescaled
        val ny = (vec.y / mag) * rescaled
        val vx = ny.toDouble() * latestMaxLin
        val wz = -nx.toDouble() * latestMaxAng
        return vx to wz
    }

    val (currentVx, currentWz) = mapToVelocity(normalizedVec)

    // Spring back visually on release; follow finger instantaneously while pressed.
    val animatedVec by animateOffsetAsState(
        targetValue = normalizedVec,
        animationSpec = if (isPressed) {
            spring(stiffness = Spring.StiffnessHigh)
        } else {
            spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            )
        },
        label = "joystickSpring",
    )
    val displayVec = if (isPressed) normalizedVec else animatedVec

    // Reset immediately if E-STOP engages or joystick becomes disabled.
    LaunchedEffect(interactive) {
        if (!interactive) {
            isPressed = false
            normalizedVec = Offset.Zero
            latestOnVelocity(0.0, 0.0)
        }
    }

    // Stream ~20Hz commands while held so MCU watchdogs remain satisfied.
    LaunchedEffect(isPressed, interactive) {
        if (isPressed && interactive) {
            while (isPressed && interactive) {
                val (vx, wz) = mapToVelocity(normalizedVec)
                latestOnVelocity(vx, wz)
                delay(publishIntervalMs)
            }
        }
    }

    // Safety guarantee: send zero velocity if the composable leaves the composition while held.
    DisposableEffect(Unit) {
        onDispose {
            latestOnVelocity(0.0, 0.0)
        }
    }

    val accentColor = when {
        estopActive -> NodeDeckColors.EstopCrimson
        !enabled -> NodeDeckColors.TextDim
        isPressed -> NodeDeckColors.CyberTeal
        else -> NodeDeckColors.CyberTealMuted
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Live vx / wz numeric readout bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(NodeDeckColors.PureBlack, RoundedCornerShape(10.dp))
                .border(1.dp, NodeDeckColors.CardBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "线速度 vx",
                    style = NodeDeckMono.Label,
                    color = NodeDeckColors.TextSecondary,
                )
                Text(
                    text = String.format(Locale.US, "%+.2f m/s", currentVx),
                    style = NodeDeckMono.Large,
                    color = if (currentVx != 0.0) NodeDeckColors.CyberTeal else NodeDeckColors.TextPrimary,
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "归一化 (X, Y)",
                    style = NodeDeckMono.Label,
                    color = NodeDeckColors.TextSecondary,
                )
                Text(
                    text = String.format(Locale.US, "(%+.2f, %+.2f)", normalizedVec.x, normalizedVec.y),
                    style = NodeDeckMono.Small,
                    color = NodeDeckColors.TextSecondary,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "角速度 wz",
                    style = NodeDeckMono.Label,
                    color = NodeDeckColors.TextSecondary,
                )
                Text(
                    text = String.format(Locale.US, "%+.2f rad/s", currentWz),
                    style = NodeDeckMono.Large,
                    color = if (currentWz != 0.0) NodeDeckColors.RoboticsEmerald else NodeDeckColors.TextPrimary,
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Box(
            modifier = Modifier.size(joystickSize),
            contentAlignment = Alignment.Center,
        ) {
            // Directional axis labels around the perimeter
            Text(
                text = "+X 前",
                style = NodeDeckMono.Label,
                color = NodeDeckColors.TextDim,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 4.dp),
            )
            Text(
                text = "-X 后",
                style = NodeDeckMono.Label,
                color = NodeDeckColors.TextDim,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 4.dp),
            )
            Text(
                text = "+Z 左",
                style = NodeDeckMono.Label,
                color = NodeDeckColors.TextDim,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 4.dp),
            )
            Text(
                text = "-Z 右",
                style = NodeDeckMono.Label,
                color = NodeDeckColors.TextDim,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 4.dp),
            )

            Canvas(
                modifier = Modifier
                    .size(joystickSize)
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(interactive, deadzone) {
                        if (!interactive) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val trackedPointerId = down.id

                            fun updateFromPosition(pos: Offset) {
                                val w = canvasSize.width.toFloat()
                                val h = canvasSize.height.toFloat()
                                if (w <= 0f || h <= 0f) return
                                val center = Offset(w / 2f, h / 2f)
                                val maxRadius = (minOf(w, h) / 2f) * 0.76f
                                if (maxRadius <= 0f) return
                                val dx = pos.x - center.x
                                val dy = -(pos.y - center.y) // Screen Y down -> joystick Y up
                                val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                                val clampedScale = if (dist > maxRadius && dist > 0f) maxRadius / dist else 1f
                                val nx = ((dx * clampedScale) / maxRadius).coerceIn(-1f, 1f)
                                val ny = ((dy * clampedScale) / maxRadius).coerceIn(-1f, 1f)
                                normalizedVec = Offset(nx, ny)
                            }

                            isPressed = true
                            updateFromPosition(down.position)
                            val (initVx, initWz) = mapToVelocity(normalizedVec)
                            latestOnVelocity(initVx, initWz)

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == trackedPointerId }
                                        ?: break
                                    if (!change.pressed) {
                                        change.consume()
                                        break
                                    }
                                    change.consume()
                                    updateFromPosition(change.position)
                                }
                            } finally {
                                isPressed = false
                                normalizedVec = Offset.Zero
                                // Immediate zero velocity on pointer release / cancel
                                latestOnVelocity(0.0, 0.0)
                            }
                        }
                    },
            ) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val outerRadius = (minOf(size.width, size.height) / 2f) * 0.86f
                val travelRadius = (minOf(size.width, size.height) / 2f) * 0.76f
                val deadzoneRadius = travelRadius * deadzone.coerceIn(0.02f, 0.4f)
                val knobRadius = (minOf(size.width, size.height) / 2f) * 0.21f

                // Pure-black radial base for OLED power efficiency
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFF0A0E14), NodeDeckColors.PureBlack),
                        center = center,
                        radius = outerRadius,
                    ),
                    radius = outerRadius,
                    center = center,
                )

                // Outer boundary ring
                drawCircle(
                    color = if (estopActive) {
                        NodeDeckColors.EstopCrimson.copy(alpha = 0.6f)
                    } else {
                        NodeDeckColors.CardBorder
                    },
                    radius = outerRadius,
                    center = center,
                    style = Stroke(width = 2.dp.toPx()),
                )

                // 50% speed reference ring
                drawCircle(
                    color = NodeDeckColors.CardBorder.copy(alpha = 0.6f),
                    radius = travelRadius * 0.5f,
                    center = center,
                    style = Stroke(
                        width = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f),
                    ),
                )

                // Deadzone ring
                drawCircle(
                    color = accentColor.copy(alpha = 0.45f),
                    radius = deadzoneRadius,
                    center = center,
                    style = Stroke(width = 1.5.dp.toPx()),
                )

                // Precision crosshair
                val crossColor = NodeDeckColors.CardBorder.copy(alpha = 0.85f)
                drawLine(
                    color = crossColor,
                    start = Offset(center.x - outerRadius * 0.85f, center.y),
                    end = Offset(center.x + outerRadius * 0.85f, center.y),
                    strokeWidth = 1.dp.toPx(),
                )
                drawLine(
                    color = crossColor,
                    start = Offset(center.x, center.y - outerRadius * 0.85f),
                    end = Offset(center.x, center.y + outerRadius * 0.85f),
                    strokeWidth = 1.dp.toPx(),
                )

                // Current thumb knob screen center
                val knobCenter = Offset(
                    x = center.x + displayVec.x * travelRadius,
                    y = center.y - displayVec.y * travelRadius,
                )

                // Vector line from center to thumb knob
                val vecMag = hypot(displayVec.x.toDouble(), displayVec.y.toDouble()).toFloat()
                if (vecMag > 0.01f) {
                    drawLine(
                        color = accentColor,
                        start = center,
                        end = knobCenter,
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }

                // Glow halo around knob when active
                if (isPressed && interactive) {
                    drawCircle(
                        color = accentColor.copy(alpha = 0.22f),
                        radius = knobRadius * 1.45f,
                        center = knobCenter,
                    )
                }

                // Thumb knob body
                drawCircle(
                    color = NodeDeckColors.CardSurfaceElevated,
                    radius = knobRadius,
                    center = knobCenter,
                )
                drawCircle(
                    color = accentColor,
                    radius = knobRadius,
                    center = knobCenter,
                    style = Stroke(width = if (isPressed) 3.dp.toPx() else 2.dp.toPx()),
                )
                drawCircle(
                    color = accentColor,
                    radius = 4.dp.toPx(),
                    center = knobCenter,
                )
            }
        }
    }
}
