package com.example.valstore

import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class Preview(val name: String, val image: String, val video: String, val id: String = "")
data class CatalogItem(
    val id: String, val name: String, val category: String, val image: String,
    val weapon: String = "", val tier: String = "", val tierColor: String = "",
    val variants: List<Preview> = emptyList(), val levelIds: List<String> = emptyList(),
    val weaponId: String = ""
)
object PublicCatalog {
    val categories = linkedMapOf("스킨" to "weapons", "번들" to "bundles", "카드" to "playercards",
        "스프레이" to "sprays", "장식" to "buddies", "칭호" to "titles")
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val cache = mutableMapOf<String, Pair<Long, List<CatalogItem>>>()
    fun media(raw: String): String {
        val u = Uri.parse(raw)
        return raw.takeIf { u.scheme == "https" && u.host == "media.valorant-api.com" && u.userInfo == null }.orEmpty()
    }
    private fun JSONObject.image(vararg keys: String) = keys.firstNotNullOfOrNull {
        media(optString(it)).takeIf(String::isNotEmpty)
    }.orEmpty()
    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else
        (0 until length()).mapNotNull { optJSONObject(it) }
    private fun get(path: String): List<JSONObject> {
        val request = Request.Builder().url("https://valorant-api.com/v1/$path?language=ko-KR")
            .header("Accept", "application/json").build()
        return client.newCall(request).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            JSONObject(r.body?.string().orEmpty()).getJSONArray("data").objects()
        }
    }
    @Synchronized fun load(category: String, refresh: Boolean = false): List<CatalogItem> {
        val now = System.currentTimeMillis()
        cache[category]?.let { if (!refresh && now - it.first in 0..3_600_000L) return it.second }
        val path = categories[category] ?: error("지원하지 않는 분류")
        val result = if (category == "스킨") {
            val tiers = runCatching { get("contenttiers").associateBy { it.optString("uuid") } }.getOrDefault(emptyMap())
            get(path).flatMap { gun ->
                gun.optJSONArray("skins").objects().map { skin ->
                    val tier = tiers[skin.optString("contentTierUuid")]
                    val chromas = skin.optJSONArray("chromas").objects()
                    val levels = skin.optJSONArray("levels").objects()
                    val variants = chromas.map { Preview("크로마 · " + it.optString("displayName"),
                        it.image("fullRender", "displayIcon", "swatch"), media(it.optString("streamedVideo")), it.optString("uuid")) } +
                        levels.map { Preview("레벨 · " + it.optString("displayName"),
                            it.image("displayIcon"), media(it.optString("streamedVideo")), it.optString("uuid")) }
                    CatalogItem(skin.optString("uuid"), skin.optString("displayName"), category,
                        skin.image("displayIcon").ifBlank { chromas.firstOrNull()?.image("fullRender", "displayIcon").orEmpty() },
                        gun.optString("displayName"), tier?.optString("displayName").orEmpty(),
                        tier?.optString("highlightColor").orEmpty(), variants,
                        levels.map { it.optString("uuid") }, gun.optString("uuid"))
                }
            }
        } else get(path).map { item ->
            CatalogItem(item.optString("uuid"), item.optString("displayName"), category,
                item.image("displayIcon", "displayIcon2", "wideArt", "largeArt", "fullTransparentIcon"),
                levelIds = item.optJSONArray("levels").objects().map { it.optString("uuid") })
        }
        return result.filter { it.id.isNotBlank() && it.name.isNotBlank() }.distinctBy { it.id }
            .sortedBy { it.name }.also { cache[category] = now to it }
    }
}
