package eu.kanade.tachiyomi.network

import android.webkit.CookieManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AndroidCookieJarTest {

    // OkHttp's Android public-suffix asset requires a device application context.
    // Keep real URL/path behavior while supplying this fixture's known registrable domain.
    private val url = spyk("https://www.example.com/account/profile".toHttpUrl()).also {
        every { it.topPrivateDomain() } returns "example.com"
    }

    @Test
    fun `the WebView provider is checked once on first cookie access`() {
        var calls = 0
        val jar = AndroidCookieJar {
            calls++
            error("No WebView provider")
        }

        assertEquals(0, calls)
        repeat(2) { assertTrue(jar.loadForRequest(url).isEmpty()) }
        assertEquals(1, calls)
    }

    @Test
    fun `missing WebView provider leaves regular network requests usable`() {
        val jar = AndroidCookieJar { error("No WebView provider") }
        assertTrue(jar.loadForRequest(url).isEmpty())
        jar.saveFromResponse(url, listOf(Cookie.parse(url, "session=value")!!))
        assertEquals(0, jar.remove(url))
        jar.removeAll()
    }

    @Test
    fun `removal expires parent domains and every matching path`() {
        val manager = mockk<CookieManager>(relaxed = true)
        every { manager.getCookie(url.toString()) } returns "session=one; cf_clearance=two"
        val expired = mutableListOf<String>()
        every { manager.setCookie(url.toString(), capture(expired)) } returns Unit

        assertEquals(2, AndroidCookieJar { manager }.remove(url))

        assertTrue("session=; Max-Age=-1; Path=/; Domain=example.com; Secure" in expired)
        assertTrue("session=; Max-Age=-1; Path=/account; Domain=example.com; Secure" in expired)
        assertTrue("session=; Max-Age=-1; Path=/account/; Domain=example.com; Secure" in expired)
        assertTrue("session=; Max-Age=-1; Path=/account/profile; Secure" in expired)
        assertFalse(expired.any { "; Domain=com;" in it })
        verify(exactly = 1) { manager.flush() }
    }

    @Test
    fun `named removal trims cookie names and preserves unrelated cookies`() {
        val manager = mockk<CookieManager>(relaxed = true)
        every { manager.getCookie(url.toString()) } returns "session=one; cf_clearance=two"
        val expired = mutableListOf<String>()
        every { manager.setCookie(url.toString(), capture(expired)) } returns Unit

        assertEquals(1, AndroidCookieJar { manager }.remove(url, listOf("cf_clearance"), 0))
        assertTrue(expired.isNotEmpty())
        assertTrue(expired.all { it.startsWith("cf_clearance=; Max-Age=0;") })
    }

    @Test
    fun `request cookies trim separator whitespace`() {
        val manager = mockk<CookieManager>()
        every { manager.getCookie(url.toString()) } returns "session=one; cf_clearance=two"
        assertEquals(listOf("session", "cf_clearance"), AndroidCookieJar { manager }.get(url).map { it.name })
    }
}
