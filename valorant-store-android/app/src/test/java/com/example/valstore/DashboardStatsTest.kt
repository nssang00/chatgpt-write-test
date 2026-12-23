package com.example.valstore
import org.junit.Test
import org.junit.Assert.*

class DashboardStatsTest {
    private fun match(result: MatchResult, k: Int?, d: Int?, acs: Int?) = MatchRecord(
        matchId = result.name, startTimeMillis = 1, modeLabel = "경쟁전", mapName = "맵",
        agentName = "요원", agentIconUrl = "", kills = k, deaths = d, assists = null,
        acs = acs, result = result, scoreLabel = "-", isCompetitive = true, hasDetail = k != null)
    @Test fun excludesMissingStatsAndDrawsFromDenominators() {
        val s = matchStats(listOf(match(MatchResult.WIN, 20, 10, 220), match(MatchResult.LOSS, 10, 20, 180), match(MatchResult.DRAW, null, null, null)))
        assertEquals("50%", s.winRate)
        assertEquals("1.00", s.kd)
        assertEquals("200", s.acs)
    }
    @Test fun emptyDataIsUnknown() {
        val s = matchStats(emptyList())
        assertEquals("-", s.winRate)
        assertEquals("-", s.kd)
        assertEquals("-", s.acs)
    }
}
