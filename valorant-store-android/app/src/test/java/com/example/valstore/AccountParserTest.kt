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
        val detail = AccountParser.detail(ranked, JSONObject("""{"matchInfo":{"matchId":"m","isCompleted":true,"queueID":"competitive"},"players":[{"subject":"other","stats":{"kills":99}},{"subject":"self","teamId":"Red","characterId":"agent","stats":{"kills":12,"deaths":7,"assists":4}}],"teams":[{"teamId":"Red","won":false,"roundsWon":7},{"teamId":"Blue","won":true,"roundsWon":13}]}"""), "self")
        assertEquals(12, detail.kills)
        assertEquals("패배", detail.result)
        assertEquals(7, detail.ownRounds)
        assertEquals(13, detail.opponentRounds)
    }
    @Test fun v3ActiveExpressions() {
        val gear = AccountParser.gear(JSONObject("""{"Subject":"self","Guns":[],"ActiveExpressions":[{"TypeID":"d5f120f8-ff8c-4aac-92ea-f2b5acbe9475","AssetID":"spray-v3"},{"TypeID":"other","AssetID":"other-expression"}],"Identity":{"AccountLevel":43}}"""),"self")
        assertEquals(listOf("spray-v3"), gear.sprays)
        assertEquals(43, gear.level)
    }
    @Test fun allHistoryAndMergeRR() {
        val history = JSONObject("""{"Subject":"self","History":[{"MatchID":"m","QueueID":"competitive","GameStartTime":3},{"MatchID":"m2","QueueID":"unrated","GameStartTime":2}]}""")
        val rows = AccountParser.history(history,"self")
        assertEquals(2, rows.size)
        assertEquals(1, AccountParser.history(history,"self","competitive").size)
        val rr = RankedMatch("m", "map", 3L, 10, 14, -9)
        val merged = AccountParser.mergeRanked(rows,listOf(rr))
        assertEquals(-9, merged.first().delta)
        assertNull(merged.last().delta)
        val detail = AccountParser.detail(merged.last(), JSONObject("""{"matchInfo":{"matchId":"m2","isCompleted":true,"queueID":"unrated","mapId":"map2","gameStartMillis":2},"players":[{"subject":"self","teamId":"Blue","characterId":"agent","stats":{"kills":5,"deaths":4,"assists":1}}],"teams":[{"teamId":"Red","won":false,"roundsWon":5},{"teamId":"Blue","won":true,"roundsWon":13}]}"""),"self")
        assertEquals("승리", detail.result)
        assertEquals("map2", detail.mapId)
        assertEquals(13, detail.ownRounds)
        assertEquals(5, detail.opponentRounds)
    }
    @Test fun drawAndUnscoredModes() {
        val draw = AccountParser.detail(RankedMatch("m","",1L,null,null,null), JSONObject("""{"matchInfo":{"matchId":"m","isCompleted":true,"queueID":"competitive","completionState":"VoteDraw"},"players":[{"subject":"self","teamId":"Red"}],"teams":[{"teamId":"Red","won":false,"roundsWon":14},{"teamId":"Blue","won":false,"roundsWon":14}]}"""), "self")
        assertEquals("무승부", draw.result)
        val solo = AccountParser.detail(RankedMatch("d","",1L,null,null,null,queue="deathmatch"), JSONObject("""{"matchInfo":{"matchId":"d","isCompleted":true,"queueID":"deathmatch"},"players":[{"subject":"self","stats":{"kills":25,"deaths":10}}],"teams":null}"""),"self")
        assertNull(solo.result)
        assertNull(solo.ownRounds)
        assertEquals(25, solo.kills)
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsOtherMatchDetails() {
        AccountParser.detail(RankedMatch("m","",1L,null,null,null), JSONObject("""{"matchInfo":{"matchId":"other","isCompleted":true,"queueID":"competitive"}}"""), "self")
    }
}
