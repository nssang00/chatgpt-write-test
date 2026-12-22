package com.example.gpsroutesim

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.io.IOException
import java.util.Locale

/** 경로 조회(지오코딩 + OSRM + 구간 계산) 전체를 기다리는 최대 시간. 이를 넘으면 오류를 보여주고 버튼을 되돌린다. */
private const val ROUTE_QUERY_TIMEOUT_MS = 25_000L

class MainActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private lateinit var etOrigin: EditText
    private lateinit var etDest: EditText
    private lateinit var etMinutes: EditText
    private lateinit var etBaseLimit: EditText
    private lateinit var cbAutoZones: CheckBox
    private lateinit var cbFollow: CheckBox
    private lateinit var spLimit: Spinner
    private lateinit var btnImport: Button
    private lateinit var btnRoute: Button
    private lateinit var btnStart: Button
    private lateinit var tvSpeed: TextView
    private lateinit var tvLimit: TextView
    private lateinit var tvProgress: TextView
    private lateinit var tvZone: TextView

    private var routePlan: RoutePlan? = null
    private var seedAndOsmZones: List<SpeedZone> = emptyList()
    private var autoZones: List<SpeedZone> = emptyList()
    private val customZones = ArrayList<SpeedZone>()
    private var routeZones: List<SpeedZone> = emptyList()
    private var lastRouteSummary: String? = null
    private var isBusy = false
    private var lastFinishedNotified = false
    private var pendingStartAfterPermission = false

    private var routeOverlay: Polyline? = null
    private var startMarker: Marker? = null
    private var endMarker: Marker? = null
    private var movingMarker: Marker? = null
    private val zoneMarkers = ArrayList<Marker>()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val fineGranted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val coarseGranted = grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            if (!fineGranted && !coarseGranted) {
                toast(getString(R.string.permission_location_denied))
                pendingStartAfterPermission = false
            } else if (pendingStartAfterPermission) {
                pendingStartAfterPermission = false
                startSimulation()
            }
        }

    private val zoneFilePicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) importZonesFromUri(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        initOsmdroid()
        setContentView(R.layout.activity_main)
        bindViews()
        setupMap()
        setupControls()
        collectSimState()
        updateButtons()
        requestPermissionsIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
    }

    override fun onPause() {
        map.onPause()
        super.onPause()
    }

    // -----------------------------------------------------------------------
    // Setup
    // -----------------------------------------------------------------------

    private fun initOsmdroid() {
        val cfg = Configuration.getInstance()
        val prefs = getSharedPreferences("osmdroid", Context.MODE_PRIVATE)
        cfg.load(applicationContext, prefs)
        val base = File(filesDir, "osmdroid")
        cfg.osmdroidBasePath = base
        cfg.osmdroidTileCache = File(base, "tiles")
        // OSM 타일 서버 정책: User-Agent 는 앱 제품명/버전으로 시작해야 한다.
        // 패키지명으로 시작하는 UA("com.example.gpsroutesim ...")는 차단되어 HTTP 200 + "osm.wiki/Blocked" 오류 타일이 내려온다.
        // "GpsRouteSim/1.0 (com.example.gpsroutesim)" 형식은 정상 타일(HTTP 200, x-blocked 없음)을 반환한다.
        cfg.userAgentValue = "GpsRouteSim/1.0 (${packageName})"
        cfg.tileFileSystemCacheMaxBytes = 60L * 1024L * 1024L
    }

    private fun bindViews() {
        map = findViewById(R.id.mapView)
        etOrigin = findViewById(R.id.etOrigin)
        etDest = findViewById(R.id.etDest)
        etMinutes = findViewById(R.id.etMinutes)
        etBaseLimit = findViewById(R.id.etBaseLimit)
        cbAutoZones = findViewById(R.id.cbAutoZones)
        cbFollow = findViewById(R.id.cbFollow)
        spLimit = findViewById(R.id.spLimit)
        btnImport = findViewById(R.id.btnImport)
        btnRoute = findViewById(R.id.btnRoute)
        btnStart = findViewById(R.id.btnStart)
        tvSpeed = findViewById(R.id.tvSpeed)
        tvLimit = findViewById(R.id.tvLimit)
        tvProgress = findViewById(R.id.tvProgress)
        tvZone = findViewById(R.id.tvZone)
    }

    private fun setupMap() {
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.setTilesScaledToDpi(true)
        map.setMinZoomLevel(3.0)
        map.setMaxZoomLevel(20.0)
        map.controller.setZoom(12.5)
        map.controller.setCenter(GeoPoint(37.5665, 126.9780))
        map.overlays.add(
            0,
            MapEventsOverlay(object : MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean = false
                override fun longPressHelper(p: GeoPoint?): Boolean {
                    if (p != null) onMapLongPress(p)
                    return true
                }
            })
        )
        // OSM 타일 사용 정책상 출처 표시(© OpenStreetMap contributors)를 지도 모서리에 항상 보여 준다.
        map.overlays.add(CopyrightOverlay(this))
    }

    private fun setupControls() {
        btnRoute.setOnClickListener { queryRoute() }
        btnStart.setOnClickListener { onStartStopClicked() }
        btnImport.setOnClickListener {
            try {
                zoneFilePicker.launch(arrayOf("*/*"))
            } catch (e: Exception) {
                toast(getString(R.string.msg_import_failed, e.localizedMessage ?: "파일 선택기를 열 수 없습니다"))
            }
        }
        cbAutoZones.setOnCheckedChangeListener { _, _ ->
            if (routePlan != null) {
                refreshEffectiveZones(redraw = true)
                if (!SimulationBus.state.value.running) {
                    tvZone.text = getString(R.string.zone_idle_format, routeZones.size)
                }
            }
        }
    }

    private fun collectSimState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                SimulationBus.state.collect { state -> renderState(state) }
            }
        }
    }

    private fun requestPermissionsIfNeeded() {
        val needed = ArrayList<String>()
        if (!hasLocationPermission()) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) permissionLauncher.launch(needed.toTypedArray())
    }

    // -----------------------------------------------------------------------
    // Route query
    // -----------------------------------------------------------------------

    private fun queryRoute() {
        if (isBusy) return
        if (SimulationBus.state.value.running) {
            toast(getString(R.string.msg_stop_first))
            return
        }
        val originText = etOrigin.text.toString().trim()
        val destText = etDest.text.toString().trim()
        if (originText.isEmpty() || destText.isEmpty()) {
            toast(getString(R.string.err_need_addresses))
            return
        }
        val minutes = parseMinutes()
        if (minutes == null) {
            toast(getString(R.string.err_invalid_minutes))
            return
        }
        val baseLimit = parseBaseLimit()
        if (baseLimit == null) {
            toast(getString(R.string.err_invalid_limit))
            return
        }
        hideKeyboard()
        isBusy = true
        updateButtons()
        btnRoute.text = getString(R.string.btn_route_loading)
        tvZone.text = ""
        tvProgress.text = getString(R.string.route_loading)

        lifecycleScope.launch {
            try {
                // 네트워크 조회 + JSON 파싱/경로·구간 계산을 IO 스레드에서 하고, 전체에 25초 상한을 둔다.
                // 상한을 넘거나 실패하면 반드시 아래 catch 로 빠져 "조회 중..." 에서 벗어난다.
                val computed = withTimeoutOrNull(ROUTE_QUERY_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) {
                        val fromDeferred = async { RouteEngine.resolvePlace(originText, "출발지") }
                        val toDeferred = async { RouteEngine.resolvePlace(destText, "도착지") }
                        val from = fromDeferred.await()
                        val to = toDeferred.await()
                        val plan = RouteEngine.fetchRoute(from, to)
                        val path = plan.path
                        val onRouteSeed = SpeedCameraCatalog.zonesOnRoute(path, SpeedCameraCatalog.builtInZones())
                        val onRouteOsm = SpeedCameraCatalog.zonesOnRoute(path, plan.osmZones)
                        RouteComputation(
                            from = from,
                            to = to,
                            plan = plan,
                            seedAndOsmZones = onRouteSeed + onRouteOsm,
                            autoZones = SpeedCameraCatalog.autoZonesAlong(path)
                        )
                    }
                } ?: throw IOException(getString(R.string.route_timeout_error))

                val from = computed.from
                val to = computed.to
                val plan = computed.plan
                val path = plan.path
                seedAndOsmZones = computed.seedAndOsmZones
                autoZones = computed.autoZones
                routePlan = plan
                lastFinishedNotified = false
                if (!SimulationBus.state.value.running) {
                    SimulationBus.state.value = SimState()
                }
                refreshEffectiveZones(redraw = true)
                drawRoute(plan, routeZones)

                val effectiveCount = routeZones.size
                val totalKm = path.totalMeters / 1000.0
                val avgKmh = minOf(path.totalMeters / (minutes * 60.0) * 3.6, baseLimit.toDouble())
                lastRouteSummary = getString(
                    R.string.route_summary,
                    from.label, to.label, totalKm, minutes, avgKmh, effectiveCount
                )
                tvSpeed.text = getString(R.string.speed_placeholder)
                tvLimit.text = getString(R.string.limit_format, baseLimit)
                tvProgress.text = lastRouteSummary
                tvZone.text = getString(R.string.zone_idle_format, effectiveCount)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                routePlan = null
                routeZones = emptyList()
                lastRouteSummary = null
                val msg = e.localizedMessage ?: e.javaClass.simpleName
                tvProgress.text = getString(R.string.route_error, msg)
                tvZone.text = ""
            } finally {
                isBusy = false
                btnRoute.text = getString(R.string.btn_route)
                updateButtons()
            }
        }
    }

    private data class RouteComputation(
        val from: PlaceResult,
        val to: PlaceResult,
        val plan: RoutePlan,
        val seedAndOsmZones: List<SpeedZone>,
        val autoZones: List<SpeedZone>
    )

    private fun refreshEffectiveZones(redraw: Boolean) {
        val plan = routePlan
        if (plan == null) {
            routeZones = emptyList()
            return
        }
        val path = plan.path
        val combined = ArrayList<SpeedZone>()
        combined.addAll(seedAndOsmZones)
        if (cbAutoZones.isChecked) combined.addAll(autoZones)
        combined.addAll(customZones)
        routeZones = combined.filter { path.project(it.lat, it.lon).offsetMeters <= it.radiusMeters }
        if (redraw) {
            addZoneMarkers(routeZones)
            map.invalidate()
        }
    }

    // -----------------------------------------------------------------------
    // Map drawing
    // -----------------------------------------------------------------------

    private fun drawRoute(plan: RoutePlan, zones: List<SpeedZone>) {
        routeOverlay?.let { map.overlays.remove(it) }
        startMarker?.let { map.overlays.remove(it) }
        endMarker?.let { map.overlays.remove(it) }
        movingMarker?.let { map.overlays.remove(it) }
        movingMarker = null
        zoneMarkers.forEach { map.overlays.remove(it) }
        zoneMarkers.clear()

        val pts = plan.path.points
        val line = Polyline(map)
        line.setPoints(pts)
        line.outlinePaint.color = Color.parseColor("#22D3EE")
        line.outlinePaint.strokeWidth = 12f
        line.outlinePaint.style = Paint.Style.STROKE
        line.outlinePaint.strokeJoin = Paint.Join.ROUND
        line.outlinePaint.strokeCap = Paint.Cap.ROUND
        line.outlinePaint.isAntiAlias = true
        map.overlays.add(line)
        routeOverlay = line

        val start = Marker(map).apply {
            position = pts.first()
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_start_marker)
            title = getString(R.string.marker_start)
            snippet = plan.from.label
            setInfoWindowAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_TOP)
        }
        val end = Marker(map).apply {
            position = pts.last()
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_end_marker)
            title = getString(R.string.marker_end)
            snippet = plan.to.label
            setInfoWindowAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_TOP)
        }
        startMarker = start
        endMarker = end
        map.overlays.add(start)
        map.overlays.add(end)

        addZoneMarkers(zones)
        val bbox = BoundingBox.fromGeoPoints(pts)
        map.post { map.zoomToBoundingBox(bbox, true) }
        map.invalidate()
    }

    private fun addZoneMarkers(zones: List<SpeedZone>) {
        zoneMarkers.forEach { map.overlays.remove(it) }
        zoneMarkers.clear()
        for (z in zones) {
            val m = Marker(map).apply {
                position = GeoPoint(z.lat, z.lon)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_zone_marker)
                title = z.name
                snippet = String.format(
                    Locale.KOREA, "%d km/h · %s · 반경 %d m",
                    z.limitKmh, z.kind.label, z.radiusMeters.toInt()
                )
                setInfoWindowAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_TOP)
            }
            zoneMarkers.add(m)
            map.overlays.add(m)
        }
    }

    private fun ensureMovingMarker(): Marker {
        movingMarker?.let { return it }
        val m = Marker(map).apply {
            position = GeoPoint(37.5665, 126.9780)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_nav_arrow)
            title = getString(R.string.marker_moving, 0)
            setInfoWindowAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_TOP)
        }
        movingMarker = m
        map.overlays.add(m)
        return m
    }

    private fun updateMovingMarker(state: SimState, follow: Boolean) {
        if (routePlan == null) return
        if (state.lat == 0.0 && state.lon == 0.0) return
        val m = ensureMovingMarker()
        val gp = GeoPoint(state.lat, state.lon)
        m.position = gp
        m.rotation = state.bearingDeg.toFloat()
        m.title = getString(R.string.marker_moving, state.speedKmh.toInt())
        if (follow) {
            if (map.zoomLevel < 15.5) map.controller.setZoom(16.0)
            map.controller.setCenter(gp)
        }
        map.invalidate()
    }

    // -----------------------------------------------------------------------
    // Custom speed-limit zone (long-press on map)
    // -----------------------------------------------------------------------

    private fun onMapLongPress(point: GeoPoint) {
        if (SimulationBus.state.value.running) {
            toast(getString(R.string.msg_stop_first))
            return
        }
        val plan = routePlan
        if (plan == null) {
            toast(getString(R.string.msg_query_route_first))
            return
        }
        val proj = plan.path.project(point.latitude, point.longitude)
        if (proj.offsetMeters > 300.0) {
            toast(getString(R.string.msg_too_far_from_route, proj.offsetMeters.toInt()))
            return
        }
        val limit = selectedManualLimit()
        val zone = SpeedZone(
            id = "manual-${System.currentTimeMillis()}",
            name = "수동 단속구간 (${limit} km/h)",
            lat = proj.lat,
            lon = proj.lon,
            radiusMeters = 120.0,
            limitKmh = limit,
            kind = ZoneKind.MANUAL,
            source = "manual"
        )
        customZones.add(zone)
        refreshEffectiveZones(redraw = true)
        tvZone.text = getString(R.string.zone_idle_format, routeZones.size)
        toast(getString(R.string.msg_zone_added, limit, proj.chainageMeters.toInt()))
    }

    private fun selectedManualLimit(): Int {
        val text = spLimit.selectedItem?.toString() ?: return 50
        return Regex("\\d+").find(text)?.value?.toIntOrNull() ?: 50
    }

    // -----------------------------------------------------------------------
    // CSV / JSON zone import
    // -----------------------------------------------------------------------

    private fun importZonesFromUri(uri: Uri) {
        tvZone.text = getString(R.string.msg_import_loading)
        lifecycleScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                        val sb = StringBuilder()
                        var line = reader.readLine()
                        var lines = 0
                        while (line != null && lines < 5000 && sb.length < 300_000) {
                            sb.append(line).append('\n')
                            lines++
                            line = reader.readLine()
                        }
                        sb.toString()
                    } ?: throw IllegalStateException("파일을 열 수 없습니다")
                }
                val parsed = SpeedCameraCatalog.parseZoneFile(text)
                if (parsed.isEmpty()) {
                    tvZone.text = ""
                    toast(getString(R.string.msg_import_failed, "허용되는 구간이 없습니다"))
                    return@launch
                }
                customZones.addAll(parsed)
                refreshEffectiveZones(redraw = true)
                tvZone.text = getString(R.string.msg_import_result, parsed.size)
                toast(getString(R.string.msg_import_result, parsed.size))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                tvZone.text = ""
                toast(getString(R.string.msg_import_failed, e.localizedMessage ?: e.javaClass.simpleName))
            }
        }
    }

    // -----------------------------------------------------------------------
    // Start / stop simulation
    // -----------------------------------------------------------------------

    private fun onStartStopClicked() {
        if (SimulationBus.state.value.running) {
            val stopIntent = Intent(this, MockLocationService::class.java)
                .setAction(MockLocationService.ACTION_STOP)
            startService(stopIntent)
            return
        }
        if (routePlan == null) {
            toast(getString(R.string.err_no_route))
            return
        }
        if (!hasLocationPermission()) {
            pendingStartAfterPermission = true
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
        startSimulation()
    }

    private fun startSimulation() {
        val plan = routePlan ?: return
        val minutes = parseMinutes()
        if (minutes == null) {
            toast(getString(R.string.err_invalid_minutes))
            return
        }
        val baseLimit = parseBaseLimit()
        if (baseLimit == null) {
            toast(getString(R.string.err_invalid_limit))
            return
        }
        refreshEffectiveZones(redraw = true)
        val config = SimConfig(targetMinutes = minutes, baseLimitKmh = baseLimit)
        SimulationBus.pendingRequest = SimulationRequest(plan, routeZones, config)
        lastFinishedNotified = false
        val startIntent = Intent(this, MockLocationService::class.java)
            .setAction(MockLocationService.ACTION_START)
        ContextCompat.startForegroundService(this, startIntent)
    }

    // -----------------------------------------------------------------------
    // State rendering
    // -----------------------------------------------------------------------

    private fun renderState(state: SimState) {
        if (state.running) {
            lastFinishedNotified = false
            tvSpeed.text = String.format(Locale.KOREA, "%.0f", state.speedKmh)
            tvLimit.text = getString(R.string.limit_format, state.limitKmh)
            val pct = (state.progress * 100.0).toInt().coerceIn(0, 100)
            tvProgress.text = getString(
                R.string.progress_format,
                pct,
                state.remainingMeters / 1000.0,
                formatDuration(state.remainingSeconds)
            )
            tvZone.text = when {
                !state.mockError.isNullOrBlank() -> "⚠ ${state.mockError}"
                state.zoneWarning && state.activeZoneLimitKmh != null -> {
                    if (state.insideZone) {
                        getString(
                            R.string.zone_inside_format,
                            state.activeZoneLimitKmh ?: 0,
                            state.activeZoneName ?: ""
                        )
                    } else {
                        getString(
                            R.string.zone_approach_format,
                            state.activeZoneLimitKmh ?: 0,
                            state.activeZoneName ?: ""
                        )
                    }
                }
                else -> ""
            }
            updateMovingMarker(state, follow = cbFollow.isChecked)
        } else if (state.finished) {
            tvSpeed.text = getString(R.string.speed_placeholder)
            tvLimit.text = getString(R.string.limit_format, state.limitKmh)
            tvProgress.text = lastRouteSummary ?: getString(
                R.string.progress_format, 100, 0.0, formatDuration(0.0)
            )
            tvZone.text = getString(R.string.arrived_message)
            updateMovingMarker(state, follow = false)
            if (!lastFinishedNotified) {
                lastFinishedNotified = true
                toast(getString(R.string.arrived_message))
            }
        } else {
            tvSpeed.text = getString(R.string.speed_placeholder)
            if (routePlan == null) {
                tvLimit.text = getString(R.string.limit_placeholder)
                tvProgress.text = state.message ?: getString(R.string.idle_hint)
                tvZone.text = state.mockError?.let { "⚠ $it" } ?: ""
            } else {
                val baseLimit = parseBaseLimit()
                tvLimit.text = if (baseLimit != null) {
                    getString(R.string.limit_format, baseLimit)
                } else {
                    getString(R.string.limit_placeholder)
                }
                tvProgress.text = state.message ?: lastRouteSummary ?: getString(R.string.idle_hint)
                tvZone.text = when {
                    !state.mockError.isNullOrBlank() -> "⚠ ${state.mockError}"
                    state.message != null -> ""
                    else -> getString(R.string.zone_idle_format, routeZones.size)
                }
            }
        }
        updateButtons()
    }

    private fun updateButtons() {
        val running = SimulationBus.state.value.running
        btnRoute.isEnabled = !isBusy && !running
        btnStart.isEnabled = running || (routePlan != null && !isBusy)
        if (running) {
            btnStart.text = getString(R.string.btn_stop)
            btnStart.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.danger))
            btnStart.setTextColor(ContextCompat.getColor(this, R.color.white))
        } else {
            btnStart.text = getString(R.string.btn_start)
            btnStart.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.success))
            btnStart.setTextColor(ContextCompat.getColor(this, R.color.btn_dark_text))
        }
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun parseMinutes(): Double? {
        val text = etMinutes.text.toString().trim().replace(',', '.')
        val minutes = text.toDoubleOrNull() ?: return null
        if (minutes <= 0.0 || minutes > 600.0) return null
        return minutes
    }

    private fun parseBaseLimit(): Int? {
        val v = etBaseLimit.text.toString().trim().toIntOrNull() ?: return null
        if (v !in 10..150) return null
        return v
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
        currentFocus?.clearFocus()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
