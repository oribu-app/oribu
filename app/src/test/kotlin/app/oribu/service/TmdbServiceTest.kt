package app.oribu.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TmdbServiceTest {
    private val v3Key = "0123456789abcdef0123456789ABCDEF"
    private val v4Token = "eyJhbGciOiJIUzI1NiJ9.eyJhdWQiOiJ4In0.c2lnbmF0dXJl"

    @Test
    fun `stray whitespace, newlines and Bearer prefix are stripped`() {
        assertEquals(v4Token, TmdbService.normalizeCredential("  Bearer $v4Token\n"))
        assertEquals(v3Key, TmdbService.normalizeCredential("$v3Key\r\n"))
    }

    @Test
    fun `short hex API key is detected as v3`() {
        assertTrue(TmdbService.isV3ApiKey(v3Key))
    }

    @Test
    fun `read access token is not treated as v3 key`() {
        assertFalse(TmdbService.isV3ApiKey(v4Token))
        assertFalse(TmdbService.isV3ApiKey(""))
    }

    @Test
    fun `synopsis falls back to English only when it is missing`() {
        val english = mapOf("iso_639_1" to "en", "data" to mapOf("overview" to "In English"))
        val translations = "translations" to mapOf("translations" to listOf(mapOf("iso_639_1" to "de"), english))
        assertEquals("Em português", overviewOf(mapOf("overview" to "Em português", translations)))
        assertEquals("In English", overviewOf(mapOf("overview" to "", translations)))
        assertNull(overviewOf(mapOf("overview" to "")))
    }
}
