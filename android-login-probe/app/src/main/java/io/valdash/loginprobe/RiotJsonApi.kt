package io.valdash.loginprobe

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.Base64

/** Existing experimental API boundaries. No client identity substitution. */
internal class RiotJsonApi(private val debug: DebugTrace? = null, private val androidRelease: () -> String) {
    private val storeHosts = setOf(
        "pd.kr.a.pvp.net", "pd.ap.a.pvp.net", "pd.na.a.pvp.net", "pd.eu.a.pvp.net"
    )
    private val allowedHosts = storeHosts + setOf(
        "auth.riotgames.com", "entitlements.auth.riotgames.com", "valorant-api.com"
    )
    private val transport = JsonHttpTransport(debug) { url ->
        url.isHttps && url.port == 443 && url.host in allowedHosts &&
            url.username.isEmpty() && url.password.isEmpty()
    }

    private fun validHeaderValue(value: String?): Boolean =
        !value.isNullOrBlank() && value.all { it.code in 33..126 }

    fun getJson(
        endpoint: String, method: String = "GET",
        token: String? = null, entitlement: String? = null,
        version: String? = null
    ): JSONObject {
        val url = endpoint.toHttpUrlOrNull() ?: throw StoreFailure("INVALID_URL")
        if (!url.isHttps) throw StoreFailure("HTTPS_REQUIRED")
        val headers = requestHeaders(url.host, token, entitlement, version)
        val response = transport.exchange(endpoint, method, headers)
        if (response.status !in 200..299) {
            debug?.error(url, response.body, response.truncated)
            val code = try {
                val obj = JSONObject(response.body)
                obj.optString("errorCode").ifBlank { obj.optString("code") }
                    .takeIf { it.matches(Regex("^[A-Z][A-Z0-9_]{2,48}$")) }
            } catch (_: Exception) { null }
            val observation = SafeHeaderDiagnostic.inspect(response.body, response.truncated)
            throw StoreFailure("HTTP_ERROR" + (code?.let { "/" + it } ?: ""), response.status,
                if (code == "INVALID_HEADERS") observation.names else emptyList(),
                observation.shape, observation.messagePresent)
        }
        return JSONObject(response.body).also { debug?.json(url, it) }
    }

    /** Pure request header construction, tested with synthetic credentials only. */
    internal fun requestHeaders(host: String, token: String?, entitlement: String?, version: String?): Map<String, String> {
        if (host !in allowedHosts) throw StoreFailure("UNEXPECTED_HOST")
        if (host == "valorant-api.com" && (token != null || entitlement != null || version != null))
            throw StoreFailure("PUBLIC_HOST_AUTH_FORBIDDEN")
        if (token != null && !validHeaderValue(token)) throw StoreFailure("LOCAL_AUTH_HEADER_INVALID")
        if (entitlement != null && !validHeaderValue(entitlement)) throw StoreFailure("LOCAL_ENTITLEMENTS_HEADER_INVALID")
        if (version != null && !validHeaderValue(version)) throw StoreFailure("LOCAL_CLIENT_VERSION_INVALID")
        val headers = linkedMapOf("Accept" to "application/json")
        if (token != null) headers["Authorization"] = "Bearer " + token
        if (entitlement != null) headers["X-Riot-Entitlements-JWT"] = entitlement
        if (version != null) headers["X-Riot-ClientVersion"] = version
        if (host in storeHosts) {
            if (token == null || entitlement == null || version == null)
                throw StoreFailure("LOCAL_REQUIRED_HEADER_MISSING")
            val info = JSONObject()
                .put("platformType", "MOBILE")
                .put("platformOS", "Android")
                .put("platformOSVersion", androidRelease())
                .put("platformChipset", "Unknown")
            val encoded = Base64.getEncoder().encodeToString(info.toString().toByteArray(Charsets.UTF_8))
            val decoded = JSONObject(String(Base64.getDecoder().decode(encoded), Charsets.UTF_8))
            if (decoded.optString("platformType") != "MOBILE" ||
                decoded.optString("platformOS") != "Android" ||
                decoded.optString("platformOSVersion").isBlank())
                throw StoreFailure("LOCAL_PLATFORM_HEADER_INVALID")
            headers["X-Riot-ClientPlatform"] = encoded
            headers["User-Agent"] = "VAL-DASH/1.3.5 (Android)"
        }
        return headers
    }

    fun storefront(shard: String, account: String, token: String, entitlement: String, version: String): JSONObject {
        // Same endpoint and request as v1.3.4; no alternate client or fallback.
        return getJson("https://pd." + shard + ".a.pvp.net/store/v3/storefront/" + account,
            method = "POST", token = token, entitlement = entitlement, version = version)
    }
}
