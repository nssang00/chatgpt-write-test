package com.example.gpsroutesim

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 포그라운드(위치) 서비스에서 시간 목표 속도 시뮬레이션을 진행하고,
 * 매 틱마다 모의 위치(FLP setMockLocation + LocationManager 테스트 프로바이더)를 주입한다.
 */
class MockLocationService : Service() {

    companion object {
        private const val TAG = "MockLocationService"
        const val ACTION_START = "com.example.gpsroutesim.action.START"
        const val ACTION_STOP = "com.example.gpsroutesim.action.STOP"
        const val CHANNEL_ID = "gps_sim_channel"
        const val NOTIFICATION_ID = 1001
        const val TICK_MS = 500L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var simJob: Job? = null

    private lateinit var locationManager: LocationManager
    private lateinit var fusedClient: FusedLocationProviderClient

    private var testProviderReady = false
    private var fusedReady = false
    private var fusedPending = false
    private var mockError: String? = null
    private var isForegroundStarted = false

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        fusedClient = LocationServices.getFusedLocationProviderClient(applicationContext)
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSimulation(stopMessage = getString(R.string.msg_stopped))
                return START_NOT_STICKY
            }
            else -> {
                val request = SimulationBus.pendingRequest
                if (request == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!hasLocationPermission()) {
                    val message = getString(R.string.mock_error_permission)
                    SimulationBus.state.value = SimState(running = false, message = message, mockError = message)
                    stopSelf()
                    return START_NOT_STICKY
                }
                val startPoint = request.plan.path.sample(0.0)
                val total = request.plan.path.totalMeters
                val initial = SimState(
                    running = true,
                    lat = startPoint.lat,
                    lon = startPoint.lon,
                    bearingDeg = startPoint.bearingDeg,
                    limitKmh = request.config.baseLimitKmh,
                    totalMeters = total,
                    remainingMeters = total
                )
                startForegroundCompat(initial)
                startSimulation(request)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        simJob?.cancel()
        teardownInjection()
        scope.cancel()
        super.onDestroy()
    }

    // -----------------------------------------------------------------------
    // Simulation loop
    // -----------------------------------------------------------------------

    private fun startSimulation(request: SimulationRequest) {
        simJob?.cancel()
        mockError = null
        testProviderReady = false
        fusedReady = false
        fusedPending = false
        setupTestProvider()
        setupFusedMock()

        val simulator = RouteSimulator(request.plan, request.zones, request.config)
        simJob = scope.launch {
            var lastNanos = SystemClock.elapsedRealtimeNanos()
            var lastNotifMs = 0L
            while (isActive) {
                val nowNanos = SystemClock.elapsedRealtimeNanos()
                val dt = ((nowNanos - lastNanos) / 1_000_000_000.0).coerceIn(0.05, 2.0)
                lastNanos = nowNanos

                val tick = simulator.advance(dt)
                injectLocation(tick)
                val state = buildState(tick, running = !tick.finished, finished = tick.finished)
                SimulationBus.state.value = state

                val nowMs = SystemClock.elapsedRealtime()
                if (nowMs - lastNotifMs >= 450L) {
                    lastNotifMs = nowMs
                    NotificationManagerCompat.from(this@MockLocationService)
                        .notify(NOTIFICATION_ID, buildNotification(state))
                }
                if (tick.finished) break
                delay(TICK_MS)
            }

            // 도착: finished=true 상태는 이미 게시했다. 서비스/모의 위치를 정리한다.
            teardownInjection()
            if (isForegroundStarted) {
                stopForeground(Service.STOP_FOREGROUND_REMOVE)
                isForegroundStarted = false
            }
            stopSelf()
        }
    }

    private fun buildState(tick: SimTick, running: Boolean, finished: Boolean): SimState = SimState(
        running = running,
        finished = finished,
        lat = tick.lat,
        lon = tick.lon,
        bearingDeg = tick.bearingDeg,
        speedKmh = tick.speedKmh,
        limitKmh = tick.limitKmh,
        cruiseKmh = tick.cruiseKmh,
        zoneWarning = tick.zoneWarning,
        insideZone = tick.insideZone,
        activeZoneName = tick.activeZoneName,
        activeZoneLimitKmh = tick.activeZoneLimitKmh,
        progress = tick.progress,
        traveledMeters = tick.traveledMeters,
        totalMeters = tick.totalMeters,
        remainingMeters = tick.remainingMeters,
        remainingSeconds = tick.remainingSeconds,
        mockError = mockError,
        message = if (finished) getString(R.string.arrived_message) else null
    )

    private fun stopSimulation(stopMessage: String?) {
        simJob?.cancel()
        simJob = null
        teardownInjection()
        val prev = SimulationBus.state.value
        if (prev.running) {
            SimulationBus.state.value = prev.copy(
                running = false,
                finished = false,
                speedKmh = 0.0,
                zoneWarning = false,
                insideZone = false,
                activeZoneName = null,
                activeZoneLimitKmh = null,
                remainingSeconds = 0.0,
                message = stopMessage
            )
        }
        if (isForegroundStarted) {
            stopForeground(Service.STOP_FOREGROUND_REMOVE)
            isForegroundStarted = false
        }
        stopSelf()
    }

    // -----------------------------------------------------------------------
    // Mock location injection
    // -----------------------------------------------------------------------

    private fun setupTestProvider() {
        try {
            try {
                locationManager.removeTestProvider(LocationManager.GPS_PROVIDER)
            } catch (ignored: Exception) {
            }
            locationManager.addTestProvider(
                LocationManager.GPS_PROVIDER,
                false, false, false, false,
                true, true, true,
                Criteria.POWER_LOW, Criteria.ACCURACY_FINE
            )
            locationManager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
            testProviderReady = true
        } catch (e: SecurityException) {
            testProviderReady = false
            Log.w(TAG, "addTestProvider SecurityException", e)
        } catch (e: Exception) {
            testProviderReady = false
            Log.w(TAG, "addTestProvider failed", e)
        }
    }

    private fun setupFusedMock() {
        fusedPending = true
        try {
            fusedClient.setMockMode(true)
                .addOnSuccessListener {
                    fusedPending = false
                    fusedReady = true
                }
                .addOnFailureListener { e ->
                    fusedPending = false
                    fusedReady = false
                    Log.w(TAG, "FLP setMockMode failed", e)
                    reportMockErrorIfNeeded()
                }
        } catch (e: SecurityException) {
            fusedPending = false
            fusedReady = false
            Log.w(TAG, "FLP setMockMode SecurityException", e)
        } catch (e: Exception) {
            fusedPending = false
            fusedReady = false
            Log.w(TAG, "FLP setMockMode failed", e)
        }
    }

    private fun injectLocation(tick: SimTick) {
        if (!testProviderReady && !fusedReady) {
            if (!fusedPending) reportMockErrorIfNeeded()
            return
        }
        val loc = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = tick.lat
            longitude = tick.lon
            altitude = 30.0
            accuracy = 3.0f
            speed = tick.speedMps.toFloat()
            bearing = tick.bearingDeg.toFloat()
            time = System.currentTimeMillis()
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            verticalAccuracyMeters = 5.0f
            speedAccuracyMetersPerSecond = 0.5f
            bearingAccuracyDegrees = 5.0f
        }
        if (testProviderReady) {
            try {
                locationManager.setTestProviderLocation(LocationManager.GPS_PROVIDER, loc)
            } catch (e: SecurityException) {
                testProviderReady = false
                Log.w(TAG, "setTestProviderLocation SecurityException", e)
                reportMockErrorIfNeeded()
            } catch (e: Exception) {
                Log.w(TAG, "setTestProviderLocation failed", e)
            }
        }
        if (fusedReady) {
            try {
                fusedClient.setMockLocation(loc).addOnFailureListener { e ->
                    fusedReady = false
                    Log.w(TAG, "FLP setMockLocation failed", e)
                    reportMockErrorIfNeeded()
                }
            } catch (e: SecurityException) {
                fusedReady = false
                Log.w(TAG, "FLP setMockLocation SecurityException", e)
                reportMockErrorIfNeeded()
            }
        }
    }

    private fun reportMockErrorIfNeeded() {
        if (testProviderReady || fusedReady || fusedPending) return
        if (mockError != null) return
        mockError = getString(R.string.mock_error_message)
        SimulationBus.state.value = SimulationBus.state.value.copy(mockError = mockError)
        NotificationManagerCompat.from(this)
            .notify(NOTIFICATION_ID, buildNotification(SimulationBus.state.value))
    }

    private fun teardownInjection() {
        try {
            if (fusedReady) fusedClient.setMockMode(false)
        } catch (e: Exception) {
            Log.w(TAG, "FLP setMockMode(false) failed", e)
        }
        fusedReady = false
        fusedPending = false
        try {
            locationManager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, false)
        } catch (e: Exception) {
            Log.w(TAG, "setTestProviderEnabled(false) failed", e)
        }
        try {
            locationManager.removeTestProvider(LocationManager.GPS_PROVIDER)
        } catch (e: Exception) {
            Log.w(TAG, "removeTestProvider failed", e)
        }
        testProviderReady = false
    }

    // -----------------------------------------------------------------------
    // Notification
    // -----------------------------------------------------------------------

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        channel.description = getString(R.string.notif_channel_desc)
        channel.setShowBadge(false)
        nm.createNotificationChannel(channel)
    }

    private fun startForegroundCompat(state: SimState) {
        val notification = buildNotification(state)
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        )
        isForegroundStarted = true
    }

    private fun buildNotification(state: SimState): Notification {
        val pct = (state.progress * 100.0).toInt().coerceIn(0, 100)
        val title = if (state.finished) getString(R.string.notif_arrived) else getString(R.string.notif_title)
        val headline = when {
            state.finished -> getString(R.string.arrived_message)
            state.running -> getString(R.string.notif_headline, state.speedKmh.toInt(), state.limitKmh, pct)
            else -> getString(R.string.notif_stopped)
        }
        val detail = if (state.running) {
            getString(R.string.notif_detail, state.remainingMeters / 1000.0, formatDuration(state.remainingSeconds))
        } else {
            ""
        }
        val zoneText = when {
            state.zoneWarning && state.activeZoneLimitKmh != null -> {
                if (state.insideZone) {
                    getString(
                        R.string.notif_zone_inside,
                        state.activeZoneName ?: "",
                        state.activeZoneLimitKmh ?: 0
                    )
                } else {
                    getString(
                        R.string.notif_zone_approach,
                        state.activeZoneName ?: "",
                        state.activeZoneLimitKmh ?: 0
                    )
                }
            }
            else -> ""
        }
        val mockText = state.mockError.orEmpty()
        val bigText = listOf(headline, detail, zoneText, mockText)
            .filter { it.isNotBlank() }
            .joinToString("\n")

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_nav)
            .setContentTitle(title)
            .setContentText(headline)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setOngoing(state.running)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(contentIntent)
            .build()
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }
}
