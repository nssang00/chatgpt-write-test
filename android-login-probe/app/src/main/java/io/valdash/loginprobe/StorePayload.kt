package io.valdash.loginprobe

import org.json.JSONObject
import java.util.Locale

internal data class ParsedOffer(val skinId: String, val vp: Int?, val originalVp: Int? = null, val discount: Int? = null)
internal object StorePayload {
    private const val VP = "85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741"
    private fun id(s: String): String? = s.lowercase(Locale.ROOT).takeIf {
        it.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
    }
    private fun skin(o: JSONObject): String? =
        o.optJSONArray("Rewards")?.optJSONObject(0)?.optString("ItemID")?.let { id(it) }
            ?: id(o.optString("OfferID"))
    private fun price(o: JSONObject?, key: String): Int? =
        o?.optJSONObject(key)?.optInt(VP, -1)?.takeIf { it >= 0 }
    fun daily(layout: JSONObject): List<ParsedOffer> {
        val offers = linkedMapOf<String, ParsedOffer>()
        val detailed = layout.optJSONArray("SingleItemStoreOffers")
        val represented = mutableSetOf<String>()
        if (detailed != null) for (i in 0 until detailed.length()) {
            val o = detailed.optJSONObject(i) ?: continue
            val sid = skin(o) ?: continue
            id(o.optString("OfferID"))?.let { represented.add(it) }
            offers[sid] = ParsedOffer(sid, price(o, "Cost"))
        }
        val ids = layout.optJSONArray("SingleItemOffers")
        if (ids != null) for (i in 0 until ids.length()) {
            val sid = id(ids.optString(i)) ?: continue
            if (sid !in represented) offers.putIfAbsent(sid, ParsedOffer(sid, null))
        }
        return offers.values.toList()
    }
    fun nightMarket(store: JSONObject): List<ParsedOffer> {
        val list = store.optJSONObject("BonusStore")?.optJSONArray("BonusStoreOffers") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val entry = list.optJSONObject(i) ?: return@mapNotNull null
            val offer = entry.optJSONObject("Offer") ?: return@mapNotNull null
            val sid = skin(offer) ?: return@mapNotNull null
            ParsedOffer(sid, price(entry, "DiscountCosts"), price(offer, "Cost"),
                entry.optInt("DiscountPercent", -1).takeIf { it in 0..100 })
        }
    }
}
