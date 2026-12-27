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

    internal class Observation(val shape: String, val names: List<String>, val messagePresent: Boolean)

    fun inspect(body: String, truncated: Boolean): Observation {
        if (truncated) return Observation("TRUNCATED", emptyList(), false)
        if (body.isBlank()) return Observation("EMPTY", emptyList(), false)
        val obj = try { JSONObject(body) } catch (_: Exception) {
            return Observation("UNPARSEABLE_OBJECT", emptyList(), false)
        }
        val names = namedHeaders(body)
        val explicitFields = keys.any { obj.has(it) } ||
            (obj.optJSONObject("details")?.let { details -> keys.any { details.has(it) } } ?: false)
        val shape = when {
            names.isNotEmpty() -> "CANONICAL_NAMES_FOUND"
            explicitFields -> "FIELDS_WITHOUT_CANONICAL_NAMES"
            obj.has("details") -> "DETAILS_WITHOUT_RECOGNIZED_NAMES"
            else -> "NO_RECOGNIZED_HEADER_FIELDS"
        }
        return Observation(shape, names, obj.has("message") || obj.has("error_description"))
    }

    fun publicVersion(value: String): String =
        if (value.length in 1..100 && value.matches(Regex("[A-Za-z0-9._-]+"))) value else "UNAVAILABLE"
}
