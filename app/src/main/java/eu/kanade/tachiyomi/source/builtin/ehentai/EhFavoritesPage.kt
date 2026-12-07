package eu.kanade.tachiyomi.source.builtin.ehentai

import com.ehapi.parser.EhParser
import eu.kanade.tachiyomi.source.model.SManga
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup

internal data class EhFavoritesPage(val mangas: List<SManga>, val nextUrl: String?)

internal fun parseEhFavoritesPage(html: String, pageUrl: String): EhFavoritesPage {
    val doc = Jsoup.parse(html, pageUrl)
    check(doc.selectFirst("#loginform, form[action*='login']") == null) { "E-Hentai login expired" }
    check(!doc.text().contains("Your IP address has been", ignoreCase = true)) { "E-Hentai access restricted" }
    val links = doc.select(".itg a[href*='/g/'], div.gl1t a[href*='/g/']")
    val mangas = links.mapNotNull { link ->
        val (gid, token) = EhParser.extractGidAndToken(link.attr("href"))
            ?: error("Invalid E-Hentai favorite identity")
        check(gid > 0) { "Invalid E-Hentai favorite identity" }
        val row = link.parents().firstOrNull { it.tagName() == "tr" || it.hasClass("gl1t") } ?: link
        val title = link.selectFirst(".glink")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: link.text().trim().takeIf { it.isNotBlank() }
            ?: return@mapNotNull null // A separate thumbnail anchor may precede the title anchor.
        SManga.create().apply {
            url = "/comic/${gid}_$token"
            this.title = title
            thumbnail_url = row.selectFirst("img")?.let { image ->
                pageUrl.toHttpUrl().resolve(image.attr("data-src").ifBlank { image.attr("src") })?.toString()
            }
            status = SManga.COMPLETED
        }
    }.distinctBy { it.url }
    val identities = links.map { link ->
        val (gid, token) = checkNotNull(EhParser.extractGidAndToken(link.attr("href")))
        "/comic/${gid}_$token"
    }.toSet()
    check(mangas.map { it.url }.toSet() == identities) { "Incomplete E-Hentai favorites list" }
    val explicitEmpty = doc.select("p").any {
        it.text().trim().matches(
            Regex(
                "(?:No hits(?: found)?|You do not have any favorites|You have no favorites)[.!]?",
                RegexOption.IGNORE_CASE,
            ),
        )
    }
    check(mangas.isNotEmpty() || explicitEmpty) { "E-Hentai favorites unavailable; invalid response" }
    val nextLink = doc.selectFirst("a#dnext[href], a#unext[href]")
        ?: doc.selectFirst("table.ptt")?.select("td")?.lastOrNull()?.selectFirst("a[href]")
    val nextUrl = nextLink?.let { link ->
        val current = pageUrl.toHttpUrl()
        val next = checkNotNull(current.resolve(link.attr("href"))) { "Invalid E-Hentai favorites cursor" }
        check(
            next.scheme == current.scheme && next.host == current.host && next.port == current.port &&
                next.encodedPath == current.encodedPath && next != current,
        ) { "Invalid E-Hentai favorites cursor" }
        next.toString()
    }
    check(mangas.isNotEmpty() || nextUrl == null) { "Empty E-Hentai favorites page has a next cursor" }
    return EhFavoritesPage(mangas, nextUrl)
}
