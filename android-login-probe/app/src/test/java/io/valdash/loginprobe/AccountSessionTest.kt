package io.valdash.loginprobe

import org.junit.Assert.*
import org.junit.Test

class AccountSessionTest {
    @Test fun accountAndEntitlementRemainInOneSnapshot() {
        val original = AccountSession("synthetic-token", 100L)
        val updated = original.withAccount("synthetic-id", "test name")
            .withEntitlements("synthetic-entitlement")
        assertNull(original.puuid)
        assertNull(original.entitlements)
        assertEquals("synthetic-id", updated.puuid)
        assertEquals("synthetic-entitlement", updated.entitlements)
        assertEquals("synthetic-token", updated.accessToken)
        assertFalse(updated.toString().contains("synthetic-token"))
        assertFalse(updated.toString().contains("synthetic-entitlement"))
    }

    @Test fun firstObservedVersionIsNotOverwritten() {
        val initial = AccountSession("test", 100L)
        val first = initial.withPublicVersion("version-a")
        val next = first.withPublicVersion("version-b")
        assertNull(initial.firstObservedPublicVersion)
        assertEquals("version-a", next.firstObservedPublicVersion)
        assertEquals("version-b", next.latestObservedPublicVersion)
        assertSame(next, next.withPublicVersion("UNAVAILABLE"))
    }

    @Test fun selectedShardAndObservedRegionStaySeparate() {
        val s = AccountSession("test", 100L, selectedShard = "kr")
            .withAccount("synthetic-id", "test", RouteObservation.safeRegion("EU"))
            .withEntitlements("synthetic")
            .withPublicVersion("version-a")
        assertEquals("kr", s.selectedShard)
        assertEquals("eu", s.reportedRegion)
        assertNull(RouteObservation.safeRegion(null))
        assertNull(RouteObservation.safeRegion("private-value"))
    }

    @Test fun sessionExpiryBoundary() {
        val s = AccountSession("test", 100L)
        assertFalse(s.isExpired(99L))
        assertTrue(s.isExpired(100L))
        assertTrue(s.isExpired(101L))
    }
}
