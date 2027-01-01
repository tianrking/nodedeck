package eu.w0x7ce.nodedeck.android.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import eu.w0x7ce.nodedeck.android.ui.NodeUiState
import eu.w0x7ce.nodedeck.android.ui.VisionBackendMode
import eu.w0x7ce.nodedeck.hardware.TransportType
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground [LifecycleService] hosting NodeDeck's live sensor, vision (CameraX/ARCore),
 * protocol bridges, MCAP recording, and MCU hardware links.
 *
 * Dynamically computes the Android 14/15 `foregroundServiceType` mask strictly from granted
 * runtime permissions and enabled features, and exposes persistent E-STOP and Stop Node actions.
 */
class NodeForegroundService : LifecycleService() {

    private lateinit var controller: NodeRuntimeController
    private var attachedToController = false

    override fun onCreate() {
        super.onCreate()
        controller = NodeRuntimeController.getInstance(applicationContext)
        ensureNotificationChannel()

        // Keep persistent notification synchronized with key runtime states
        lifecycleScope.launch {
            controller.uiState
                .map { state ->
                    NotificationSnapshot(
                        estop = state.estopActive,
                        ip = state.localIp,
                        foxglovePort = state.foxglovePort,
                        visionBackend = state.activeVisionBackend,
                        isRecording = state.recordingStatus.isRecording,
                    )
                }
                .distinctUntilChanged()
                .collect {
                    if (attachedToController) {
                        updateNotificationOnly(controller.uiState.value)
                    }
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        when (intent?.action) {
            ACTION_STOP -> {
                attachedToController = false
                controller.onServiceDetached()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_ESTOP -> {
                controller.triggerEstop()
                promoteToForeground(controller.uiState.value)
                return START_STICKY
            }

            ACTION_REFRESH -> {
                promoteToForeground(controller.uiState.value)
                return START_STICKY
            }

            ACTION_START, null -> {
                promoteToForeground(controller.uiState.value)
                if (!attachedToController) {
                    attachedToController = true
                    controller.onServiceAttached(this)
                    // Re-sync foreground type/notification after controller initializes backends
                    promoteToForeground(controller.uiState.value)
                }
                return START_STICKY
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        if (attachedToController) {
            attachedToController = false
            controller.onServiceDetached()
        }
        super.onDestroy()
    }

    private fun promoteToForeground(state: NodeUiState) {
        val notification = buildNotification(state)
        val fgsType = computeForegroundServiceType(state)
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } catch (_: SecurityException) {
            // Defensive fallback to DATA_SYNC if vendor ROM rejects an auxiliary FGS type
            val fallbackType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fallbackType)
        }
    }

    private fun updateNotificationOnly(state: NodeUiState) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            nm.notify(NOTIFICATION_ID, buildNotification(state))
        }
    }

    private fun computeForegroundServiceType(state: NodeUiState): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return 0
        }

        var mask = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            state.visionMode != VisionBackendMode.DISABLED &&
            hasPermission(Manifest.permission.CAMERA)
        ) {
            mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }

        if (state.gnssEnabled &&
            (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
                hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION))
        ) {
            mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }

        val bleActiveAndPermitted = state.hardwareTransportType == TransportType.BLE_NUS &&
            controller.hardwareLinkManager.activeTransport.value?.type == TransportType.BLE_NUS &&
            hasBluetoothConnectPermission()

        val usbActiveAndPermitted = state.hardwareTransportType == TransportType.USB_SERIAL &&
            controller.hardwareLinkManager.activeTransport.value?.type == TransportType.USB_SERIAL &&
            hasPermittedUsbDevice()

        if (bleActiveAndPermitted || usbActiveAndPermitted) {
            mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }

        return mask
    }

    private fun buildNotification(state: NodeUiState): Notification {
        val title = if (state.estopActive) {
            "NodeDeck — E-STOP LATCHED"
        } else {
            "NodeDeck Node Active"
        }

        val recTag = if (state.recordingStatus.isRecording) " • REC" else ""
        val contentText = "ws://${state.localIp}:${state.foxglovePort} • ${state.activeVisionBackend}$recTag"

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                REQ_OPEN_APP,
                it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        val estopPendingIntent = PendingIntent.getService(
            this,
            REQ_ESTOP,
            estopIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val stopPendingIntent = PendingIntent.getService(
            this,
            REQ_STOP,
            stopIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                if (contentPendingIntent != null) {
                    setContentIntent(contentPendingIntent)
                }
            }
            .addAction(
                android.R.drawable.ic_delete,
                "E-STOP",
                estopPendingIntent,
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop Node",
                stopPendingIntent,
            )
            .build()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "NodeDeck Runtime",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Persistent status and E-STOP controls for the NodeDeck robotics node."
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun hasBluetoothConnectPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            true
        }

    private fun hasPermittedUsbDevice(): Boolean = runCatching {
        val usbManager = getSystemService(Context.USB_SERVICE) as? UsbManager ?: return@runCatching false
        usbManager.deviceList.values.any { device -> usbManager.hasPermission(device) }
    }.getOrDefault(false)

    private data class NotificationSnapshot(
        val estop: Boolean,
        val ip: String,
        val foxglovePort: Int,
        val visionBackend: String,
        val isRecording: Boolean,
    )

    companion object {
        const val CHANNEL_ID = "nodedeck_runtime"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "eu.w0x7ce.nodedeck.action.START_NODE"
        const val ACTION_STOP = "eu.w0x7ce.nodedeck.action.STOP_NODE"
        const val ACTION_ESTOP = "eu.w0x7ce.nodedeck.action.ESTOP"
        const val ACTION_REFRESH = "eu.w0x7ce.nodedeck.action.REFRESH"

        private const val REQ_OPEN_APP = 100
        private const val REQ_ESTOP = 101
        private const val REQ_STOP = 102

        fun startIntent(context: Context): Intent =
            Intent(context, NodeForegroundService::class.java).setAction(ACTION_START)

        fun stopIntent(context: Context): Intent =
            Intent(context, NodeForegroundService::class.java).setAction(ACTION_STOP)

        fun estopIntent(context: Context): Intent =
            Intent(context, NodeForegroundService::class.java).setAction(ACTION_ESTOP)

        fun refreshIntent(context: Context): Intent =
            Intent(context, NodeForegroundService::class.java).setAction(ACTION_REFRESH)
    }
}
