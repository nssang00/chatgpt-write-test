package io.valdash.loginprobe

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.concurrent.TimeUnit

class RiotRequestHeadersTest {
    private val api = RiotJsonApi { "test-android-release" }

    @Test fun productionHeaderBuilderUsesOwnIdentityAndSyntheticCredentials() {
        val headers = api.requestHeaders("pd.kr.a.pvp.net", "synthetic-access", "synthetic-entitlement", "synthetic-version")
        assertEquals(setOf("Accept", "Authorization", "X-Riot-Entitlements-JWT",
            "X-Riot-ClientVersion", "X-Riot-ClientPlatform", "User-Agent"), headers.keys)
        assertEquals("Bearer synthetic-access", headers["Authorization"])
        assertEquals("synthetic-entitlement", headers["X-Riot-Entitlements-JWT"])
        assertEquals("synthetic-version", headers["X-Riot-ClientVersion"])
        val platform = JSONObject(String(Base64.getDecoder().decode(headers.getValue("X-Riot-ClientPlatform")), Charsets.UTF_8))
        assertEquals("MOBILE", platform.getString("platformType"))
        assertEquals("Android", platform.getString("platformOS"))
        assertEquals("test-android-release", platform.getString("platformOSVersion"))
        assertEquals("Unknown", platform.getString("platformChipset"))
        assertEquals("VAL-DASH/1.4.3 (Android)", headers["User-Agent"])
    }

    @Test fun productionHeadersReachLocalMockServerUnchanged() {
        val headers = api.requestHeaders("pd.kr.a.pvp.net", "synthetic-access", "synthetic-entitlement", "synthetic-version")
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"errorCode":"INVALID_HEADERS"}"""))
            val transport = JsonHttpTransport { url -> url.host == server.hostName && url.port == server.port }
            val response = transport.exchange(server.url("/synthetic-store").toString(), "POST", headers)
            val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            for ((name, value) in headers) assertEquals(value, request.getHeader(name))
            assertEquals("POST", request.method)
            assertEquals("{}", request.body.readUtf8())
            assertEquals("application/json", request.getHeader("Content-Type"))
            assertEquals("2", request.getHeader("Content-Length"))
            assertEquals(400, response.status)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun publicHostCannotReceiveCredentials() {
        assertEquals(mapOf("Accept" to "application/json"), api.requestHeaders("valorant-api.com", null, null, null))
        try {
            api.requestHeaders("valorant-api.com", "synthetic-access", null, null)
            fail("Expected rejection")
        } catch (e: StoreFailure) {
            assertEquals("PUBLIC_HOST_AUTH_FORBIDDEN", e.category)
        }
    }

    @Test fun missingOrMalformedCredentialsAreRejectedLocally() {
        try {
            api.requestHeaders("pd.kr.a.pvp.net", "synthetic-access", null, "synthetic-version")
            fail("Expected rejection")
        } catch (e: StoreFailure) {
            assertEquals("LOCAL_REQUIRED_HEADER_MISSING", e.category)
        }
        try {
            api.requestHeaders("pd.kr.a.pvp.net", "bad token", "synthetic-entitlement", "synthetic-version")
            fail("Expected rejection")
        } catch (e: StoreFailure) {
            assertEquals("LOCAL_AUTH_HEADER_INVALID", e.category)
        }
    }
}
