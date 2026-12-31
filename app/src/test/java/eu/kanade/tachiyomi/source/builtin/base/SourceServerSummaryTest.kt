package eu.kanade.tachiyomi.source.builtin.base

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SourceServerSummaryTest {

    @Test
    fun `server summary hides credentials paths and parameters`() {
        val server = "https://name:fixture@example.com:8443/private?key=hidden#fragment"
        assertEquals("https://example.com:8443", serverOrigin(server))
    }

    @Test
    fun `server summary keeps the scheme and custom port`() {
        assertEquals("http://127.0.0.1:19079", serverOrigin("http://127.0.0.1:19079/"))
        assertEquals("https://[::1]", serverOrigin("https://[::1]/api/"))
    }

    @Test
    fun `malformed addresses are never displayed verbatim`() {
        assertNull(serverOrigin("invalid private address"))
    }
}
