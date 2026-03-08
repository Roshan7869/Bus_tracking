package com.example.bustrackingapp.feature_tracking.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import com.example.bustrackingapp.MainActivity
import com.example.bustrackingapp.R
import com.example.bustrackingapp.feature_tracking.data.repository.FirebaseTrackingRepository
import com.example.bustrackingapp.feature_tracking.data.repository.TrackingRepository
import com.example.bustrackingapp.feature_tracking.domain.model.ConfidenceLevel
import com.example.bustrackingapp.feature_tracking.domain.model.TrackingPacket
import com.example.bustrackingapp.feature_tracking.util.LocationQualityEvaluator
import com.example.bustrackingapp.feature_tracking.util.TrackingDeviceStateReader
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.Priority
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class BusTrackingForegroundService : Service() {

    @Inject lateinit var fusedLocationProviderClient: FusedLocationProviderClient
    @Inject lateinit var trackingRepository: TrackingRepository
    @Inject lateinit var firebaseTrackingRepository: FirebaseTrackingRepository
    @Inject lateinit var trackingDeviceStateReader: TrackingDeviceStateReader
    @Inject lateinit var locationQualityEvaluator: LocationQualityEvaluator

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeatJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val _state = MutableStateFlow<TrackingState>(TrackingState.Idle)
    val state = _state.asStateFlow()

    private var lastLocation: Location? = null
    private var lastLocationTimestamp: Long = 0L
    private var currentHeartbeatInterval = HEARTBEAT_INTERVAL_MS
    private var stationaryStartTime: Long? = null

    private val runtimePrefs by lazy {
        getSharedPreferences(TrackingBootReceiver.PREF_NAME, Context.MODE_PRIVATE)
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(locationResult: LocationResult) {
            lastLocation = locationResult.lastLocation
            lastLocationTimestamp = System.currentTimeMillis()
            runtimePrefs.edit().putLong(KEY_LAST_LOCATION_TS, lastLocationTimestamp).apply()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopTracking()
            ACTION_START -> {
                val busId = intent.getStringExtra(EXTRA_BUS_ID).orEmpty()
                val driverId = intent.getStringExtra(EXTRA_DRIVER_ID).orEmpty()
                
                if (busId.isBlank() || driverId.isBlank()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                
                startTracking(busId, driverId)
            }
        }
        return START_STICKY
    }

    private fun startTracking(busId: String, driverId: String) {
        _state.value = TrackingState.Tracking(busId, driverId)
        startForeground(NOTIFICATION_ID, createNotification())
        acquireWakeLockIfNeeded()
        startLocationUpdates()
        startHeartbeat()
    }

    override fun onDestroy() {
        stopTracking()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startLocationUpdates() {
        if (!hasLocationPermission()) return

        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, LOCATION_UPDATE_INTERVAL_MS)
            .setMinUpdateIntervalMillis(FASTEST_UPDATE_INTERVAL_MS)
            .setMinUpdateDistanceMeters(MIN_DISPLACEMENT_METERS)
            .build()

        fusedLocationProviderClient.requestLocationUpdates(request, locationCallback, mainLooper)
    }

    private fun startHeartbeat() {
        if (heartbeatJob?.isActive == true) return

        heartbeatJob = serviceScope.launch {
            while (isActive) {
                val currentState = _state.value
                if (currentState !is TrackingState.Tracking) break

                acquireWakeLockIfNeeded()
                val now = System.currentTimeMillis()
                val networkType = trackingDeviceStateReader.getNetworkType()
                val batteryPercentage = trackingDeviceStateReader.getBatteryPercentage()

                var sentSuccessfully = false
                lastLocation?.let { location ->
                    val packet = createPacket(location, batteryPercentage, networkType, currentState)

                    // Transmit to both REST API and Firebase
                    sentSuccessfully = trackingRepository.transmit(packet)
                    serviceScope.launch { firebaseTrackingRepository.updateLocation(packet) }

                    handleStationaryLogic(location, now, batteryPercentage, networkType, currentState)
                }

                if (now - lastLocationTimestamp > NO_LOCATION_UPDATE_THRESHOLD_MS) {
                    sendNoLocationPacket(now, batteryPercentage, networkType, currentState)
                }

                publishRuntimeStatus(now, batteryPercentage, networkType, sentSuccessfully)
                delay(currentHeartbeatInterval)
            }
        }
    }

    private suspend fun handleStationaryLogic(
        location: Location,
        now: Long,
        batteryPercentage: Int,
        networkType: String,
        currentState: TrackingState.Tracking
    ) {
        if (location.speed < 1.0f) {
            if (stationaryStartTime == null) {
                stationaryStartTime = now
                _state.update { if (it is TrackingState.Tracking) it.copy(isStationary = true, autoStopWarningShown = false) else it }
            }
            
            val stationaryMs = now - stationaryStartTime!!
            
            // Throttle heartbeat after 5 min stationary
            if (stationaryMs > 5 * 60 * 1000L) {
                currentHeartbeatInterval = STATIONARY_HEARTBEAT_INTERVAL_MS
            }
            
            // Warn driver 5 min before auto-stop
            if (stationaryMs > AUTO_STOP_THRESHOLD_MS - 5 * 60 * 1000L && !currentState.autoStopWarningShown) {
                _state.update { if (it is TrackingState.Tracking) it.copy(autoStopWarningShown = true) else it }
                updateNotification("Bus idle — auto-stopping in 5 minutes")
            }
            
            // Auto-stop after 30 min stationary
            if (stationaryMs > AUTO_STOP_THRESHOLD_MS) {
                val stopPacket = createPacket(location, batteryPercentage, networkType, currentState).copy(
                    confidenceFlag = ConfidenceLevel.AUTO_STOPPED,
                    speedKmph = 0f
                )
                trackingRepository.transmit(stopPacket)
                firebaseTrackingRepository.updateLocation(stopPacket)
                stopTracking()
            }
        } else {
            stationaryStartTime = null
            currentHeartbeatInterval = HEARTBEAT_INTERVAL_MS
            _state.update { if (it is TrackingState.Tracking) it.copy(isStationary = false, autoStopWarningShown = false) else it }
        }
    }

    private suspend fun sendNoLocationPacket(
        now: Long,
        batteryPercentage: Int,
        networkType: String,
        currentState: TrackingState.Tracking
    ) {
        val noLocationPacket = TrackingPacket(
            busId = currentState.busId,
            driverId = currentState.driverId,
            latitude = 0.0,
            longitude = 0.0,
            speedKmph = 0f,
            headingDegree = 0f,
            accuracyMeters = 999f,
            locationSource = "GNSS",
            satelliteCount = null,
            timestampUnix = now,
            batteryPercentage = batteryPercentage,
            networkType = networkType,
            confidenceFlag = ConfidenceLevel.NO_LOCATION_UPDATE,
        )
        trackingRepository.transmit(noLocationPacket)
        firebaseTrackingRepository.updateLocation(noLocationPacket)
    }

    private suspend fun publishRuntimeStatus(
        now: Long,
        batteryPercentage: Int,
        networkType: String,
        sentSuccessfully: Boolean,
    ) {
        runtimePrefs.edit()
            .putLong(KEY_LAST_HEARTBEAT_TS, now)
            .putLong(KEY_LAST_SUCCESS_TS, if (sentSuccessfully) now else runtimePrefs.getLong(KEY_LAST_SUCCESS_TS, 0L))
            .putInt(KEY_BUFFERED_COUNT, trackingRepository.getBufferedCount())
            .putInt(KEY_BATTERY_PERCENT, batteryPercentage)
            .putString(KEY_NETWORK_TYPE, networkType)
            .apply()
    }

    private fun createPacket(
        location: Location,
        batteryPercentage: Int,
        networkType: String,
        currentState: TrackingState.Tracking
    ): TrackingPacket {
        val satelliteCount: Int? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) location.extras?.getInt("satellites") else null
        var confidenceFlag = locationQualityEvaluator.confidenceFlag(location, satelliteCount)
        
        // Check for low battery alert
        if (batteryPercentage <= LOW_BATTERY_ALERT_THRESHOLD && !currentState.lowBatteryAlertSent) {
            confidenceFlag = ConfidenceLevel.LOW_BATTERY
            _state.update { if (it is TrackingState.Tracking) it.copy(lowBatteryAlertSent = true) else it }
        } else if (batteryPercentage > LOW_BATTERY_ALERT_THRESHOLD && currentState.lowBatteryAlertSent) {
            _state.update { if (it is TrackingState.Tracking) it.copy(lowBatteryAlertSent = false) else it }
        }

        return TrackingPacket(
            busId = currentState.busId,
            driverId = currentState.driverId,
            latitude = location.latitude,
            longitude = location.longitude,
            speedKmph = location.speed * 3.6f,
            headingDegree = location.bearing,
            accuracyMeters = location.accuracy,
            locationSource = locationQualityEvaluator.getLocationSource(location),
            satelliteCount = satelliteCount,
            timestampUnix = System.currentTimeMillis(),
            batteryPercentage = batteryPercentage,
            networkType = networkType,
            confidenceFlag = confidenceFlag,
        )
    }

    private fun stopTracking() {
        _state.value = TrackingState.Stopping
        heartbeatJob?.cancel()
        fusedLocationProviderClient.removeLocationUpdates(locationCallback)
        wakeLock?.takeIf { it.isHeld }?.release()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        _state.value = TrackingState.Idle
        stopSelf()
    }

    private fun buildNotification(contentText: String): Notification {
        createNotificationChannel()
        val mainIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, mainIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Bus tracking active")
            .setContentText(contentText)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun createNotification(): Notification =
        buildNotification("Live location is being shared every 15 seconds")

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Bus Tracking",
                NotificationManager.IMPORTANCE_LOW,
            )
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLockIfNeeded() {
        val manager = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (wakeLock == null) {
            wakeLock = manager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:BusTrackingWakeLock")
        }
        if (wakeLock?.isHeld != true) {
            wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun hasLocationPermission(): Boolean {
        return ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val ACTION_START = "bus_tracking_start"
        const val ACTION_STOP = "bus_tracking_stop"
        const val EXTRA_BUS_ID = "extra_bus_id"
        const val EXTRA_DRIVER_ID = "extra_driver_id"

        const val KEY_LAST_HEARTBEAT_TS = "tracking_last_heartbeat_ts"
        const val KEY_LAST_SUCCESS_TS = "tracking_last_success_ts"
        const val KEY_LAST_LOCATION_TS = "tracking_last_location_ts"
        const val KEY_BUFFERED_COUNT = "tracking_buffered_count"
        const val KEY_BATTERY_PERCENT = "tracking_battery_percent"
        const val KEY_NETWORK_TYPE = "tracking_network_type"

        private const val CHANNEL_ID = "bus_tracking_channel"
        private const val NOTIFICATION_ID = 404
        private const val LOCATION_UPDATE_INTERVAL_MS = 3_000L
        private const val FASTEST_UPDATE_INTERVAL_MS = 2_000L
        private const val MIN_DISPLACEMENT_METERS = 5f
        private const val HEARTBEAT_INTERVAL_MS = 15_000L
        private const val STATIONARY_HEARTBEAT_INTERVAL_MS = 60_000L
        private const val AUTO_STOP_THRESHOLD_MS = 30 * 60 * 1000L // 30 minutes
        private const val NO_LOCATION_UPDATE_THRESHOLD_MS = 60_000L
        private const val LOW_BATTERY_ALERT_THRESHOLD = 20
        private const val WAKE_LOCK_TIMEOUT_MS = 20 * 60 * 1000L

        fun start(context: Context, busId: String, driverId: String) {
            val intent = Intent(context, BusTrackingForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_BUS_ID, busId)
                putExtra(EXTRA_DRIVER_ID, driverId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, BusTrackingForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
