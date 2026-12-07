package eu.kanade.tachiyomi.source.builtin.jmcomic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class JmcomicSourceBehaviorTest {
    @Test
    fun `public manga base URL always includes a protocol`() {
        assertEquals("https://www.cdnaspa.vip", jmPublicBaseUrl("www.cdnaspa.vip"))
        assertEquals("https://example.org", jmPublicBaseUrl(" https://example.org/ "))
        assertEquals("http://example.org", jmPublicBaseUrl("http://example.org/"))
    }

    @Test
    fun `API comments paginate by ten rather than twenty`() {
        assertTrue(jmHasNextCommentPage(isApi = true, page = 1, total = 11, count = 10))
        assertFalse(jmHasNextCommentPage(isApi = true, page = 2, total = 11, count = 1))
        assertFalse(jmHasNextCommentPage(isApi = true, page = 1, total = 10, count = 10))
    }

    @Test
    fun `HTML current page count does not truncate subsequent pages`() {
        assertTrue(jmHasNextCommentPage(isApi = false, page = 1, total = 5, count = 5))
        assertTrue(jmHasNextCommentPage(isApi = false, page = 2, total = 3, count = 3))
        assertFalse(jmHasNextCommentPage(isApi = false, page = 3, total = 0, count = 0))
    }
}
