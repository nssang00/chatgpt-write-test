package io.valdash.loginprobe

/** Optional unverified userinfo metadata; never used to authorize or reroute. */
internal object RouteObservation {
    private val known = setOf("kr", "ap", "na", "eu", "br", "latam", "oce", "jp", "tr", "sea", "pbe")
    fun safeRegion(value: String?): String? {
        val normalized = value?.lowercase(java.util.Locale.ROOT)
        return normalized?.takeIf { it in known }
    }
}
