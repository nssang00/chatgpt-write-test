package com.example.valstore
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
class CombatMetricsTest {
    @Test fun aggregatesOnlyOwnRoundDamage() {
        val data = JSONObject("""{"roundResults":[{"playerStats":[{"subject":"me","damage":[{"damage":120,"headshots":1,"bodyshots":2,"legshots":1}]},{"subject":"other","damage":[{"damage":999,"headshots":50,"bodyshots":0,"legshots":0}]}]},{"playerStats":[{"subject":"me","damage":[{"damage":180,"headshots":2,"bodyshots":0,"legshots":0}]}]}]}""")
        val stats = CombatMetricsParser.parse(data, "me", 2)
        assertEquals(150, stats.adr); assertEquals(50, stats.headshotPercent)
        assertNull(CombatMetricsParser.parse(data, "me", 3).adr)
    }
}
