package io.valdash.loginprobe

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StorePayloadTest {
    @Test fun rewardIdIsUsedInsteadOfOfferId() {
        val skin = "11111111-1111-1111-1111-111111111111"
        val offer = "22222222-2222-2222-2222-222222222222"
        val obj = JSONObject("""{"SingleItemOffers":["$offer"],"SingleItemStoreOffers":[{"OfferID":"$offer","Rewards":[{"ItemID":"$skin"}],"Cost":{"85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741":1775}}]}""")
        assertEquals(listOf(ParsedOffer(skin, 1775)), StorePayload.daily(obj))
    }
    @Test fun nightMarketUsesDiscountedPrice() {
        val skin = "11111111-1111-1111-1111-111111111111"
        val obj = JSONObject("""{"BonusStore":{"BonusStoreOffers":[{"Offer":{"Rewards":[{"ItemID":"$skin"}],"Cost":{"85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741":1000}},"DiscountPercent":20,"DiscountCosts":{"85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741":800}}]}}""")
        assertEquals(listOf(ParsedOffer(skin, 800, 1000, 20)), StorePayload.nightMarket(obj))
        assertTrue(StorePayload.nightMarket(JSONObject()).isEmpty())
    }
}
