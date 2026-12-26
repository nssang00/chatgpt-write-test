package com.example.valstore
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
class CombatMetricsTest {
    @Test fun aggregatesOnlyOwnRoundDamage() {
        val data = JSONObject("""{"roundResults":[{"playerStats":[{"subject":"me","damage":[{"damage":120,"headshots":1,"bodyshots":2,"legshots":1}]},{"subject":"other","damage":[{"damage":999,"headshots":50,"bodyshots":0,"legshots":0}]}]},{"playerStats":[{"subject":"me","damage":[{"damage":180,"headshots":2,"bodyshots":0,"legshots":0}]}]}]}""")
        val stats = CombatMetricsParser.parse(data, "me", 2)
        assertEquals(150, stats.adr); assertEquals(50, stats.headshotPercent)
        assertEquals(3L, stats.headHits); assertEquals(2L, stats.bodyHits); assertEquals(1L, stats.legHits)
        assertNull(CombatMetricsParser.parse(data, "me", 3).adr)
    }
}


class ShopCalendarTest {
    @Test fun datesUseKoreaTime() {
        val instant = java.time.Instant.parse("2026-12-25T15:01:00Z").toEpochMilli()
        assertEquals(java.time.LocalDate.of(2026,12,26), shopDate(instant))
    }
}
