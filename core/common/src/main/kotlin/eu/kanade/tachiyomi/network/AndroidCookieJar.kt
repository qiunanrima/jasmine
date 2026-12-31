package eu.kanade.tachiyomi.network

import android.webkit.CookieManager
import logcat.LogPriority
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import tachiyomi.core.common.util.system.logcat

class AndroidCookieJar(
    private val managerProvider: () -> CookieManager = { CookieManager.getInstance() },
) : CookieJar {

    // Creating the network client must not require an installed WebView provider.
    private val manager by lazy {
        try {
            managerProvider()
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "WebView cookies are unavailable" }
            null
        }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val manager = manager ?: return
        val urlString = url.toString()

        cookies.forEach { manager.setCookie(urlString, it.toString()) }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        return get(url)
    }

    fun get(url: HttpUrl): List<Cookie> {
        val cookies = manager?.getCookie(url.toString())

        return if (cookies != null && cookies.isNotEmpty()) {
            cookies.split(";").mapNotNull { Cookie.parse(url, it.trim()) }
        } else {
            emptyList()
        }
    }

    @IgnorableReturnValue
    fun remove(url: HttpUrl, cookieNames: List<String>? = null, maxAge: Int = -1): Int {
        val manager = manager ?: return 0
        val urlString = url.toString()
        val cookies = manager.getCookie(urlString) ?: return 0
        val names = cookies.split(';')
            .map { it.substringBefore('=').trim() }
            .filter { it.isNotEmpty() && (cookieNames == null || it in cookieNames) }
            .distinct()

        // getCookie exposes only name/value pairs. Expire every domain/path scope that
        // could have matched this URL, including host-only and parent-domain cookies.
        val domains = buildList {
            add("")
            var domain = url.host
            val root = url.topPrivateDomain() ?: domain
            add(domain)
            while (domain != root && '.' in domain) {
                domain = domain.substringAfter('.')
                add(domain)
            }
        }
        val paths = buildSet {
            add("/")
            val path = url.encodedPath
            add(path)
            path.indices.filter { path[it] == '/' }.forEach { index ->
                if (index > 0) add(path.substring(0, index))
                add(path.substring(0, index + 1))
            }
        }
        names.forEach { name ->
            domains.forEach { domain ->
                paths.forEach { path ->
                    val scope = if (domain.isEmpty()) "" else "; Domain=$domain"
                    val secure = if (url.isHttps) "; Secure" else ""
                    manager.setCookie(urlString, "$name=; Max-Age=$maxAge; Path=$path$scope$secure")
                }
            }
        }
        manager.flush()
        return names.size
    }

    fun removeAll() {
        manager?.removeAllCookies {}
    }
}
