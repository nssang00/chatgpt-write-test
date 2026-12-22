package com.example.valstore

import java.net.URI

object DashboardRules {
    fun validCallback(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.scheme == "https" && uri.host == "playvalorant.com" &&
            uri.rawUserInfo == null && (uri.port == -1 || uri.port == 443) &&
            (uri.rawPath == "/opt_in" || uri.rawPath == "/opt_in/")
    }.getOrDefault(false)

    fun vpBudget(balance: Long, target: Long): Pair<Long, Long> {
        require(balance >= 0 && target >= 0)
        return (target - balance).coerceAtLeast(0) to (balance - target).coerceAtLeast(0)
    }
    fun winRate(wins: Int, played: Int): Double? {
        require(wins in 0..played)
        return if (played == 0) null else wins * 100.0 / played
    }
    fun kd(kills: Int, deaths: Int): Double? {
        require(kills >= 0 && deaths >= 0)
        return if (deaths == 0) null else kills.toDouble() / deaths
    }
}
