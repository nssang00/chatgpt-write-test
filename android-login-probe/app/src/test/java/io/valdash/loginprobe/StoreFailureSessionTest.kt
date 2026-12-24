package io.valdash.loginprobe

import org.junit.Assert.*
import org.junit.Test

class StoreFailureSessionTest {
    @Test fun endsSessionAfterExplicitRejection() {
        assertTrue(StoreFailure("HTTP_ERROR/INVALID_HEADERS", 400).endsSession())
        assertTrue(StoreFailure("HTTP_ERROR", 401).endsSession())
        assertTrue(StoreFailure("HTTP_ERROR", 403).endsSession())
    }

    @Test fun ordinaryErrorsDoNotAutomaticallyEndSession() {
        assertFalse(StoreFailure("HTTP_ERROR", 400).endsSession())
        assertFalse(StoreFailure("HTTP_ERROR", 429).endsSession())
        assertFalse(StoreFailure("HTTP_ERROR", 503).endsSession())
        assertFalse(StoreFailure("STORE_FORMAT_CHANGED").endsSession())
    }
}
