package com.example.valstore

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

data class PreferenceField(val name: String, val label: String, val value: String, val group: String)
data class PreferenceReport(val http: Int?, val format: String, val fields: List<PreferenceField> = emptyList(), val detail: String? = null)

object GamePreferences {
    private const val LIMIT = 1024 * 1024
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    /** Only the signed-in player's settings; this endpoint is read-only. No tokens or raw payload are saved. */
    fun fetch(session: RiotSession): PreferenceReport {
        val request = Request.Builder()
            .url("https://playerpreferences.riotgames.com/playerPref/v3/getPreference/Ares.PlayerSettings")
            .header("Authorization", "Bearer ${session.accessToken}")
            .header("X-Riot-Entitlements-JWT", session.entitlementsToken)
            .header("X-Riot-ClientPlatform", RiotStoreApi.CLIENT_PLATFORM_BASE64)
            .header("X-Riot-ClientVersion", session.clientVersion)
            .header("Accept", "application/json").header("Content-Type", "application/json")
            .header("User-Agent", RiotStoreApi.DESKTOP_USER_AGENT).get().build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val message = when (response.code) {
                        401 -> "인증이 만료되었거나 해당 서비스에서 토큰을 허용하지 않습니다."
                        403 -> "이 계정 또는 토큰에 조회 권한이 없습니다."
                        404 -> "설정 서비스 경로 또는 저장된 설정을 찾을 수 없습니다."
                        429 -> "요청 제한에 도달했습니다. 나중에 다시 시도하세요."
                        else -> "설정 서비스 조회 실패"
                    }
                    return@use PreferenceReport(response.code, "미확인", detail = message)
                }
                val body = response.body ?: return@use PreferenceReport(response.code, "빈 응답", detail = "서버 응답 본문 없음")
                try { parse(readLimited(body.byteStream()), response.code) }
                catch (_: Exception) { PreferenceReport(response.code, "해석 실패", detail = "응답을 안전하게 읽을 수 없습니다.") }
            }
        } catch (_: Exception) { PreferenceReport(null, "연결 실패", detail = "네트워크 또는 TLS 연결 오류") }
    }

    private fun readLimited(input: InputStream): String = input.use {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = it.read(buffer)
            if (count < 0) break
            require(out.size() + count <= LIMIT)
            out.write(buffer, 0, count)
        }
        out.toString(Charsets.UTF_8.name())
    }

    fun parse(raw: String, http: Int = 200): PreferenceReport {
        return try {
            val envelope = JSONObject(raw)
            val payload = envelope.opt("data")
            val format: String
            val root: Any
            when (payload) {
                is JSONObject, is JSONArray -> { format = "JSON"; root = payload }
                is String -> {
                    require(payload.length <= LIMIT)
                    if (payload.trimStart().startsWith("{") || payload.trimStart().startsWith("[")) {
                        format = "JSON 문자열"; root = JSONTokener(payload).nextValue()
                    } else {
                        format = "Base64 + raw DEFLATE"
                        val compressed = Base64.getDecoder().decode(payload)
                        val inflater = Inflater(true)
                        val decoded = try { readLimited(InflaterInputStream(ByteArrayInputStream(compressed), inflater)) } finally { inflater.end() }
                        root = JSONTokener(decoded).nextValue()
                    }
                }
                else -> return PreferenceReport(http, "data 없음", detail = "응답에서 저장된 설정 데이터가 확인되지 않았습니다.")
            }
            require(root is JSONObject || root is JSONArray)
            val fields = extract(root)
            PreferenceReport(http, format, fields, if (fields.isEmpty()) "설정 응답은 수신했지만 확인 가능한 마우스·조준점 필드가 없습니다." else null)
        } catch (_: Exception) {
            PreferenceReport(http, "해석 실패", detail = "응답 형식이 현재 파서와 일치하지 않습니다.")
        }
    }

    private fun normalized(value: String) = value.substringAfterLast("::").lowercase().filter(Char::isLetterOrDigit)
    private fun label(name: String): String = when (normalized(name)) {
        "mousesensitivity", "aimsensitivity", "sensitivity", "mousesensitivityaim" -> "감도: 조준"
        "scopedsensitivitymultiplier", "mousescopedsensitivitymultiplier", "scopedsensitivity", "mousesensitivityscoped" -> "조준경 감도 배율"
        "adssensitivitymultiplier", "mousesensitivityads", "mousesensitivityadsmultiplier", "adssensitivity" -> "정조준 사격 감도 배율"
        "innerlineopacity", "innerlinesopacity" -> "안쪽 선 투명도"
        "innerlinethickness", "innerlinesthickness" -> "안쪽 선 두께"
        "innerlineoffset", "innerlinesoffset" -> "안쪽 선 편차"
        "innerlinelength", "innerlineslength" -> "안쪽 선 길이"
        "outerlineopacity", "outerlinesopacity" -> "바깥쪽 선 투명도"
        "outerlinethickness", "outerlinesthickness" -> "바깥쪽 선 두께"
        "outerlineoffset", "outerlinesoffset" -> "바깥쪽 선 편차"
        "outerlinelength", "outerlineslength" -> "바깥쪽 선 길이"
        else -> name.substringAfterLast("::")
    }
    private fun extract(root: Any): List<PreferenceField> {
        val result = mutableListOf<PreferenceField>()
        fun add(name: String, value: Any?, crosshair: Boolean, scope: String) {
            if (result.size >= 250 || name.length !in 1..100 || !name.matches(Regex("[A-Za-z0-9_:. -]+"))) return
            val normalized = normalized(name)
            val mouse = normalized.contains("sensitivity") && !normalized.contains("controller")
            val cross = crosshair || normalized.contains("crosshair") ||
                normalized.contains("innerline") || normalized.contains("outerline")
            if (!mouse && !cross) return
            val safe = when(value) {
                is Number -> value.toDouble().takeIf { it.isFinite() && kotlin.math.abs(it) <= 1000000 }?.let { value.toString() }
                is Boolean -> value.toString()
                is String -> value.takeIf { it.length <= 32 && (it.toDoubleOrNull()?.let { n -> n.isFinite() && kotlin.math.abs(n) <= 1000000 } == true || it == "true" || it == "false" || it.matches(Regex("#[0-9A-Fa-f]{6,8}"))) }
                else -> null
            } ?: return
            result.add(PreferenceField(scope + name, label(name), safe, if (cross) "조준점" else "마우스"))
        }
        fun walk(node: Any?, context: Boolean, depth: Int, scope: String) {
            if (depth > 24 || result.size >= 250) return
            when (node) {
                is JSONObject -> {
                    val named = listOf("name","Name","settingName","SettingName","key","Key").firstNotNullOfOrNull { k -> node.optString(k).takeIf { it.isNotBlank() } }
                    val valueKey = listOf("value","Value","settingValue","SettingValue").firstOrNull(node::has)
                    if (named != null && valueKey != null) add(named, node.opt(valueKey), context, scope)
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val child = node.opt(key)
                        val cross = context || normalized(key).contains("crosshair")
                        if (child is JSONObject || child is JSONArray) walk(child, cross, depth + 1, scope)
                        else add(key, child, cross, scope)
                    }
                }
                is JSONArray -> for (i in 0 until minOf(node.length(), 5000)) walk(node.opt(i), context, depth + 1, if (context) "프로필 ${i+1} · " else scope)
            }
        }
        walk(root, false, 0, "")
        return result.distinctBy { Triple(it.name, it.value, it.group) }
    }
}
