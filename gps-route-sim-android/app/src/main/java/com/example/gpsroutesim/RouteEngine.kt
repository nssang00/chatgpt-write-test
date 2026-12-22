package com.example.gpsroutesim

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

// ---------------------------------------------------------------------------
// Data models
// ---------------------------------------------------------------------------

data class PlaceResult(
    val label: String,
    val lat: Double,
    val lon: Double,
    val source: String
)

data class RouteStepInfo(
    val name: String,
    val distanceMeters: Double,
    val maxSpeedKmh: Int?,
    val maneuver: String
)

data class RoutePlan(
    val from: PlaceResult,
    val to: PlaceResult,
    val path: RoutePath,
    val osrmDistanceMeters: Double,
    val osrmDurationSeconds: Double,
    val steps: List<RouteStepInfo>,
    val osmZones: List<SpeedZone>
)

data class PathSample(
    val lat: Double,
    val lon: Double,
    val bearingDeg: Double
)

data class RouteProjection(
    val chainageMeters: Double,
    val offsetMeters: Double,
    val lat: Double,
    val lon: Double
)

data class SimConfig(
    val targetMinutes: Double = 15.0,
    val baseLimitKmh: Int = 60,
    val decelMps2: Double = 2.0,
    val accelMps2: Double = 1.2,
    val zoneMarginKmh: Double = 2.0
)

data class SimulationRequest(
    val plan: RoutePlan,
    val zones: List<SpeedZone>,
    val config: SimConfig
)

data class SimTick(
    val lat: Double,
    val lon: Double,
    val bearingDeg: Double,
    val speedMps: Double,
    val speedKmh: Double,
    val limitKmh: Int,
    val cruiseKmh: Double,
    val zoneWarning: Boolean,
    val insideZone: Boolean,
    val activeZoneName: String?,
    val activeZoneLimitKmh: Int?,
    val traveledMeters: Double,
    val totalMeters: Double,
    val remainingMeters: Double,
    val remainingSeconds: Double,
    val progress: Double,
    val finished: Boolean
)

/** UI / notification 이 공유하는 시뮬레이션 상태 (StateFlow 로 전달). */
data class SimState(
    val running: Boolean = false,
    val finished: Boolean = false,
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val bearingDeg: Double = 0.0,
    val speedKmh: Double = 0.0,
    val limitKmh: Int = 0,
    val cruiseKmh: Double = 0.0,
    val zoneWarning: Boolean = false,
    val insideZone: Boolean = false,
    val activeZoneName: String? = null,
    val activeZoneLimitKmh: Int? = null,
    val progress: Double = 0.0,
    val traveledMeters: Double = 0.0,
    val totalMeters: Double = 0.0,
    val remainingMeters: Double = 0.0,
    val remainingSeconds: Double = 0.0,
    val mockError: String? = null,
    val message: String? = null
)

// ---------------------------------------------------------------------------
// Geo math helpers
// ---------------------------------------------------------------------------

private const val EARTH_RADIUS_METERS = 6371000.0

fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2) * sin(dLat / 2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
    return 2 * EARTH_RADIUS_METERS * Math.asin(sqrt(a).coerceAtMost(1.0))
}

fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    if (lat1 == lat2 && lon1 == lon2) return 0.0
    val phi1 = Math.toRadians(lat1)
    val phi2 = Math.toRadians(lat2)
    val dLambda = Math.toRadians(lon2 - lon1)
    val y = sin(dLambda) * cos(phi2)
    val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
    val deg = Math.toDegrees(atan2(y, x))
    return (deg + 360.0) % 360.0
}

fun formatDuration(seconds: Double): String {
    if (seconds.isNaN() || seconds <= 0.0) return "0초"
    val total = Math.round(seconds).toInt()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return when {
        h > 0 -> "${h}시간 ${m}분"
        m > 0 -> "${m}분 ${s}초"
        else -> "${s}초"
    }
}

// ---------------------------------------------------------------------------
// RoutePath: polyline + cumulative distance sampling / projection
// ---------------------------------------------------------------------------

class RoutePath(rawPoints: List<GeoPoint>) {

    val points: List<GeoPoint>
    private val cumulative: DoubleArray
    val totalMeters: Double

    init {
        val cleaned = ArrayList<GeoPoint>(rawPoints.size)
        for (p in rawPoints) {
            if (cleaned.isEmpty()) {
                cleaned.add(p)
                continue
            }
            val last = cleaned[cleaned.size - 1]
            if (haversineMeters(last.latitude, last.longitude, p.latitude, p.longitude) > 0.01) {
                cleaned.add(p)
            }
        }
        if (cleaned.isEmpty()) cleaned.add(GeoPoint(0.0, 0.0))
        points = cleaned
        cumulative = DoubleArray(points.size)
        var acc = 0.0
        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val cur = points[i]
            acc += haversineMeters(prev.latitude, prev.longitude, cur.latitude, cur.longitude)
            cumulative[i] = acc
        }
        totalMeters = acc
    }

    /** 경로상 거리(distanceMeters) 위치의 좌표와 진행 방위각을 반환한다. */
    fun sample(distanceMeters: Double): PathSample {
        val d = distanceMeters.coerceIn(0.0, totalMeters)
        if (points.size == 1 || totalMeters <= 0.0) {
            val p = points[0]
            return PathSample(p.latitude, p.longitude, 0.0)
        }
        var lo = 0
        var hi = points.size - 1
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (cumulative[mid] <= d) lo = mid else hi = mid
        }
        val a = points[lo]
        val b = points[hi]
        val seg = cumulative[hi] - cumulative[lo]
        val t = if (seg > 0.0) ((d - cumulative[lo]) / seg).coerceIn(0.0, 1.0) else 0.0
        val lat = a.latitude + (b.latitude - a.latitude) * t
        val lon = a.longitude + (b.longitude - a.longitude) * t
        val bearing = bearingDegrees(a.latitude, a.longitude, b.latitude, b.longitude)
        return PathSample(lat, lon, bearing)
    }

    /** 임의의 좌표를 경로선(segment) 위에 투영해 경로 거리(chainage)와 이탈 거리를 계산한다. */
    fun project(lat: Double, lon: Double): RouteProjection {
        if (points.size == 1) {
            val p = points[0]
            return RouteProjection(
                chainageMeters = 0.0,
                offsetMeters = haversineMeters(lat, lon, p.latitude, p.longitude),
                lat = p.latitude,
                lon = p.longitude
            )
        }
        val mPerLat = 111320.0
        val mPerLon = 111320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.01)
        var bestOffset = Double.MAX_VALUE
        var bestChain = 0.0
        var bestLat = points[0].latitude
        var bestLon = points[0].longitude
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val ax = (a.longitude - lon) * mPerLon
            val ay = (a.latitude - lat) * mPerLat
            val bx = (b.longitude - lon) * mPerLon
            val by = (b.latitude - lat) * mPerLat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq <= 1e-9) 0.0 else (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0)
            val px = ax + t * dx
            val py = ay + t * dy
            val offset = hypot(px, py)
            if (offset < bestOffset) {
                bestOffset = offset
                bestChain = cumulative[i] + t * (cumulative[i + 1] - cumulative[i])
                bestLat = a.latitude + t * (b.latitude - a.latitude)
                bestLon = a.longitude + t * (b.longitude - a.longitude)
            }
        }
        return RouteProjection(bestChain, bestOffset, bestLat, bestLon)
    }
}

// ---------------------------------------------------------------------------
// RouteSimulator: time-targeted speed + smooth deceleration inside zones
// ---------------------------------------------------------------------------

class RouteSimulator(
    plan: RoutePlan,
    zones: List<SpeedZone>,
    private val config: SimConfig
) {
    private data class ZoneWindow(
        val zone: SpeedZone,
        val entryMeters: Double,
        val exitMeters: Double,
        val targetMps: Double
    )

    private val path: RoutePath = plan.path
    private val totalMeters: Double = path.totalMeters
    private val targetSeconds: Double = (config.targetMinutes * 60.0).coerceAtLeast(1.0)
    private val capMps: Double = config.baseLimitKmh / 3.6
    private val cruiseMps: Double = minOf(totalMeters / targetSeconds, capMps).coerceAtLeast(1.0)
    val cruiseKmh: Double = cruiseMps * 3.6
    private val decel: Double = config.decelMps2.coerceAtLeast(0.5)
    private val accel: Double = config.accelMps2.coerceAtLeast(0.3)
    private val marginKmh: Double = config.zoneMarginKmh.coerceAtLeast(0.0)
    private val warningLookahead = 250.0
    private val windows: List<ZoneWindow> = buildWindows(zones)

    private var traveledMeters = 0.0
    private var speedMps = cruiseMps
    private var finished = false
    private var lastBearing = path.sample(0.0).bearingDeg

    private fun buildWindows(zones: List<SpeedZone>): List<ZoneWindow> {
        val list = ArrayList<ZoneWindow>()
        for (z in zones) {
            val proj = path.project(z.lat, z.lon)
            if (proj.offsetMeters > z.radiusMeters) continue
            val chordHalf = sqrt(
                (z.radiusMeters * z.radiusMeters - proj.offsetMeters * proj.offsetMeters).coerceAtLeast(0.0)
            )
            val entry = (proj.chainageMeters - chordHalf).coerceIn(0.0, totalMeters)
            val exit = (proj.chainageMeters + chordHalf).coerceIn(0.0, totalMeters)
            val targetMps = maxOf((z.limitKmh - marginKmh) / 3.6, 1.0)
            list.add(ZoneWindow(z, entry, exit, targetMps))
        }
        list.sortBy { it.entryMeters }
        return list
    }

    /** 다음 틱(dtSeconds 경과)의 시뮬레이션 상태를 계산한다. */
    fun advance(dtSeconds: Double): SimTick {
        val dt = dtSeconds.coerceIn(0.01, 3.0)
        if (!finished) {
            var desired = cruiseMps
            for (w in windows) {
                if (w.exitMeters <= traveledMeters) continue
                if (traveledMeters >= w.entryMeters) {
                    if (w.targetMps < desired) desired = w.targetMps
                } else {
                    val dEntry = w.entryMeters - traveledMeters
                    // 감속력(decel)으로 진입 시점에 구간 속도에 맞출 수 있는 현재 최고 속도
                    val vAllowed = sqrt(w.targetMps * w.targetMps + 2.0 * decel * dEntry)
                    if (vAllowed < desired) desired = vAllowed
                }
            }
            // 종점 정지 계획
            val remaining = (totalMeters - traveledMeters).coerceAtLeast(0.0)
            val vEnd = sqrt(2.0 * decel * remaining)
            if (vEnd < desired) desired = vEnd

            speedMps = if (speedMps > desired) maxOf(desired, speedMps - decel * dt)
            else minOf(desired, speedMps + accel * dt)

            traveledMeters = minOf(totalMeters, traveledMeters + speedMps * dt)
            if (totalMeters - traveledMeters <= 0.05) {
                traveledMeters = totalMeters
                speedMps = 0.0
                finished = true
            }
        }

        val sample = path.sample(traveledMeters)
        lastBearing = sample.bearingDeg

        var inside: ZoneWindow? = null
        var approaching: ZoneWindow? = null
        if (!finished) {
            for (w in windows) {
                if (traveledMeters >= w.entryMeters && traveledMeters < w.exitMeters) {
                    if (inside == null || w.zone.limitKmh < inside.zone.limitKmh) inside = w
                } else if (traveledMeters < w.entryMeters && w.entryMeters - traveledMeters <= warningLookahead) {
                    if (approaching == null || w.entryMeters < approaching.entryMeters) approaching = w
                }
            }
        }
        val active = inside ?: approaching
        val limitKmh = active?.zone?.limitKmh ?: config.baseLimitKmh
        val remainingMeters = (totalMeters - traveledMeters).coerceAtLeast(0.0)
        val remainingSeconds = if (!finished && speedMps > 0.3) remainingMeters / speedMps else 0.0
        val progress = if (totalMeters > 0.0) (traveledMeters / totalMeters).coerceIn(0.0, 1.0) else 1.0

        return SimTick(
            lat = sample.lat,
            lon = sample.lon,
            bearingDeg = lastBearing,
            speedMps = speedMps,
            speedKmh = speedMps * 3.6,
            limitKmh = limitKmh,
            cruiseKmh = cruiseKmh,
            zoneWarning = !finished && active != null,
            insideZone = inside != null,
            activeZoneName = active?.zone?.name,
            activeZoneLimitKmh = active?.zone?.limitKmh,
            traveledMeters = traveledMeters,
            totalMeters = totalMeters,
            remainingMeters = remainingMeters,
            remainingSeconds = remainingSeconds,
            progress = progress,
            finished = finished
        )
    }
}

// ---------------------------------------------------------------------------
// RouteEngine: geocoding (Photon -> Nominatim) + OSRM route
// ---------------------------------------------------------------------------

object RouteEngine {

    const val USER_AGENT = "GpsRouteSimAndroid/1.0 (com.example.gpsroutesim; Android)"

    /** Photon(1차) 응답 대기 한도. 공용 Photon 서버가 느려질 때 오래 붙잡지 않고 Nominatim 결과로 넘어간다. */
    private const val PHOTON_TIMEOUT_MS = 4_500L

    /** Nominatim(폴백) 응답 대기 한도. Photon 과 병렬로 요청하므로 전체 지오코딩은 약 6.5초 이내에 끝난다. */
    private const val NOMINATIM_TIMEOUT_MS = 6_500L

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .build()
    }

    private val latLngRegex = Regex("^\\s*(-?\\d{1,3}(?:\\.\\d+)?)\\s*[,;\\s]\\s*(-?\\d{1,3}(?:\\.\\d+)?)\\s*$")

    fun parseLatLng(query: String): Pair<Double, Double>? {
        val m = latLngRegex.find(query.trim()) ?: return null
        val lat = m.groupValues[1].toDoubleOrNull() ?: return null
        val lon = m.groupValues[2].toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return lat to lon
    }

    private fun containsHangul(text: String): Boolean = text.any { ch ->
        ch in '\uAC00'..'\uD7A3' || ch in '\u1100'..'\u11FF' || ch in '\u3130'..'\u318F'
    }

    /**
     * 주소 문자열 -> 좌표. "lat,lng" 직접 입력도 지원한다.
     *
     * Photon 과 Nominatim 을 **병렬**로 요청하고, 각각 짧은 한도(PHOTON_TIMEOUT_MS / NOMINATIM_TIMEOUT_MS)를 둔다.
     * (기존에는 Photon 45초 -> Nominatim 45초 순차 대기여서 한 곳이 느려지면 UI 가 오래 "조회 중..."에 갇혔다.)
     * Photon 결과가 있으면 우선 사용하고, 없거나 실패/시간 초과면 Nominatim 결과를 쓴다.
     */
    suspend fun resolvePlace(query: String, role: String): PlaceResult {
        parseLatLng(query)?.let { (lat, lon) ->
            return PlaceResult(
                label = String.format(Locale.US, "위도 %.5f, 경도 %.5f", lat, lon),
                lat = lat,
                lon = lon,
                source = "coordinate"
            )
        }
        val koreanQuery = containsHangul(query)
        return coroutineScope {
            val photonDeferred = async(Dispatchers.IO) {
                safeGeocode(PHOTON_TIMEOUT_MS) { geocodePhoton(query, koreanQuery) }
            }
            val nominatimDeferred = async(Dispatchers.IO) {
                safeGeocode(NOMINATIM_TIMEOUT_MS) { geocodeNominatim(query, koreanQuery) }
            }
            val photon = photonDeferred.await()
            val nominatim = nominatimDeferred.await()
            val best = photon?.firstOrNull() ?: nominatim?.firstOrNull()
            best ?: throw IOException(
                "${role} 위치를 찾지 못했습니다: \"$query\" (검색 결과 없음 또는 네트워크 응답 지연)"
            )
        }
    }

    /** 예외/시간 초과를 null 로 바꿔 폴백이 계속 진행되게 한다. 바깥 취소는 그대로 전파한다. */
    private suspend fun <T> safeGeocode(timeoutMs: Long, block: suspend () -> T?): T? =
        try {
            withTimeoutOrNull(timeoutMs) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    private suspend fun geocodePhoton(query: String, koreanOnly: Boolean): List<PlaceResult> {
        val url = "https://photon.komoot.io/api/".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("limit", "5")
            .build()
        val body = httpGet(url.toString())
        val features = JSONObject(body).optJSONArray("features") ?: return emptyList()
        val out = ArrayList<PlaceResult>()
        val koreanResults = ArrayList<PlaceResult>()
        for (i in 0 until features.length()) {
            val feature = features.optJSONObject(i) ?: continue
            val coords = feature.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
            if (coords.length() < 2) continue
            val lon = coords.optDouble(0, Double.NaN)
            val lat = coords.optDouble(1, Double.NaN)
            if (lat.isNaN() || lon.isNaN()) continue
            val props = feature.optJSONObject("properties") ?: JSONObject()
            val parts = ArrayList<String>()
            fun addProp(key: String) {
                val v = props.optString(key, "").trim()
                if (v.isNotEmpty()) parts.add(v)
            }
            addProp("name")
            val street = props.optString("street", "").trim()
            val house = props.optString("housenumber", "").trim()
            val streetFull = listOf(street, house).filter { it.isNotEmpty() }.joinToString(" ")
            if (streetFull.isNotEmpty() && parts.none { it == streetFull }) parts.add(streetFull)
            if (props.optString("city", "").isNotBlank()) addProp("city") else addProp("county")
            addProp("state")
            addProp("postcode")
            addProp("country")
            val label = if (parts.isEmpty()) {
                String.format(Locale.US, "%.5f, %.5f", lat, lon)
            } else {
                parts.distinct().joinToString(" ")
            }
            val place = PlaceResult(label, lat, lon, "photon")
            out.add(place)
            if (props.optString("countrycode", "").equals("KR", ignoreCase = true)) koreanResults.add(place)
        }
        // 한글 검색어면 한국 결과를 우선한다(해외 동명 장소로 잘못 라우팅되는 것 방지).
        return if (koreanOnly && koreanResults.isNotEmpty()) koreanResults else out
    }

    private suspend fun geocodeNominatim(query: String, koreanOnly: Boolean): List<PlaceResult> {
        val builder = "https://nominatim.openstreetmap.org/search".toHttpUrl().newBuilder()
            .addQueryParameter("format", "json")
            .addQueryParameter("q", query)
            .addQueryParameter("limit", "5")
            .addQueryParameter("accept-language", "ko")
        if (koreanOnly) builder.addQueryParameter("countrycodes", "kr")
        val url = builder.build()
        val body = httpGet(url.toString(), mapOf("Accept-Language" to "ko"))
        val arr = JSONArray(body)
        val out = ArrayList<PlaceResult>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val lat = item.optString("lat").toDoubleOrNull() ?: continue
            val lon = item.optString("lon").toDoubleOrNull() ?: continue
            val label = item.optString("display_name").ifBlank {
                String.format(Locale.US, "%.5f, %.5f", lat, lon)
            }
            out.add(PlaceResult(label, lat, lon, "nominatim"))
        }
        return out
    }

    /** OSRM driving 경로를 조회해 전체 도로 폴리라인/거리/도로 메타데이터를 만든다. */
    suspend fun fetchRoute(from: PlaceResult, to: PlaceResult): RoutePlan {
        val c1 = String.format(Locale.US, "%.6f,%.6f", from.lon, from.lat)
        val c2 = String.format(Locale.US, "%.6f,%.6f", to.lon, to.lat)
        val url = "https://router.project-osrm.org/route/v1/driving/$c1;$c2" +
            "?overview=full&geometries=geojson&steps=true&annotations=true"
        val body = httpGet(url)
        val root = JSONObject(body)
        val code = root.optString("code")
        if (code != "Ok") throw IOException("경로를 찾지 못했습니다 (OSRM: $code)")
        val routes = root.optJSONArray("routes")
        if (routes == null || routes.length() == 0) throw IOException("경로 결과가 비어 있습니다.")
        val route = routes.getJSONObject(0)
        val coords = route.optJSONObject("geometry")?.optJSONArray("coordinates")
            ?: throw IOException("경로 좌표가 없습니다.")
        if (coords.length() < 2) throw IOException("경로 좌표가 너무 짧습니다.")

        val points = ArrayList<GeoPoint>(coords.length())
        for (i in 0 until coords.length()) {
            val c = coords.getJSONArray(i)
            points.add(GeoPoint(c.getDouble(1), c.getDouble(0)))
        }
        val path = RoutePath(points)
        if (path.totalMeters < 1.0) throw IOException("출발지와 도착지가 너무 가깝습니다.")

        val steps = ArrayList<RouteStepInfo>()
        val rawZones = ArrayList<SpeedZone>()
        val legs = route.optJSONArray("legs")
        if (legs != null) {
            for (li in 0 until legs.length()) {
                val leg = legs.optJSONObject(li) ?: continue
                val st = leg.optJSONArray("steps") ?: continue
                for (si in 0 until st.length()) {
                    val step = st.optJSONObject(si) ?: continue
                    val name = step.optString("name").ifBlank { step.optString("ref") }.ifBlank { "도로" }
                    val dist = step.optDouble("distance", 0.0)
                    val maxSpeed = parseMaxSpeed(step)
                    val maneuver = step.optJSONObject("maneuver")?.optString("type").orEmpty()
                    steps.add(RouteStepInfo(name, dist, maxSpeed?.toInt(), maneuver))
                    if (maxSpeed != null && maxSpeed in 10.0..100.0 && dist >= 40.0) {
                        val geom = step.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
                        if (geom.length() == 0) continue
                        val mid = geom.getJSONArray(geom.length() / 2)
                        val lat = mid.optDouble(1, Double.NaN)
                        val lon = mid.optDouble(0, Double.NaN)
                        if (lat.isNaN() || lon.isNaN()) continue
                        val radius = (dist / 2.0).coerceIn(30.0, 250.0)
                        rawZones.add(
                            SpeedZone(
                                id = "osm-$li-$si",
                                name = "$name (OSM 제한속도)",
                                lat = lat,
                                lon = lon,
                                radiusMeters = radius,
                                limitKmh = maxSpeed.toInt(),
                                kind = ZoneKind.CAMERA,
                                source = "osm"
                            )
                        )
                    }
                }
            }
        }

        // 아주 가까운 동일 제한속도 구간 중복 제거
        val deduped = ArrayList<SpeedZone>()
        for (z in rawZones) {
            val dup = deduped.any {
                it.limitKmh == z.limitKmh && haversineMeters(it.lat, it.lon, z.lat, z.lon) < 150.0
            }
            if (!dup) deduped.add(z)
        }

        return RoutePlan(
            from = from,
            to = to,
            path = path,
            osrmDistanceMeters = route.optDouble("distance", path.totalMeters),
            osrmDurationSeconds = route.optDouble("duration", 0.0),
            steps = steps,
            osmZones = deduped
        )
    }

    private fun parseMaxSpeed(step: JSONObject): Double? {
        if (!step.has("maxspeed") || step.isNull("maxspeed")) return null
        return when (val v = step.opt("maxspeed")) {
            is Number -> v.toDouble()
            is String -> Regex("\\d+(?:\\.\\d+)?").find(v)?.value?.toDoubleOrNull()
            else -> null
        }
    }

    /**
     * 비동기(enqueue) HTTP GET. OkHttp 콜백 기반이라 코루틴 취소/타임아웃 시 call.cancel() 로
     * 실제 소켓 요청까지 즉시 끊긴다(기존 execute() 블로킹은 타임아웃까지 스레드를 붙잡았다).
     */
    private suspend fun httpGet(url: String, extraHeaders: Map<String, String> = emptyMap()): String =
        suspendCancellableCoroutine { cont ->
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
            for ((k, v) in extraHeaders) builder.header(k, v)
            val call = client.newCall(builder.build())
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        try {
                            if (!resp.isSuccessful) {
                                if (cont.isActive) {
                                    cont.resumeWithException(
                                        IOException("HTTP ${resp.code} (${url.substringBefore('?')})")
                                    )
                                }
                            } else {
                                val text = resp.body?.string() ?: throw IOException("빈 응답")
                                if (cont.isActive) {
                                    cont.resume(text)
                                }
                            }
                        } catch (e: Exception) {
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    e as? IOException ?: IOException(e.localizedMessage ?: "응답을 읽지 못했습니다")
                                )
                            }
                        }
                    }
                }
            })
        }
}
