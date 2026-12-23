package com.example.valstore

import org.json.JSONArray
import org.json.JSONObject

data class ExtraOffer(val id: String, val category: String, val cost: String, val discount: Int? = null)
data class ExtraSection(val title: String, val remaining: Long?, val offers: List<ExtraOffer>, val included: Boolean)

object StoreExtras {
    private val currency = mapOf("85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741" to "VP",
        "e59aa87c-4cbf-517a-5983-6e81511be9b7" to "RP", "85ca954a-41f2-ce94-9b45-8ca3dd39a00d" to "KC")
    private fun JSONArray?.objects() = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    private fun JSONObject?.price(): String {
        if (this == null) return "가격 미제공"
        return keys().asSequence().mapNotNull { key ->
            opt(key).let { it as? Number }?.let { "${it.toLong()} ${currency[key.lowercase()] ?: "통화(${key.take(8)})"}" }
        }.joinToString(" + ").ifBlank { "가격 미제공" }
    }
    private fun JSONObject.remaining(key: String): Long? = if (has(key) && !isNull(key)) optLong(key).takeIf { it >= 0 } else null
    fun parse(json: JSONObject): List<ExtraSection> {
        val bundle = json.optJSONObject("FeaturedBundle")
        val bundles = bundle?.optJSONArray("Bundles").objects().ifEmpty { listOfNotNull(bundle?.optJSONObject("Bundle")) }
        val featured = ExtraSection("추천 번들", bundle?.remaining("BundleRemainingDurationInSeconds"),
            bundles.mapNotNull { b -> b.optString("DataAssetID").takeIf(String::isNotBlank)?.let {
                ExtraOffer(it, "번들", (b.optJSONObject("TotalDiscountedCost") ?: b.optJSONObject("TotalBaseCost")).price(),
                    b.optInt("TotalDiscountPercent").takeIf { n -> n > 0 })
            } }.distinctBy { it.id }, bundle != null)
        fun section(key: String, title: String, array: String, time: String, night: Boolean): ExtraSection {
            val panel = json.optJSONObject(key)
            val entries = panel?.optJSONArray(array).objects().flatMap { wrapper ->
                val offer = wrapper.optJSONObject("Offer") ?: return@flatMap emptyList()
                val cost = (if (night) wrapper.optJSONObject("DiscountCosts") else offer.optJSONObject("Cost")).price()
                offer.optJSONArray("Rewards").objects().mapNotNull { reward ->
                    val id = reward.optString("ItemID").takeIf(String::isNotBlank) ?: return@mapNotNull null
                    val category = OwnedCategory.entries.firstOrNull { it.type == reward.optString("ItemTypeID") }?.label ?: if (night) "스킨" else "기타"
                    ExtraOffer(id, category, cost, if (night) wrapper.optInt("DiscountPercent").takeIf { it > 0 } else null)
                }
            }
            return ExtraSection(title, panel?.remaining(time), entries, panel != null)
        }
        return listOf(featured, section("BonusStore", "야시장", "BonusStoreOffers", "BonusStoreRemainingDurationInSeconds", true),
            section("AccessoryStore", "액세서리 상점", "AccessoryStoreOffers", "AccessoryStoreRemainingDurationInSeconds", false))
    }
}

enum class OwnedCategory(val label: String, val type: String, val catalog: String) {
    SKIN("스킨", "e7c63390-eda7-46e0-bb7a-a6abdacd2433", "스킨"),
    CARD("카드", "3f296c07-64c3-494c-923b-fe692a4fa1bd", "카드"),
    SPRAY("스프레이", "d5f120f8-ff8c-4aac-92ea-f2b5acbe9475", "스프레이"),
    BUDDY("장식", "dd3bf334-87f3-40bd-b043-682a57a8dc3a", "장식"),
    TITLE("칭호", "de7caa6b-adf7-4588-bbd1-143831e786c6", "칭호"),
    CHROMA("크로마", "3ad1b2b2-acdb-4524-852f-954a76ddae0a", "스킨")
}
