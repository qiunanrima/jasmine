package mihon.core.archive

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EpubPathTest {
    @Test
    fun `decode resource references without changing literal plus signs`() {
        assertEquals("OEBPS/images/a b+c.jpg", resolveEpubPath("OEBPS/pages", "../images/a%20b+c.jpg"))
        assertEquals("OEBPS/images/a+b.jpg", resolveEpubPath("OEBPS", "images/a%2Bb.jpg"))
    }

    @Test
    fun `strip URI fragments and queries before decoding`() {
        assertEquals("OEBPS/a#b?.jpg", resolveEpubPath("OEBPS", "a%23b%3F.jpg?size=1#image"))
        assertEquals("OEBPS/page.xhtml", resolveEpubPath("OEBPS", "page.xhtml#start"))
    }

    @Test
    fun `resolve package and absolute paths without host filesystem rules`() {
        assertEquals("My Books/content.opf", resolveEpubPath("", "My%20Books/content.opf"))
        assertEquals("images/封面.jpg", resolveEpubPath("OEBPS/pages", "/images/%E5%B0%81%E9%9D%A2.jpg"))
        assertEquals("OEBPS\\images\\a b.jpg", resolveEpubPath("OEBPS\\pages", "..\\images\\a%20b.jpg", "\\"))
    }

    @Test
    fun `do not decode base paths or percent sequences twice`() {
        assertEquals("100%20/images/a%20b.jpg", resolveEpubPath("100%20", "images/a%2520b.jpg"))
    }
}
