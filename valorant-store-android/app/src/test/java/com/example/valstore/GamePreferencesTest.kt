package com.example.valstore
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.zip.Deflater

class GamePreferencesTest {
    @Test fun readsRawDeflateAndFiltersPrivateData() {
        val data = """{"floatSettings":[{"settingName":"EAresFloatSettingName::MouseSensitivity","value":0.5}],"Crosshair":{"InnerLineOpacity":0.5,"InnerLineThickness":0},"PrivateToken":"secret"}"""
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        deflater.setInput(data.toByteArray()); deflater.finish()
        val buffer = ByteArray(2048)
        val size = deflater.deflate(buffer); deflater.end()
        val encoded = Base64.getEncoder().encodeToString(buffer.copyOf(size))
        val report = GamePreferences.parse("""{"data":"$encoded"}""")
        assertEquals(200, report.http)
        assertEquals("Base64 + raw DEFLATE", report.format)
        assertTrue(report.fields.any { it.label == "감도: 조준" && it.value == "0.5" })
        assertTrue(report.fields.any { it.label == "안쪽 선 두께" && it.value == "0" })
        assertFalse(report.fields.any { it.name.contains("Token") })
    }
    @Test fun missingAndInvalidAreNotSuccess() {
        assertTrue(GamePreferences.parse("{}").fields.isEmpty())
        assertEquals("해석 실패", GamePreferences.parse("""{"data":"not_base64"}""").format)
    }
}
