package io.valdash.loginprobe

import org.junit.Assert.*
import org.junit.Test

class SafeHeaderDiagnosticTest {
    @Test fun explicitCanonicalNamesOnly() {
        val body = """{"errorCode":"INVALID_HEADERS","details":{"invalidHeaders":["x-riot-clientplatform","Authorization","unknown","Authorization: Bearer secret"]},"message":"X-Riot-ClientVersion"}"""
        assertEquals(listOf("Authorization", "X-Riot-ClientPlatform"), SafeHeaderDiagnostic.namedHeaders(body))
    }

    @Test fun genericOrMalformedResponseDoesNotInventNames() {
        assertTrue(SafeHeaderDiagnostic.namedHeaders("""{"errorCode":"INVALID_HEADERS","message":"X-Riot-ClientVersion"}""").isEmpty())
        assertTrue(SafeHeaderDiagnostic.namedHeaders("not json").isEmpty())
        assertTrue(SafeHeaderDiagnostic.namedHeaders("""{"invalidHeaders":{"Authorization":"secret"}}""").isEmpty())
    }

    @Test fun currentParserCannotDistinguishMissingFromUnsupportedOrTruncatedDetails() {
        val generic = """{"errorCode":"INVALID_HEADERS"}"""
        val unsupportedShape = """{"errorCode":"INVALID_HEADERS","details":[{"header":"X-Riot-ClientPlatform"}]}"""
        val truncated = ("""{"errorCode":"INVALID_HEADERS","padding":"""" + "x".repeat(2200) +
            """","details":{"header":"X-Riot-ClientPlatform"}}""").take(2048)
        assertTrue(SafeHeaderDiagnostic.namedHeaders(generic).isEmpty())
        assertTrue(SafeHeaderDiagnostic.namedHeaders(unsupportedShape).isEmpty())
        assertTrue(SafeHeaderDiagnostic.namedHeaders(truncated).isEmpty())
    }

    @Test fun publicVersionIsBounded() {
        assertEquals("release-13.11-shipping-8-6022148", SafeHeaderDiagnostic.publicVersion("release-13.11-shipping-8-6022148"))
        assertEquals("UNAVAILABLE", SafeHeaderDiagnostic.publicVersion("a b"))
        assertEquals("UNAVAILABLE", SafeHeaderDiagnostic.publicVersion("a".repeat(101)))
    }
}
