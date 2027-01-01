package eu.w0x7ce.nodedeck.android.sensor

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.StatFs
import androidx.core.content.ContextCompat
import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.math.MountOrientation
import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Rep103Transform
import eu.w0x7ce.nodedeck.core.math.Vec3
import eu.w0x7ce.nodedeck.core.model.BarometerMsg
import eu.w0x7ce.nodedeck.core.model.DeviceStatusMsg
import eu.w0x7ce.nodedeck.core.model.FrameTransformsMsg
import eu.w0x7ce.nodedeck.core.model.GnssFixMsg
import eu.w0x7ce.nodedeck.core.model.ImuFusedMsg
import eu.w0x7ce.nodedeck.core.model.ImuRawMsg
import eu.w0x7ce.nodedeck.core.model.MagMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * High-rate Android sensor & telemetry hub publishing REP-103 aligned messages onto [NodeBus].
 *
 * Streams:
 * - `/imu/data_raw` (200-400 Hz uncalibrated accel + gyro, fallback to calibrated)
 * - `/imu/data` (fused rotation vector + linear acceleration + gravity)
 * - `/imu/mag` (magnetometer in uT)
 * - `/env/barometer` (pressure hPa + relative altitude)
 * - `/gnss/fix` (optional, permission-guarded LocationManager GPS fix)
 * - `/device/status` (1 Hz battery, thermal, Wi-Fi RSSI, free storage)
 * - `/tf_static` (published on start and whenever [MountOrientation] changes)
 */
class SensorHub(
    private val context: Context,
    private val nodeBus: NodeBus,
    private val storageDir: File = context.getExternalFilesDir("recordings") ?: context.filesDir,
) {
    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val batteryManager = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateLock = Any()
    private val running = AtomicBoolean(false)

    @Volatile
    private var mountOrientation: MountOrientation = MountOrientation.PORTRAIT_UPRIGHT

    @Volatile
    private var imuEnabled: Boolean = true

    @Volatile
    private var gnssEnabled: Boolean = false

    private var sensorThread: HandlerThread? = null
    private var sensorHandler: Handler? = null
    private var telemetryJob: Job? = null
    private var hasGyroSensor: Boolean = false
    @Volatile private var visibleSatellites: Int = 0
    @Volatile private var usedSatellites: Int = 0
    private var gnssStatusCallback: GnssStatus.Callback? = null

    // Latest sensor readings in REP-103 frame
    @Volatile private var latestAccel = Vec3()
    @Volatile private var latestAccelBias = Vec3()
    @Volatile private var latestGyro = Vec3()
    @Volatile private var latestGyroBias = Vec3()
    @Volatile private var latestLinearAccel = Vec3()
    @Volatile private var latestGravity = Vec3(0.0, 0.0, 9.80665)

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!running.get()) return
            val tsNs = if (event.timestamp > 0L) event.timestamp else nodeBus.clock.nowBoottimeNs()
            val foxTime = TimeSyncClock.toFoxgloveTime(tsNs)
            val mount = mountOrientation

            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER_UNCALIBRATED -> {
                    val values = event.values
                    if (values.size >= 3) {
                        val rawAccel = Vec3(values[0].toDouble(), values[1].toDouble(), values[2].toDouble())
                        val rawBias = if (values.size >= 6) {
                            Vec3(values[3].toDouble(), values[4].toDouble(), values[5].toDouble())
                        } else {
                            Vec3()
                        }
                        latestAccel = Rep103Transform.androidSensorToRep103(rawAccel, mount)
                        latestAccelBias = Rep103Transform.androidSensorToRep103(rawBias, mount)
                        if (!hasGyroSensor) {
                            publishImuRaw(tsNs, foxTime)
                        }
                    }
                }

                Sensor.TYPE_ACCELEROMETER -> {
                    val values = event.values
                    if (values.size >= 3) {
                        val rawAccel = Vec3(values[0].toDouble(), values[1].toDouble(), values[2].toDouble())
                        latestAccel = Rep103Transform.androidSensorToRep103(rawAccel, mount)
                        latestAccelBias = Vec3()
                        if (!hasGyroSensor) {
                            publishImuRaw(tsNs, foxTime)
                        }
                    }
                }

                Sensor.TYPE_GYROSCOPE_UNCALIBRATED -> {
                    val values = event.values
                    if (values.size >= 3) {
                        val rawGyro = Vec3(values[0].toDouble(), values[1].toDouble(), values[2].toDouble())
                        val rawBias = if (values.size >= 6) {
                            Vec3(values[3].toDouble(), values[4].toDouble(), values[5].toDouble())
                        } else {
                            Vec3()
                        }
                        latestGyro = Rep103Transform.androidSensorToRep103(rawGyro, mount)
                        latestGyroBias = Rep103Transform.androidSensorToRep103(rawBias, mount)
                        publishImuRaw(tsNs, foxTime)
                    }
                }

                Sensor.TYPE_GYROSCOPE -> {
                    val values = event.values
                    if (values.size >= 3) {
                        val rawGyro = Vec3(values[0].toDouble(), values[1].toDouble(), values[2].toDouble())
                        latestGyro = Rep103Transform.androidSensorToRep103(rawGyro, mount)
                        latestGyroBias = Vec3()
                        publishImuRaw(tsNs, foxTime)
                    }
                }

                Sensor.TYPE_LINEAR_ACCELERATION -> {
                    val values = event.values
                    if (values.size >= 3) {
                        val raw = Vec3(values[0].toDouble(), values[1].toDouble(), values[2].toDouble())
                        latestLinearAccel = Rep103Transform.androidSensorToRep103(raw, mount)
                    }
                }

                Sensor.TYPE_GRAVITY -> {
                    val values = event.values
                    if (values.size >= 3) {
                        val raw = Vec3(values[0].toDouble(), values[1].toDouble(), values[2].toDouble())
                        latestGravity = Rep103Transform.androidSensorToRep103(raw, mount)
                    }
                }

                Sensor.TYPE_ROTATION_VECTOR -> {
                    val values = event.values
                    if (values.size >= 3) {
                        val qArr = FloatArray(4)
                        SensorManager.getQuaternionFromVector(qArr, values)
                        // SensorManager.getQuaternionFromVector writes [w, x, y, z]
                        val androidQuat = Quaternion(
                            x = qArr[1].toDouble(),
                            y = qArr[2].toDouble(),
                            z = qArr[3].toDouble(),
                            w = qArr[0].toDouble(),
                        ).normalized()
                        val repQuat = Rep103Transform.androidQuatToRep103(androidQuat, mount)
                        val msg = ImuFusedMsg(
                            timestamp = foxTime,
                            frame_id = "base_link",
                            orientation = repQuat,
                            linear_accel = latestLinearAccel,
                            gravity = latestGravity,
                            angular_velocity = latestGyro,
                        )
                        nodeBus.publishJson(
                            topic = TopicCatalog.IMU_FUSED,
                            serializer = ImuFusedMsg.serializer(),
                            message = msg,
                            publishTimeNs = tsNs,
                        )
                    }
                }

                Sensor.TYPE_MAGNETIC_FIELD -> {
                    val values = event.values
                    if (values.size >= 3) {
                        val rawMag = Vec3(values[0].toDouble(), values[1].toDouble(), values[2].toDouble())
                        val repMag = Rep103Transform.androidSensorToRep103(rawMag, mount)
                        val msg = MagMsg(
                            timestamp = foxTime,
                            frame_id = "imu_link",
                            mag_ut = repMag,
                            accuracy = event.accuracy,
                        )
                        nodeBus.publishJson(
                            topic = TopicCatalog.IMU_MAG,
                            serializer = MagMsg.serializer(),
                            message = msg,
                            publishTimeNs = tsNs,
                        )
                    }
                }

                Sensor.TYPE_PRESSURE -> {
                    val values = event.values
                    if (values.isNotEmpty()) {
                        val pressureHpa = values[0]
                        val altM = SensorManager.getAltitude(
                            SensorManager.PRESSURE_STANDARD_ATMOSPHERE,
                            pressureHpa,
                        )
                        val msg = BarometerMsg(
                            timestamp = foxTime,
                            pressure_hpa = pressureHpa,
                            relative_altitude_m = altM,
                        )
                        nodeBus.publishJson(
                            topic = TopicCatalog.ENV_BAROMETER,
                            serializer = BarometerMsg.serializer(),
                            message = msg,
                            publishTimeNs = tsNs,
                        )
                    }
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (!running.get() || !gnssEnabled) return
            publishLocation(location)
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    private fun publishLocation(location: Location) {
        val tsNs = if (location.elapsedRealtimeNanos > 0L) {
            location.elapsedRealtimeNanos
        } else {
            nodeBus.clock.nowBoottimeNs()
        }
        val vertAcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasVerticalAccuracy()) {
            location.verticalAccuracyMeters
        } else {
            0f
        }
        val extraSats = location.extras?.getInt("satellites", 0) ?: 0
        val satCount = when {
            usedSatellites > 0 -> usedSatellites
            visibleSatellites > 0 -> visibleSatellites
            else -> extraSats
        }
        val msg = GnssFixMsg(
            timestamp = TimeSyncClock.toFoxgloveTime(tsNs),
            frame_id = "gnss_link",
            latitude = location.latitude,
            longitude = location.longitude,
            altitude = location.altitude,
            horizontal_accuracy_m = location.accuracy,
            vertical_accuracy_m = vertAcc,
            speed_mps = location.speed,
            bearing_deg = location.bearing,
            satellites = satCount,
        )
        nodeBus.publishJson(
            topic = TopicCatalog.GNSS_FIX,
            serializer = GnssFixMsg.serializer(),
            message = msg,
            publishTimeNs = tsNs,
        )
    }

    fun start(
        mount: MountOrientation = mountOrientation,
        enableImu: Boolean = imuEnabled,
        enableGnss: Boolean = gnssEnabled,
    ) {
        synchronized(stateLock) {
            mountOrientation = mount
            imuEnabled = enableImu
            gnssEnabled = enableGnss

            if (!running.compareAndSet(false, true)) {
                publishStaticTransforms()
                return
            }

            val thread = HandlerThread("nodedeck-sensor-hub").apply { start() }
            sensorThread = thread
            sensorHandler = Handler(thread.looper)

            if (imuEnabled) {
                registerImuSensorsLocked()
            }
            if (gnssEnabled) {
                registerGnssLocked()
            }

            publishStaticTransforms()
            startDeviceTelemetryLoopLocked()
        }
    }

    fun stop() {
        synchronized(stateLock) {
            if (!running.compareAndSet(true, false)) return

            telemetryJob?.cancel()
            telemetryJob = null

            unregisterImuSensorsLocked()
            unregisterGnssLocked()

            sensorHandler = null
            sensorThread?.quitSafely()
            sensorThread = null
        }
    }

    fun setMountOrientation(mount: MountOrientation) {
        mountOrientation = mount
        if (running.get()) {
            publishStaticTransforms()
        }
    }

    fun setImuEnabled(enabled: Boolean) {
        synchronized(stateLock) {
            if (imuEnabled == enabled) return
            imuEnabled = enabled
            if (!running.get()) return
            if (enabled) {
                registerImuSensorsLocked()
            } else {
                unregisterImuSensorsLocked()
            }
        }
    }

    fun setGnssEnabled(enabled: Boolean) {
        synchronized(stateLock) {
            if (gnssEnabled == enabled) return
            gnssEnabled = enabled
            if (!running.get()) return
            if (enabled) {
                registerGnssLocked()
            } else {
                unregisterGnssLocked()
            }
        }
    }

    fun publishStaticTransforms() {
        val nowNs = nodeBus.clock.nowBoottimeNs()
        val tfStatic = Rep103Transform.staticTransforms(mountOrientation, nowNs)
        nodeBus.publishJson(
            topic = TopicCatalog.TF_STATIC,
            serializer = FrameTransformsMsg.serializer(),
            message = tfStatic,
            publishTimeNs = nowNs,
        )
    }

    private fun publishImuRaw(tsNs: Long, foxTime: eu.w0x7ce.nodedeck.core.model.FoxgloveTime) {
        val msg = ImuRawMsg(
            timestamp = foxTime,
            frame_id = "imu_link",
            accel = latestAccel,
            gyro = latestGyro,
            accel_bias = latestAccelBias,
            gyro_bias = latestGyroBias,
        )
        nodeBus.publishJson(
            topic = TopicCatalog.IMU_RAW,
            serializer = ImuRawMsg.serializer(),
            message = msg,
            publishTimeNs = tsNs,
        )
    }

    private fun registerImuSensorsLocked() {
        val sm = sensorManager ?: return
        val handler = sensorHandler ?: return

        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER_UNCALIBRATED)
            ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE_UNCALIBRATED)
            ?: sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val rotVec = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val linAccel = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val gravity = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val mag = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        val pressure = sm.getDefaultSensor(Sensor.TYPE_PRESSURE)

        hasGyroSensor = gyro != null

        // High-rate inertial sensors at SENSOR_DELAY_FASTEST (200-400Hz where supported)
        listOfNotNull(accel, gyro, rotVec, linAccel, gravity).forEach { sensor ->
            runCatching {
                sm.registerListener(sensorListener, sensor, SensorManager.SENSOR_DELAY_FASTEST, handler)
            }
        }
        // Magnetometer & barometer at fastest or game rate
        listOfNotNull(mag, pressure).forEach { sensor ->
            runCatching {
                sm.registerListener(sensorListener, sensor, SensorManager.SENSOR_DELAY_GAME, handler)
            }
        }
    }

    private fun unregisterImuSensorsLocked() {
        runCatching {
            sensorManager?.unregisterListener(sensorListener)
        }
    }

    @SuppressLint("MissingPermission")
    private fun registerGnssLocked() {
        val lm = locationManager ?: return
        val handler = sensorHandler ?: return
        val looper = sensorThread?.looper ?: return
        val fineGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted && !coarseGranted) return

        // Register GnssStatus callback for real satellite count
        if (fineGranted && gnssStatusCallback == null) {
            val cb = object : GnssStatus.Callback() {
                override fun onSatelliteStatusChanged(status: GnssStatus) {
                    var used = 0
                    val count = status.satelliteCount
                    for (i in 0 until count) {
                        if (status.usedInFix(i)) used++
                    }
                    visibleSatellites = count
                    usedSatellites = used
                }
            }
            runCatching {
                lm.registerGnssStatusCallback(cb, handler)
                gnssStatusCallback = cb
            }
        }

        // Subscribe to ALL available providers (GPS + Network + Fused) so indoor & outdoor both emit fixes
        runCatching {
            val providers = lm.allProviders
            if (fineGranted && providers.contains(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, locationListener, looper)
            }
            if (providers.contains(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000L, 0f, locationListener, looper)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && providers.contains(LocationManager.FUSED_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER, 500L, 0f, locationListener, looper)
            }

            // Immediately emit freshest last-known fix so subscribers don't wait for cold start
            val lastBest = listOfNotNull(
                if (fineGranted) runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull() else null,
                runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching { lm.getLastKnownLocation(LocationManager.FUSED_PROVIDER) }.getOrNull() else null,
            ).maxByOrNull { it.time }
            if (lastBest != null) {
                publishLocation(lastBest)
            }
        }
    }

    private fun unregisterGnssLocked() {
        runCatching {
            locationManager?.removeUpdates(locationListener)
        }
        gnssStatusCallback?.let { cb ->
            runCatching { locationManager?.unregisterGnssStatusCallback(cb) }
        }
        gnssStatusCallback = null
    }

    fun readDeviceStatusSnapshot(): DeviceStatusMsg = collectDeviceStatus()

    private fun startDeviceTelemetryLoopLocked() {
        telemetryJob?.cancel()
        telemetryJob = scope.launch {
            while (isActive && running.get()) {
                val status = collectDeviceStatus()
                val nowNs = nodeBus.clock.nowBoottimeNs()
                nodeBus.publishJson(
                    topic = TopicCatalog.DEVICE_STATUS,
                    serializer = DeviceStatusMsg.serializer(),
                    message = status,
                    publishTimeNs = nowNs,
                )
                delay(1_000L)
            }
        }
    }

    private fun collectDeviceStatus(): DeviceStatusMsg {
        val nowNs = nodeBus.clock.nowBoottimeNs()

        val batteryIntent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        var batteryPct = runCatching {
            batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        }.getOrDefault(-1)

        if (batteryPct !in 0..100 && batteryIntent != null) {
            val level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level >= 0 && scale > 0) {
                batteryPct = (level * 100) / scale
            }
        }
        batteryPct = batteryPct.coerceIn(0, 100)

        val voltageMv = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val batteryTempC = tempTenths / 10f

        val currentRaw = runCatching {
            batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        }.getOrDefault(0)
        // Some Android OEMs report uA (thousands/millions), others report mA directly.
        val currentMa = when {
            currentRaw == Int.MIN_VALUE -> 0
            kotlin.math.abs(currentRaw) >= 10_000 -> currentRaw / 1000
            else -> currentRaw
        }

        val thermalStatus = readThermalStatus()
        val wifiRssiDbm = readWifiRssiDbm()
        val freeStorageMb = readFreeStorageMb()

        return DeviceStatusMsg(
            timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
            battery_pct = batteryPct,
            voltage_mv = voltageMv,
            current_ma = currentMa,
            battery_temp_c = batteryTempC,
            thermal_status = thermalStatus,
            wifi_rssi_dbm = wifiRssiDbm,
            free_storage_mb = freeStorageMb,
        )
    }

    private fun readThermalStatus(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "UNSUPPORTED"
        val status = runCatching { powerManager?.currentThermalStatus }.getOrNull() ?: return "UNKNOWN"
        return when (status) {
            PowerManager.THERMAL_STATUS_NONE -> "NONE"
            PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
            PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
            PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
            PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
            else -> "UNKNOWN"
        }
    }

    @Suppress("DEPRECATION")
    private fun readWifiRssiDbm(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fromCaps = runCatching {
                val activeNet = connectivityManager?.activeNetwork ?: return@runCatching null
                val caps = connectivityManager.getNetworkCapabilities(activeNet) ?: return@runCatching null
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@runCatching null
                val info = caps.transportInfo as? WifiInfo
                info?.rssi ?: caps.signalStrength.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED }
            }.getOrNull()
            if (fromCaps != null) return fromCaps
        }
        return runCatching {
            wifiManager?.connectionInfo?.rssi ?: -127
        }.getOrDefault(-127)
    }

    private fun readFreeStorageMb(): Long {
        return runCatching {
            if (!storageDir.exists()) storageDir.mkdirs()
            val target = if (storageDir.exists()) storageDir else appContext.filesDir
            val stat = StatFs(target.absolutePath)
            stat.availableBytes / (1024L * 1024L)
        }.getOrDefault(0L)
    }
}
