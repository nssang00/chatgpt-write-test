package io.valdash.loginprobe

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class JsonHttpTransportTest {
    private fun transport(server: MockWebServer) = JsonHttpTransport { url ->
        url.host == server.hostName && url.port == server.port
    }

    @Test fun postHeadersAndBody() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("{}"))
            val result = transport(server).exchange(server.url("/mock").toString(), "POST",
                mapOf("Accept" to "application/json", "X-Test-Header" to "synthetic",
                      "User-Agent" to "VAL-DASH/test (Android)"))
            val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals(200, result.status)
            assertEquals("POST", request.method)
            assertEquals("{}", request.body.readUtf8())
            assertEquals("2", request.getHeader("Content-Length"))
            assertTrue(request.getHeader("Content-Type")!!.startsWith("application/json"))
            assertEquals("synthetic", request.getHeader("X-Test-Header"))
            assertEquals("VAL-DASH/test (Android)", request.getHeader("User-Agent"))
        }
    }

    @Test fun returnsBadRequestWithoutRetry() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(400).setBody("{\"errorCode\":\"INVALID_HEADERS\"}"))
            val result = transport(server).exchange(server.url("/mock").toString(), "POST", emptyMap())
            assertEquals(400, result.status)
            assertTrue(result.body.contains("INVALID_HEADERS"))
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun marksOnlyActuallyTruncatedErrors() {
        MockWebServer().use { server ->
            server.start()
            val client = transport(server)
            server.enqueue(MockResponse().setResponseCode(400).setBody("x".repeat(16384)))
            server.enqueue(MockResponse().setResponseCode(400).setBody("x".repeat(16385)))
            val exact = client.exchange(server.url("/exact").toString(), "GET", emptyMap())
            val long = client.exchange(server.url("/long").toString(), "GET", emptyMap())
            assertFalse(exact.truncated)
            assertTrue(long.truncated)
            assertEquals(16384, long.body.length)
        }
    }

    @Test fun doesNotFollowRedirect() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/other"))
            server.enqueue(MockResponse().setBody("{}"))
            val result = transport(server).exchange(server.url("/mock").toString(), "GET", emptyMap())
            assertEquals(302, result.status)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun blocksUnapprovedEndpoint() {
        MockWebServer().use { server ->
            server.start()
            try {
                JsonHttpTransport { false }.exchange(server.url("/mock").toString(), "GET", emptyMap())
                fail("Expected endpoint rejection")
            } catch (e: StoreFailure) {
                assertEquals("UNEXPECTED_HOST", e.category)
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun requestHeadersDoNotCarryOver() {
        MockWebServer().use { server ->
            server.start()
            repeat(2) { server.enqueue(MockResponse().setBody("{}")) }
            val client = transport(server)
            client.exchange(server.url("/first").toString(), "GET", mapOf("X-Test-Header" to "synthetic"))
            client.exchange(server.url("/second").toString(), "GET", emptyMap())
            assertEquals("synthetic", server.takeRequest().getHeader("X-Test-Header"))
            assertNull(server.takeRequest().getHeader("X-Test-Header"))
        }
    }
}
