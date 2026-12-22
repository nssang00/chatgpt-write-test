package com.example.gpsroutesim

import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.util.GeoPoint

enum class ZoneKind(val label: String) {
    CAMERA("과속단속"),
    SCHOOL_ZONE("어린이보호구역"),
    AUTO("가상 단속구간"),
    MANUAL("수동 추가")
}

data class SpeedZone(
    val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val radiusMeters: Double,
    val limitKmh: Int,
    val kind: ZoneKind = ZoneKind.CAMERA,
    val source: String = "seed"
)

/**
 * 단속구간 카탈로그.
 * - builtInZones(): 내장 샘플(한국 주요 도로 단속구간/어린이보호구역) 시드 목록
 * - autoZonesAlong(): 경로를 따라 가상의 단속구간을 자동 배치(테스트용)
 * - zonesOnRoute(): 경로 원(반경) 안을 지나는 구간만 필터
 * - parseZoneFile(): CSV/JSON 파일에서 구간 가져오기
 */
object SpeedCameraCatalog {

    fun builtInZones(): List<SpeedZone> = listOf(
        SpeedZone("seed-01", "강남대로 단속구간 (신논현역)", 37.5046, 127.0248, 150.0, 50, ZoneKind.CAMERA, "seed"),
        SpeedZone("seed-02", "테헤란로 단속구간 (역삼역)", 37.5006, 127.0364, 150.0, 50, ZoneKind.CAMERA, "seed"),
        SpeedZone("seed-03", "종로 단속구간 (광화문~종각)", 37.5704, 126.9830, 150.0, 50, ZoneKind.CAMERA, "seed"),
        SpeedZone("seed-04", "세종대로 단속구간 (시청 앞)", 37.5663, 126.9779, 150.0, 50, ZoneKind.CAMERA, "seed"),
        SpeedZone("seed-05", "여의대로 단속구간 (여의도역)", 37.5219, 126.9245, 160.0, 60, ZoneKind.CAMERA, "seed"),
        SpeedZone("seed-06", "올림픽대로 단속구간 (잠실대교 남단)", 37.5160, 127.0920, 200.0, 80, ZoneKind.CAMERA, "seed"),
        SpeedZone("seed-07", "강변북로 단속구간 (성수대교 부근)", 37.5335, 127.0355, 200.0, 80, ZoneKind.CAMERA, "seed"),
        SpeedZone("seed-08", "서울역 앞 단속구간", 37.5547, 126.9707, 150.0, 50, ZoneKind.CAMERA, "seed"),
        SpeedZone("seed-09", "판교역 단속구간 (판교테크노밸리)", 37.3948, 127.1112, 150.0, 50, ZoneKind.CAMERA, "seed"),
        SpeedZone("seed-10", "정자역 어린이보호구역 (분당)", 37.3663, 127.1083, 120.0, 30, ZoneKind.SCHOOL_ZONE, "seed"),
        SpeedZone("seed-11", "해운대로 단속구간 (부산 센텀시티)", 35.1690, 129.1300, 160.0, 60, ZoneKind.CAMERA, "seed"),
        SpeedZone("seed-12", "동성로 어린이보호구역 (대구)", 35.8696, 128.5950, 120.0, 30, ZoneKind.SCHOOL_ZONE, "seed"),
        SpeedZone("seed-13", "중앙로 단속구간 (대전)", 36.3275, 127.4220, 150.0, 50, ZoneKind.CAMERA, "seed"),
        SpeedZone("seed-14", "상무중앙로 단속구간 (광주)", 35.1517, 126.8487, 150.0, 50, ZoneKind.CAMERA, "seed"),
        SpeedZone("seed-15", "컨벤시아대로 단속구간 (인천 송도)", 37.3848, 126.6560, 150.0, 50, ZoneKind.CAMERA, "seed")
    )

    /** 경로 반경 안을 지나는 구간만 남긴다. */
    fun zonesOnRoute(path: RoutePath, zones: List<SpeedZone>): List<SpeedZone> =
        zones.filter { path.project(it.lat, it.lon).offsetMeters <= it.radiusMeters }

    /** 경로를 따라 가상의 단속구간(30/50/60 km/h)을 자동 배치한다. */
    fun autoZonesAlong(path: RoutePath, totalMetersOverride: Double? = null): List<SpeedZone> {
        val totalMeters = totalMetersOverride ?: path.totalMeters
        if (totalMeters < 200.0) return emptyList()
        val count = if (totalMeters < 1500.0) 1 else (totalMeters / 1500.0).toInt().coerceIn(2, 6)
        val limits = intArrayOf(30, 50, 30, 60, 50, 30)
        val out = ArrayList<SpeedZone>()
        for (i in 0 until count) {
            val frac = (i + 0.5) / count
            val chain = (totalMeters * frac).coerceIn(80.0, (totalMeters - 80.0).coerceAtLeast(80.0))
            val s = path.sample(chain)
            val limit = limits[i % limits.size]
            val kind = if (limit == 30) ZoneKind.SCHOOL_ZONE else ZoneKind.AUTO
            val name = if (limit == 30) {
                "가상 어린이보호구역 ${i + 1} (30 km/h)"
            } else {
                "가상 단속구간 ${i + 1} ($limit km/h)"
            }
            val radius = if (totalMeters < 800.0) 45.0 else 130.0
            out.add(
                SpeedZone(
                    id = "auto-${i + 1}",
                    name = name,
                    lat = s.lat,
                    lon = s.lon,
                    radiusMeters = radius,
                    limitKmh = limit,
                    kind = kind,
                    source = "auto"
                )
            )
        }
        return out
    }

    /**
     * CSV 한 줄 형식: name,lat,lon,limitKmh[,radiusMeters]
     * 헤더 줄(숫자가 아닌 2번째 열)은 자동으로 건너뛴다.
     */
    fun parseCsv(text: String): List<SpeedZone> {
        val out = ArrayList<SpeedZone>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val cols = line.split(',', ';', '\t').map { it.trim() }
            if (cols.size < 4) continue
            val lat = cols[1].toDoubleOrNull() ?: continue
            val lon = cols[2].toDoubleOrNull() ?: continue
            val limit = cols[3].toDoubleOrNull()?.toInt()
                ?: cols[3].filter { it.isDigit() }.toIntOrNull()
                ?: continue
            val radius = cols.getOrNull(4)?.toDoubleOrNull() ?: 150.0
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || limit !in 5..150) continue
            out.add(
                SpeedZone(
                    id = "csv-${out.size + 1}",
                    name = cols[0].ifBlank { "가져온 구간 ${out.size + 1}" },
                    lat = lat,
                    lon = lon,
                    radiusMeters = radius.coerceIn(20.0, 2000.0),
                    limitKmh = limit,
                    kind = ZoneKind.MANUAL,
                    source = "csv"
                )
            )
        }
        return out
    }

    /**
     * JSON 배열 형식: [{"name":"...", "lat":37.5, "lon":127.0, "limitKmh":30, "radiusMeters":120}, ...]
     * "zones" 또는 "items" 키를 가진 객체도 허용한다.
     */
    fun parseJson(text: String): List<SpeedZone> {
        val out = ArrayList<SpeedZone>()
        val arr = JSONArray(text)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val lat = o.optDouble("lat", Double.NaN).takeIf { !it.isNaN() }
                ?: o.optString("latitude").toDoubleOrNull() ?: continue
            val lon = o.optDouble("lon", Double.NaN).takeIf { !it.isNaN() }
                ?: o.optDouble("lng", Double.NaN).takeIf { !it.isNaN() }
                ?: o.optString("longitude").toDoubleOrNull() ?: continue
            val limit = o.optInt("limitKmh", 0).takeIf { it > 0 }
                ?: o.optInt("limit", 0).takeIf { it > 0 }
                ?: o.optString("speedLimit").toIntOrNull() ?: continue
            val rawRadius = o.optDouble("radiusMeters", 150.0)
            val radius = if (rawRadius.isNaN()) 150.0 else rawRadius
            val name = o.optString("name").ifBlank { "가져온 구간 ${i + 1}" }
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || limit !in 5..150) continue
            out.add(
                SpeedZone(
                    id = "json-${out.size + 1}",
                    name = name,
                    lat = lat,
                    lon = lon,
                    radiusMeters = radius.coerceIn(20.0, 2000.0),
                    limitKmh = limit,
                    kind = ZoneKind.MANUAL,
                    source = "json"
                )
            )
        }
        return out
    }

    /** 파일 내용을 보고 CSV/JSON 을 자동 판별해 파싱한다. */
    fun parseZoneFile(text: String): List<SpeedZone> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        return if (trimmed.startsWith("[")) {
            parseJson(trimmed)
        } else if (trimmed.startsWith("{")) {
            val obj = JSONObject(trimmed)
            val arr = obj.optJSONArray("zones") ?: obj.optJSONArray("items") ?: return emptyList()
            parseJson(arr.toString())
        } else {
            parseCsv(trimmed)
        }
    }

    /** 경로 좌표 목록에 대한 호환 헬퍼(경로 객체 없이 GeoPoint 리스트만 있을 때). */
    fun filterByRadius(points: List<GeoPoint>, zones: List<SpeedZone>): List<SpeedZone> =
        zonesOnRoute(RoutePath(points), zones)
}
