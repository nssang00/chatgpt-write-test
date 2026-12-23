package com.example.valstore

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountParserTest {
    @Test fun ownedGroupedAndDirect() {
        val grouped = JSONObject("""{"EntitlementsByTypes":[{"ItemTypeID":"skin","Entitlements":[{"TypeID":"skin","ItemID":"A"},{"TypeID":"other","ItemID":"B"},{"TypeID":"skin","ItemID":"A"}]}]}""")
        assertEquals(setOf("a"), AccountParser.owned(grouped, "skin"))
        assertEquals(setOf("b"), AccountParser.owned(JSONObject("""{"Entitlements":[{"ItemID":"B"}]}"""),"skin"))
        assertEquals(emptySet<String>(), AccountParser.owned(JSONObject("""{"Entitlements":[]}"""),"skin"))
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsWrongSubject() {
        AccountParser.ranked(JSONObject("""{"Subject":"other","Matches":[]}"""), "self")
    }
    @Test fun gearMapping() {
        val gear = AccountParser.gear(JSONObject("""{"Subject":"self","Guns":[{"ID":"gun","SkinID":"skin","SkinLevelID":"level","ChromaID":"chroma","CharmID":"buddy"}],"Sprays":[{"SprayID":"spray"}],"Identity":{"PlayerCardID":"card","PlayerTitleID":"title","AccountLevel":42}}"""), "self")
        assertEquals(42, gear.level)
        assertEquals("chroma", gear.guns.first().chromaId)
        assertEquals(listOf("spray"), gear.sprays)
    }
    @Test fun ownRankedDetailsOnly() {
        val ranked = AccountParser.ranked(JSONObject("""{"Subject":"self","Matches":[{"MatchID":"m","MatchStartTime":1,"TierAfterUpdate":10,"RankedRatingAfterUpdate":40,"RankedRatingEarned":-12}]}"""), "self").single()
        assertEquals(-12, ranked.delta)
        val detail = AccountParser.detail(ranked, JSONObject("""{"matchInfo":{"matchId":"m","isCompleted":true,"queueID":"competitive"},"players":[{"subject":"other","stats":{"kills":99}},{"subject":"self","teamId":"Red","characterId":"agent","stats":{"kills":12,"deaths":7,"assists":4}}],"teams":[{"teamId":"Red","won":false}]}"""), "self")
        assertEquals(12, detail.kills)
        assertEquals("패배", detail.result)
    }
}
