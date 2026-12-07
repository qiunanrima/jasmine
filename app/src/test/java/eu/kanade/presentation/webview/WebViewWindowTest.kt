package eu.kanade.presentation.webview

import android.webkit.WebView
import com.kevinnzou.web.WebContent
import com.kevinnzou.web.WebViewNavigator
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class WebViewWindowTest {

    private fun window(view: WebView) = WebViewWindow(WebContent.Url("https://example.com"), mockk<WebViewNavigator>())
        .apply { webView = view }

    @Test
    fun `popped popup is released even when screen has already exited`() {
        val parentView = mockk<WebView>(relaxed = true)
        val popupView = mockk<WebView>(relaxed = true)
        val parent = window(parentView)
        val popup = window(popupView)
        val stack = mutableListOf(parent, popup)
        stack.remove(popup)
        stack.forEach { it.destroy() }
        popup.onRelease(screenActive = false, onStack = popup in stack)
        parent.onRelease(screenActive = false, onStack = parent in stack)

        assertNull(popup.webView)
        verify(exactly = 1) { popupView.stopLoading() }
        verify(exactly = 1) { popupView.destroy() }
        verify(exactly = 1) { parentView.destroy() }
    }

    @Test
    fun `switching windows keeps hidden view until whole screen exits`() {
        val view = mockk<WebView>(relaxed = true)
        val window = window(view)
        window.onRelease(screenActive = true, onStack = true)
        assertSame(view, window.webView)
        assertSame(WebContent.NavigatorOnly, window.state.content)
        verify(exactly = 0) { view.destroy() }

        window.destroy()
        window.onRelease(screenActive = false, onStack = true)
        verify(exactly = 1) { view.destroy() }
    }

    @Test
    fun `popup release before screen disposal destroys it exactly once`() {
        val view = mockk<WebView>(relaxed = true)
        val window = window(view)
        window.onRelease(screenActive = true, onStack = false)
        window.destroy()
        assertNull(window.webView)
        verify(exactly = 1) { view.destroy() }
    }
}
