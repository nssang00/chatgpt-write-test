package com.example.valstore

import org.json.JSONObject
import kotlin.math.roundToInt

data class CombatMetrics(
    val adr: Int? = null, val headshotPercent: Int? = null,
    val headHits: Long? = null, val bodyHits: Long? = null, val legHits: Long? = null
)
object CombatMetricsParser {
    fun parse(detail: JSONObject, puuid: String, roundsPlayed: Int): CombatMetrics {
        val rounds = detail.optJSONArray("roundResults") ?: return CombatMetrics()
        if (roundsPlayed <= 0 || rounds.length() != roundsPlayed) return CombatMetrics()
        var damage = 0L; var head = 0L; var body = 0L; var leg = 0L; var totalHits = 0L
        var completeDamage = true; var completeHits = true
        for (i in 0 until rounds.length()) {
            val players = rounds.optJSONObject(i)?.optJSONArray("playerStats") ?: return CombatMetrics()
            val own = (0 until players.length()).mapNotNull { players.optJSONObject(it) }.firstOrNull { it.optString("subject") == puuid } ?: return CombatMetrics()
            val dealt = own.optJSONArray("damage") ?: return CombatMetrics()
            for (j in 0 until dealt.length()) {
                val d = dealt.optJSONObject(j) ?: return CombatMetrics()
                val dmg = d.optLong("damage", -1)
                val h = d.optLong("headshots", -1); val b = d.optLong("bodyshots", -1); val l = d.optLong("legshots", -1)
                if (dmg < 0) completeDamage = false else damage += dmg
                if (h < 0 || b < 0 || l < 0) completeHits = false else { head += h; body += b; leg += l; totalHits += h+b+l }
            }
        }
        return CombatMetrics(
            if (completeDamage) (damage.toDouble()/roundsPlayed).roundToInt() else null,
            if (completeHits && totalHits > 0L) (head * 100.0 / totalHits).roundToInt() else null,
            if (completeHits) head else null, if (completeHits) body else null, if (completeHits) leg else null
        )
    }
}

