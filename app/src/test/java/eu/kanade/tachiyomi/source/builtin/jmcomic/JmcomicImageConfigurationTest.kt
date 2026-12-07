package eu.kanade.tachiyomi.source.builtin.jmcomic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.Proxy

class JmcomicImageConfigurationTest {
    @Test
    fun `GIF identity accepts filename MIME and signature`() {
        assertTrue(jmIsGif("page.GIF", null))
        assertTrue(jmIsGif("page", "IMAGE/GIF; charset=binary"))
        assertTrue(jmIsGif("page", "application/octet-stream", "GIF89a fixture".toByteArray()))
        assertTrue(jmIsGif("page", null, "GIF87a fixture".toByteArray()))
        assertFalse(jmIsGif("page.jpg", "image/jpeg", byteArrayOf(0xff.toByte(), 0xd8.toByte())))
        assertFalse(jmIsGif("page", null, "GIF".toByteArray()))
    }

    @Test
    fun `image HTTP proxy uses the configured address without DNS during construction`() {
        val proxy = requireNotNull(jmImageProxy(" proxy.invalid ", 7890))
        assertEquals(Proxy.Type.HTTP, proxy.type())
        val address = proxy.address() as InetSocketAddress
        assertEquals("proxy.invalid", address.hostString)
        assertEquals(7890, address.port)
        assertTrue(address.isUnresolved)
        assertNull(jmImageProxy("", 7890))
        assertNull(jmImageProxy("proxy.invalid", 0))
        assertNull(jmImageProxy("proxy.invalid", 65536))
    }
}
