package com.example.valstore

import java.util.Locale

data class MatchStats(val winRate: String, val kd: String, val acs: String, val label: String)
fun matchStats(matches: List<MatchRecord>): MatchStats {
    val wins = matches.count { it.result == MatchResult.WIN }
    val losses = matches.count { it.result == MatchResult.LOSS }
    val draws = matches.count { it.result == MatchResult.DRAW }
    val decided = wins + losses
    val kdMatches = matches.filter { it.kills != null && it.deaths != null }
    val kills = kdMatches.sumOf { it.kills ?: 0 }
    val deaths = kdMatches.sumOf { it.deaths ?: 0 }
    val kd = if (deaths > 0) String.format(Locale.US, "%.2f", kills.toDouble() / deaths) else "-"
    val acs = matches.mapNotNull { it.acs }.takeIf { it.isNotEmpty() }?.average()?.toInt()?.toString() ?: "-"
    val rate = if (decided > 0) "${wins * 100 / decided}%" else "-"
    return MatchStats(rate, kd, acs, "${matches.size}경기 · ${wins}승 ${losses}패 ${draws}무 · 승률 $rate · K/D $kd · ACS $acs")
}
