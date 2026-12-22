package com.example.valstore

import org.junit.Assert.*
import org.junit.Test

class DashboardRulesTest {
    @Test fun callbackHostAndPath() {
        assertTrue(DashboardRules.validCallback("https://playvalorant.com/opt_in#access_token=example"))
        assertTrue(DashboardRules.validCallback("https://playvalorant.com/opt_in/?access_token=example"))
        assertFalse(DashboardRules.validCallback("https://playvalorant.com.evil.test/opt_in#access_token=example"))
        assertFalse(DashboardRules.validCallback("https://evil.test/opt_in#access_token=example"))
        assertFalse(DashboardRules.validCallback("https://playvalorant.com@evil.test/opt_in"))
        assertFalse(DashboardRules.validCallback("https://user@playvalorant.com/opt_in"))
        assertFalse(DashboardRules.validCallback("http://playvalorant.com/opt_in"))
        assertFalse(DashboardRules.validCallback("https://playvalorant.com:444/opt_in"))
        assertFalse(DashboardRules.validCallback("https://playvalorant.com/other"))
    }
    @Test fun budget() {
        assertEquals(600L to 0L, DashboardRules.vpBudget(1000, 1600))
        assertEquals(0L to 600L, DashboardRules.vpBudget(1600, 1000))
        assertEquals(0L to 0L, DashboardRules.vpBudget(1000, 1000))
    }
    @Test fun stats() {
        assertNull(DashboardRules.winRate(0, 0))
        assertEquals(75.0, DashboardRules.winRate(3, 4)!!, 0.001)
        assertNull(DashboardRules.kd(4, 0))
        assertEquals(2.0, DashboardRules.kd(20, 10)!!, 0.001)
    }
}
