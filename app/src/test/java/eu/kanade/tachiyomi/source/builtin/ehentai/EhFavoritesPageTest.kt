package eu.kanade.tachiyomi.source.builtin.ehentai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EhFavoritesPageTest {
    private val url = "https://e-hentai.org/favorites.php?favcat=-1"
    private val gallery = """
        <table class='itg gltc'><tr><td>
        <a href='/g/123/abcdef/'><img src='/thumb.jpg'></a>
        <a href='/g/123/abcdef/'><div class='glink'>Gallery</div></a>
        </td></tr></table>
    """

    @Test
    fun `favorites retain canonical identity and use cursor navigation`() {
        val page = parseEhFavoritesPage(gallery + "<a id='unext' href='?favcat=-1&amp;next=123'>Next</a>", url)
        assertEquals(listOf("/comic/123_abcdef"), page.mangas.map { it.url })
        assertEquals("Gallery", page.mangas.single().title)
        assertEquals("https://e-hentai.org/thumb.jpg", page.mangas.single().thumbnail_url)
        assertEquals("https://e-hentai.org/favorites.php?favcat=-1&next=123", page.nextUrl)
    }

    @Test
    fun `legacy next page link remains supported and disabled next is terminal`() {
        val page =
            parseEhFavoritesPage(
                gallery + "<table class='ptt'><tr><td>1</td><td><a href='?page=1'>Next</a></td></tr></table>",
                url,
            )
        assertEquals("https://e-hentai.org/favorites.php?page=1", page.nextUrl)
        assertNull(parseEhFavoritesPage(gallery + "<a id='dnext'>Next</a>", url).nextUrl)
    }

    @Test
    fun `only explicit valid empty responses can authorize uploads`() {
        assertTrue(parseEhFavoritesPage("<p>You do not have any favorites.</p>", url).mangas.isEmpty())
        for (html in listOf(
            "<h1>Maintenance</h1>",
            "<table class='itg'></table>",
            "<form id='loginform'></form>",
            "<p>Your IP address has been temporarily banned</p>",
            "<p>No hits found.</p><a id='dnext' href='?next=1'>Next</a>",
        )) {
            assertThrows(IllegalStateException::class.java) { val _ = parseEhFavoritesPage(html, url) }
        }
    }

    @Test
    fun `invalid or foreign pagination cannot silently terminate a snapshot`() {
        for (next in listOf("https://other.example/favorites.php?next=1", url, "https://e-hentai.org/login.php")) {
            assertThrows(IllegalStateException::class.java) {
                val _ = parseEhFavoritesPage(gallery + "<a id='dnext' href='$next'>Next</a>", url)
            }
        }
    }
}
