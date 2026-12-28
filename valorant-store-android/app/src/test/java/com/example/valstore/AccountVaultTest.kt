package com.example.valstore

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class AccountVaultTest {
    private fun account(id: String) = RiotAccount(id, "KR", "kr", "User$id", "KR1")
    private fun token(id: String, exp: Long): String {
        val payload = """{"sub":"$id","exp":$exp}"""
        return "e30." + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray()) + ".test"
    }

    @Test fun expiryAndIdentityAreRequired() {
        val now = 1_000_000L
        assertTrue(tokenIsUsable(token("a", 1060), "a", now))
        assertFalse(tokenIsUsable(token("a", 1030), "a", now))
        assertFalse(tokenIsUsable(token("a", 2000), "b", now))
        assertFalse(tokenIsUsable("not-a-jwt", "a", now))
    }

    @Test fun selectionAndDuplicateRecordsRoundTrip() {
        val a = SavedAccount(account("a"), "access-a")
        val b = SavedAccount(account("b"), "access-b")
        val state = SavedAccounts().put(a).put(b).put(a.copy(accessToken = "new-a")).copy(cookieOwner = "a")
        assertEquals(2, state.entries.size)
        assertEquals("a", state.primaryId)
        assertEquals("a", state.selectedId)
        assertEquals("new-a", state.entries.first().accessToken)
        assertEquals(state, SavedAccounts.decode(state.encode()))
    }

    @Test fun removingAccountDoesNotRemoveOthers() {
        val a = SavedAccount(account("a"), null)
        val b = SavedAccount(account("b"), "access-b")
        val state = SavedAccounts().put(a).put(b).copy(cookieOwner = "a").remove("a")
        assertEquals(listOf(b), state.entries)
        assertEquals("b", state.primaryId)
        assertEquals("b", state.selectedId)
        assertNull(state.cookieOwner)
        assertEquals(state, SavedAccounts.decode(state.encode()))
    }

    @Test fun onlyExpectedHttpsCallbackAccepted() {
        assertTrue(RiotStoreApi.isRedirectUrl("https://playvalorant.com/opt_in#access_token=abc"))
        assertTrue(RiotStoreApi.isRedirectUrl("https://playvalorant.com/opt_in/?access_token=abc"))
        assertFalse(RiotStoreApi.isRedirectUrl("https://playvalorant.com.evil.test/opt_in#access_token=abc"))
        assertFalse(RiotStoreApi.isRedirectUrl("http://playvalorant.com/opt_in#access_token=abc"))
        assertFalse(RiotStoreApi.isRedirectUrl("https://playvalorant.com/other#access_token=abc"))
        assertFalse(RiotStoreApi.isRedirectUrl("https://playvalorant.com/opt_in#access_token="))
    }
}
