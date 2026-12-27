package io.valdash.loginprobe

import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class DebugTraceTest {
    @Test fun masksSecretsAndPreservesKnownErrorWords() {
        val trace = DebugTrace().apply { reset() }
        val url = "https://pd.kr.a.pvp.net/store/v3/storefront/private-account?secret=private-query".toHttpUrl()
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer abc.def.ghi")
            .header("Cookie", "private-cookie")
            .header("X-Riot-Entitlements-JWT", "secret-entitlement")
            .header("X-Riot-ClientVersion", "release-13.11-shipping-8-6022148").build()
        trace.request(request)
        trace.error(url, """{"errorCode":"INVALID_HEADERS","message":"Invalid headers provided. secret-token abc.def.ghi https://example.test/private","private-field":"private-value"}""", false)
        val log = trace.snapshot()
        assertTrue(log.contains("invalid headers provided"))
        assertTrue(log.contains("authorization_format=JWT_LIKE"))
        assertTrue(log.contains("public_client_version=release-13.11-shipping-8-6022148"))
        for (secret in listOf("private-account","private-query","abc.def.ghi","private-cookie","secret-entitlement","secret-token","example.test","private-field","private-value")) assertFalse(secret, log.contains(secret))
    }

    @Test fun boundedLogAndNoRawExceptionMessage() {
        val trace = DebugTrace().apply { reset() }
        trace.failure("ACCOUNT", IllegalStateException("private exception value"))
        repeat(450) { trace.record("SAFE") }
        val log = trace.snapshot()
        assertFalse(log.contains("private exception value"))
        assertTrue(log.contains("IllegalStateException"))
        assertFalse(log.contains("OMITTED_EVENTS=0"))
    }

    @Test fun mockTransportRecordsStatusWithoutRequestSecrets() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"errorCode":"INVALID_HEADERS"}"""))
            val trace = DebugTrace().apply { reset() }
            JsonHttpTransport(trace) { it.host == server.hostName && it.port == server.port }
                .exchange(server.url("/private-path").toString(), "POST", mapOf("Authorization" to "Bearer private-token"))
            val log = trace.snapshot()
            assertTrue(log.contains("HTTP_REQUEST"))
            assertTrue(log.contains("HTTP_RESPONSE"))
            assertTrue(log.contains("status=400"))
            assertFalse(log.contains("private-path"))
            assertFalse(log.contains("private-token"))
            assertEquals(1, server.requestCount)
        }
    }
}
