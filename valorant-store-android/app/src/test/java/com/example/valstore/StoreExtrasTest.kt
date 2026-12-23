package com.example.valstore
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StoreExtrasTest {
    @Test fun absentSectionsAreNotInvented() {
        val result = StoreExtras.parse(JSONObject())
        assertEquals(3, result.size)
        assertTrue(result.all { !it.included && it.offers.isEmpty() && it.remaining == null })
    }
    @Test fun parsesNightMarketAndBundle() {
        val result = StoreExtras.parse(JSONObject("""{
            "FeaturedBundle":{"Bundles":[{"DataAssetID":"bundle-id","TotalDiscountedCost":{"85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741":5000}}]},
            "BonusStore":{"BonusStoreRemainingDurationInSeconds":3600,"BonusStoreOffers":[{"DiscountPercent":30,"DiscountCosts":{"85ad13f7-3d1b-5128-9eb2-7cd8ee0b5741":1200},"Offer":{"Rewards":[{"ItemID":"skin-level","ItemTypeID":"e7c63390-eda7-46e0-bb7a-a6abdacd2433"}]}}]},
            "AccessoryStore":{"AccessoryStoreOffers":[{"Offer":{"Cost":{"85ca954a-41f2-ce94-9b45-8ca3dd39a00d":4000},"Rewards":[{"ItemID":"card-id","ItemTypeID":"3f296c07-64c3-494c-923b-fe692a4fa1bd"}]}}]}
        }"""))
        assertEquals("5000 VP", result[0].offers.single().cost)
        assertEquals(3600L, result[1].remaining)
        assertEquals("1200 VP", result[1].offers.single().cost)
        assertEquals(30, result[1].offers.single().discount)
        assertEquals("카드", result[2].offers.single().category)
        assertEquals("4000 KC", result[2].offers.single().cost)
    }
}
