package io.valdash.loginprobe

import org.json.JSONObject

/** Only canonical field names explicitly identified by the server are reportable.
 * Never copy arbitrary messages, header values, tokens or raw response fields. */
internal object SafeHeaderDiagnostic {
    private val allowed = listOf("Authorization", "X-Riot-Entitlements-JWT",
        "X-Riot-ClientVersion", "X-Riot-ClientPlatform", "User-Agent", "Accept", "Content-Type")
    private val keys = listOf("header", "headerName", "invalidHeader", "invalidHeaders", "missingHeader", "missingHeaders")

    fun namedHeaders(body: String): List<String> {
        val obj = try { JSONObject(body) } catch (_: Exception) { return emptyList() }
        val names = mutableSetOf<String>()
        fun add(value: Any?) {
            if (value is String) allowed.firstOrNull { it.equals(value.trim(), ignoreCase = true) }?.let { names.add(it) }
        }
        fun inspect(o: JSONObject) {
            for (key in keys) {
                add(o.opt(key))
                val array = o.optJSONArray(key) ?: continue
                for (i in 0 until minOf(array.length(), 16)) add(array.opt(i))
            }
        }
        inspect(obj)
        obj.optJSONObject("details")?.let { inspect(it) }
        return allowed.filter { it in names }
    }

    fun publicVersion(value: String): String =
        if (value.length in 1..100 && value.matches(Regex("[A-Za-z0-9._-]+"))) value else "UNAVAILABLE"
}
