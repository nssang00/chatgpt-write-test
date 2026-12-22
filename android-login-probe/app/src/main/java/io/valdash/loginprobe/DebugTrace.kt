package io.valdash.loginprobe

import okhttp3.HttpUrl
import okhttp3.Request
import org.json.JSONObject
import java.time.Instant
import java.util.Base64
import java.util.Locale

/** Bounded, session-local trace. Only fixed metadata and allowlisted observations may enter it. */
internal class DebugTrace {
    private val lines = ArrayList<String>()
    private var start = System.nanoTime()
    private var omitted = 0

    @Synchronized fun reset() {
        lines.clear()
        omitted = 0
        start = System.nanoTime()
        record("VAL_DASH_VERSION=1.4.2 TRACE_START_UTC=" + Instant.now())
    }

    @Synchronized fun record(safe: String) {
        if (lines.size >= 400) { omitted++; return }
        val elapsed = (System.nanoTime() - start) / 1_000_000L
        lines.add("+" + elapsed + "ms " + safe.replace('\r', ' ').replace('\n', ' ').take(1200))
    }

    @Synchronized fun snapshot(): String = lines.joinToString("\n", postfix = "\nOMITTED_EVENTS=$omitted\n")

    fun authPage(host: String?) {
        // Never log callback URLs, fragments, queries, WebView contents or credentials.
        val safeHost = if (host in authHosts) host else "OTHER_HOST_REDACTED"
        record("WEBVIEW_MAIN_FRAME host=$safeHost")
    }

    fun request(request: Request) {
        val known = headerNames.filter { request.header(it) != null }
        val fields = mutableListOf(
            "HTTP_REQUEST " + route(request.url),
            "method=" + (if (request.method in setOf("GET", "POST")) request.method else "OTHER"),
            "headers=" + known.joinToString(","),
            "other_header_count=" + (request.headers.names().size - known.size).coerceAtLeast(0)
        )
        val authorization = request.header("Authorization")
        if (authorization != null) fields.add("authorization_format=" +
            if (authorization.startsWith("Bearer ")) tokenFormat(authorization.removePrefix("Bearer ")) else "OTHER_SCHEME")
        request.header("X-Riot-Entitlements-JWT")?.let { fields.add("entitlement_format=" + tokenFormat(it)) }
        request.header("X-Riot-ClientVersion")?.let { fields.add("public_client_version=" + safeVersion(it)) }
        request.header("User-Agent")?.let {
            fields.add("own_user_agent=" + if (it == "VAL-DASH/1.4.2 (Android)") it else "OTHER_REDACTED")
        }
        request.header("Content-Type")?.let { fields.add("content_type=" + if (it == "application/json") "application/json" else if (it.startsWith("application/json;")) "JSON_WITH_PARAMETERS" else "OTHER") }
        request.header("Content-Length")?.let { fields.add("content_length=" + (it.toLongOrNull()?.takeIf { n -> n >= 0 } ?: "UNKNOWN")) }
        request.header("X-Riot-ClientPlatform")?.let { encoded ->
            val obj = try {
                if (encoded.length > 1024) null else JSONObject(String(Base64.getDecoder().decode(encoded), Charsets.UTF_8))
            } catch (_: Exception) { null }
            fields.add("platform_base64_json=" + if (obj == null) "INVALID" else "VALID")
            if (obj != null) {
                fields.add("platform_type=" + if (obj.optString("platformType") == "MOBILE") "MOBILE" else "OTHER_REDACTED")
                fields.add("platform_os=" + if (obj.optString("platformOS") == "Android") "Android" else "OTHER_REDACTED")
                fields.add("platform_os_version=" + safeOs(obj.optString("platformOSVersion")))
                fields.add("platform_chipset=" + if (obj.optString("platformChipset") == "Unknown") "Unknown" else "OTHER_REDACTED")
            }
        }
        record(fields.joinToString(" "))
    }

    fun response(url: HttpUrl, status: Int, protocol: String, tls: String?, elapsedMs: Long, chars: Int, truncated: Boolean) {
        val safeProtocol = protocol.takeIf { it in setOf("http/1.0","http/1.1","h2","h2_prior_knowledge","h3","quic","spdy/3.1") } ?: "OTHER"
        val safeTls = tls?.takeIf { it in setOf("TLS_1_3","TLS_1_2","TLS_1_1","TLS_1_0","SSL_3_0") } ?: "NOT_OBSERVED"
        record("HTTP_RESPONSE " + route(url) + " status=$status protocol=$safeProtocol tls=$safeTls elapsed_ms=$elapsedMs body_chars=$chars truncated=$truncated")
    }

    fun json(url: HttpUrl, obj: JSONObject) {
        val known = jsonKeys.filter { obj.has(it) }.map { it + ":" + type(obj.opt(it)) }
        record("JSON_STRUCTURE " + route(url) + " fields=" + known.joinToString(",") +
            " other_field_count=" + (obj.length() - known.size).coerceAtLeast(0))
    }

    fun error(url: HttpUrl, body: String, truncated: Boolean) {
        val observation = SafeHeaderDiagnostic.inspect(body, truncated)
        record("ERROR_SHAPE " + route(url) + " shape=" + observation.shape +
            " named_headers=" + observation.names.joinToString(",") + " message_field=" + observation.messagePresent)
        if (truncated) return
        val obj = try { JSONObject(body) } catch (_: Exception) { return }
        json(url, obj)
        for (key in listOf("message", "error_description", "errorCode", "code")) {
            if (!obj.has(key)) continue
            val value = obj.opt(key)
            record("ERROR_FIELD " + key + " type=" + type(value) + " text=" +
                if (value is String) safeMessage(value) else "NON_STRING_REDACTED")
        }
        obj.optJSONObject("details")?.let { details ->
            val known = jsonKeys.filter { details.has(it) }.map { it + ":" + type(details.opt(it)) }
            record("ERROR_DETAILS fields=" + known.joinToString(",") + " other_field_count=" + (details.length() - known.size).coerceAtLeast(0))
        }
    }

    fun failure(stage: String, error: Throwable) {
        // Exception messages and cause text may contain URLs or credentials; never export them.
        val frames = error.stackTrace.filter { it.className.startsWith("io.valdash.loginprobe.") }.take(10)
        record("EXCEPTION stage=$stage type=" + error.javaClass.simpleName)
        frames.forEach { record("FRAME " + it.className + "." + it.methodName + ":" + it.lineNumber) }
    }

    companion object {
        private val authHosts = setOf("auth.riotgames.com", "authenticate.riotgames.com", "playvalorant.com", "api.hcaptcha.com", "hcaptcha.com")
        private val storeHosts = setOf("pd.kr.a.pvp.net","pd.ap.a.pvp.net","pd.na.a.pvp.net","pd.eu.a.pvp.net")
        private val headerNames = listOf("Accept","Authorization","X-Riot-Entitlements-JWT","X-Riot-ClientVersion","X-Riot-ClientPlatform","User-Agent","Content-Type","Content-Length","Host","Connection","Accept-Encoding")
        private val jsonKeys = listOf("errorCode","code","message","error_description","details","header","headerName","invalidHeader","invalidHeaders","missingHeader","missingHeaders","sub","acct","region","entitlements_token","data","SkinsPanelLayout","status","error","errors")
        private val vocabulary = (
            "invalid headers header provided missing required malformed unsupported unknown incorrect expected received request response " +
            "client platform version operating system os user agent authorization bearer token entitlement entitlements jwt access denied unauthorized " +
            "forbidden expired signature authentication failed failure error bad not found allowed accepted supported valid must be is are was were " +
            "the a an and or for of in with to from on at by has have no cannot could check please value values format mismatch rejected " +
            "invalid_headers invalid_request unauthorized_client access_denied invalid_token insufficient_scope content type accept account scope " +
            "permission permissions service unavailable internal server method post get json mobile android pc windows x-riot-clientplatform " +
            "x-riot-clientversion x-riot-entitlements-jwt user-agent content-type content-length"
        ).split(" ").associateBy { it.lowercase(Locale.ROOT) }

        fun safeMessage(raw: String): String {
            // Export only canonical vocabulary; arbitrary words, IDs, URLs and credential values
            // are never copied. This is a lossy representation, not raw server text.
            val parts = raw.take(2048).split(Regex("\\s+")).filter { it.isNotEmpty() }.take(120)
            return parts.joinToString(" ") { part ->
                val key = part.trim { it in ".,:;!?()[]\"'" }.lowercase(Locale.ROOT)
                vocabulary[key] ?: "[REDACTED]"
            }.ifBlank { "EMPTY" }
        }

        fun tokenFormat(value: String): String {
            if (value.isBlank()) return "EMPTY"
            val parts = value.split('.')
            return if (parts.size == 3 && parts.all { it.isNotEmpty() && it.all { c -> c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_' } })
                "JWT_LIKE" else "OPAQUE_OR_OTHER"
        }

        fun safeVersion(value: String): String = value.takeIf {
            it.matches(Regex("release-[0-9]{1,3}\\.[0-9]{1,3}-shipping-[0-9]{1,5}-[0-9]{1,12}"))
        } ?: "OTHER_REDACTED"
        fun safeOs(value: String): String = value.takeIf { it.matches(Regex("[0-9]{1,2}(\\.[0-9]{1,2}){0,3}")) } ?: "OTHER_REDACTED"

        fun route(url: HttpUrl): String = when {
            url.host in storeHosts && url.encodedPath.startsWith("/store/v3/storefront/") -> url.host + "/store/v3/storefront/[ACCOUNT_REDACTED]"
            url.host == "auth.riotgames.com" && url.encodedPath == "/userinfo" -> "auth.riotgames.com/userinfo"
            url.host == "entitlements.auth.riotgames.com" && url.encodedPath == "/api/token/v1" -> "entitlements.auth.riotgames.com/api/token/v1"
            url.host == "valorant-api.com" && url.encodedPath == "/v1/version" -> "valorant-api.com/v1/version"
            url.host == "valorant-api.com" && url.encodedPath.startsWith("/v1/weapons/skinlevels/") -> "valorant-api.com/v1/weapons/skinlevels/[ID_REDACTED]"
            else -> "OTHER_ENDPOINT_REDACTED"
        }

        private fun type(value: Any?): String = when (value) {
            null, JSONObject.NULL -> "NULL"
            is String -> "STRING"
            is JSONObject -> "OBJECT"
            is org.json.JSONArray -> "ARRAY"
            is Number -> "NUMBER"
            is Boolean -> "BOOLEAN"
            else -> "OTHER"
        }
    }
}
