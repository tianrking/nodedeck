package eu.w0x7ce.nodedeck.android

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import eu.w0x7ce.nodedeck.android.i18n.LocalStrings
import eu.w0x7ce.nodedeck.android.i18n.NodeDeckLocaleRegistry
import eu.w0x7ce.nodedeck.android.service.NodeRuntimeController
import eu.w0x7ce.nodedeck.android.theme.NodeDeckTheme
import eu.w0x7ce.nodedeck.android.ui.NodeDeckDashboard
import kotlin.math.abs

class MainActivity : ComponentActivity() {

    private lateinit var controller: NodeRuntimeController

    // Gamepad state buffers: [LX, LY, RX, RY, L2, R2, HAT_X, HAT_Y] and [A, B, X, Y, L1, R1, SELECT, START]
    private val gamepadAxes = FloatArray(8)
    private val gamepadButtons = IntArray(8)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { /* Permissions are checked dynamically by sensor & transport subsystems. */ }

    private val onnxPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let { controller.importOnnxModel(it.toString()) } }

    private val posePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let { controller.importMediaPipePoseModel(it.toString()) } }

    private val handPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let { controller.importMediaPipeHandModel(it.toString()) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Pure-black OLED system bars
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.BLACK
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.BLACK
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        controller = NodeRuntimeController.getInstance(applicationContext)
        requestMinimalRuntimePermissions()

        setContent {
            val uiState by controller.uiState.collectAsState()

            // Keep screen awake while node service is active, and dim hardware backlight in OLED low-power mode.
            LaunchedEffect(uiState.serviceRunning, uiState.oledLowPowerMode) {
                if (uiState.serviceRunning) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }

                val attrs = window.attributes
                val targetBrightness = if (uiState.oledLowPowerMode) {
                    // Keep OLED pixels mostly #000000 OFF for power savings, while keeping text clearly legible
                    0.18f
                } else {
                    WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
                if (attrs.screenBrightness != targetBrightness) {
                    attrs.screenBrightness = targetBrightness
                    window.attributes = attrs
                }
            }

            val activePack = remember(uiState.selectedLanguageTag) {
                NodeDeckLocaleRegistry.resolve(uiState.selectedLanguageTag)
            }
            CompositionLocalProvider(LocalStrings provides activePack.strings) {
                NodeDeckTheme {
                    NodeDeckDashboard(
                        state = uiState,
                        actions = controller,
                        onRequestLocationPermission = { requestOptionalLocationPermission() },
                        onPickOnnxModel = { onnxPicker.launch(arrayOf("*/*")) },
                        onPickPoseModel = { posePicker.launch(arrayOf("*/*")) },
                        onPickHandModel = { handPicker.launch(arrayOf("*/*")) },
                        onBuyMonthly = { controller.launchMonthlyPurchase(this@MainActivity) },
                        onBuyLifetime = { controller.launchLifetimePurchase(this@MainActivity) },
                    )
                }
            }
        }
    }

    private fun requestMinimalRuntimePermissions() {
        val needed = buildList {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }.filter { perm ->
            ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED
        }

        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun requestOptionalLocationPermission() {
        val needed = listOf(Manifest.permission.ACCESS_FINE_LOCATION).filter { perm ->
            ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    // =========================================================================
    // Bluetooth / USB Gamepad Teleop & Instant Hardware E-STOP
    // =========================================================================

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val isJoystick = (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        if (isJoystick && event.action == MotionEvent.ACTION_MOVE) {
            val device = event.device
            val lx = getCenteredAxis(event, device, MotionEvent.AXIS_X)
            val ly = getCenteredAxis(event, device, MotionEvent.AXIS_Y)
            val rx = getCenteredAxis(event, device, MotionEvent.AXIS_Z)
            val ry = getCenteredAxis(event, device, MotionEvent.AXIS_RZ)
            val l2 = event.getAxisValue(MotionEvent.AXIS_LTRIGGER)
                .coerceAtLeast(event.getAxisValue(MotionEvent.AXIS_BRAKE))
            val r2 = event.getAxisValue(MotionEvent.AXIS_RTRIGGER)
                .coerceAtLeast(event.getAxisValue(MotionEvent.AXIS_GAS))
            val hatX = getCenteredAxis(event, device, MotionEvent.AXIS_HAT_X)
            val hatY = getCenteredAxis(event, device, MotionEvent.AXIS_HAT_Y)

            gamepadAxes[0] = lx
            gamepadAxes[1] = ly
            gamepadAxes[2] = rx
            gamepadAxes[3] = ry
            gamepadAxes[4] = l2
            gamepadAxes[5] = r2
            gamepadAxes[6] = hatX
            gamepadAxes[7] = hatY

            controller.sendGamepadJoy(
                axes = gamepadAxes.toList(),
                buttons = gamepadButtons.toList(),
            )

            // Map left stick Y -> linearX (forward +X), right stick X (or left stick X fallback) -> angularZ (CCW +Z)
            val state = controller.uiState.value
            val forward = -ly.toDouble()
            val turnInput = if (abs(rx) > 0.05f) rx else lx
            val angular = -turnInput.toDouble()

            controller.sendTeleopCmdVel(
                linearX = forward * state.maxLinearMps,
                linearY = 0.0,
                angularZ = angular * state.maxAngularRadPs,
                source = "gamepad",
            )
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Hardware escape hatch: volume keys immediately exit OLED low-power mode
        if (controller.uiState.value.oledLowPowerMode &&
            (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            controller.toggleOledLowPower(false)
            return true
        }
        if (isGamepadEvent(event)) {
            val buttonIdx = mapGamepadButtonIndex(keyCode)
            if (buttonIdx >= 0) {
                gamepadButtons[buttonIdx] = 1
                if (event.repeatCount == 0) {
                    // B / Circle button triggers instant safety E-STOP!
                    if (keyCode == KeyEvent.KEYCODE_BUTTON_B) {
                        controller.triggerEstop()
                    }
                    controller.sendGamepadJoy(
                        axes = gamepadAxes.toList(),
                        buttons = gamepadButtons.toList(),
                    )
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isGamepadEvent(event)) {
            val buttonIdx = mapGamepadButtonIndex(keyCode)
            if (buttonIdx >= 0) {
                gamepadButtons[buttonIdx] = 0
                controller.sendGamepadJoy(
                    axes = gamepadAxes.toList(),
                    buttons = gamepadButtons.toList(),
                )
                return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun isGamepadEvent(event: KeyEvent): Boolean {
        val src = event.source
        return (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }

    private fun mapGamepadButtonIndex(keyCode: Int): Int = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> 0
        KeyEvent.KEYCODE_BUTTON_B -> 1
        KeyEvent.KEYCODE_BUTTON_X -> 2
        KeyEvent.KEYCODE_BUTTON_Y -> 3
        KeyEvent.KEYCODE_BUTTON_L1 -> 4
        KeyEvent.KEYCODE_BUTTON_R1 -> 5
        KeyEvent.KEYCODE_BUTTON_SELECT -> 6
        KeyEvent.KEYCODE_BUTTON_START -> 7
        else -> -1
    }

    private fun getCenteredAxis(
        event: MotionEvent,
        device: InputDevice?,
        axis: Int,
    ): Float {
        val value = event.getAxisValue(axis)
        val range = device?.getMotionRange(axis, event.source)
        val flat = maxOf(range?.flat ?: 0f, 0.08f)
        return if (abs(value) > flat) value else 0f
    }
}
