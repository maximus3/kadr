package dev.frame.app

import com.fleeksoft.ksoup.Ksoup

internal expect fun validatedUrl(input: String): String?

private fun onSite(url: String, site: String) =
    site.isNotEmpty() && validatedUrl(url)?.startsWith("$site/") == true

data class Film(val title: String, val url: String, val cover: String?, val info: String)

private fun cards(doc: com.fleeksoft.ksoup.nodes.Document, site: String): List<Film> =
    doc.select(".b-content__inline_item").mapNotNull { item ->
        val link = item.selectFirst(".b-content__inline_item-link a") ?: return@mapNotNull null
        val title = link.text().trim()
        val url = link.absUrl("href")
        if (title.isBlank() || !onSite(url, site)) return@mapNotNull null
        val img = item.selectFirst("img")
        val cover = listOf("data-src", "data-original", "src").firstNotNullOfOrNull {
            img?.absUrl(it)?.let(::validatedUrl)?.toString()
        }
        Film(title, url, cover, item.selectFirst(".b-content__inline_item-link div")?.text().orEmpty())
    }.distinctBy { it.url }

fun resumeAt(position: Long, duration: Long) =
    if (position < 1000 || (duration > 0 && duration - position < 1500)) 0 else position

data class Folder(val name: String, val url: String)
data class Catalog(
    val films: List<Film>, val login: Boolean,
    val folders: List<Folder> = emptyList(), val next: String? = null
)

@Throws(Exception::class)
fun catalogPage(html: String, site: String, url: String = "$site/"): Catalog {
    val doc = Ksoup.parse(html, url)
    val folders = doc.select("a.b-favorites_content__cats_list_link").mapNotNull { a ->
        val link = a.absUrl("href")
        val name = a.selectFirst(".name")?.text() ?: a.text()
        if (onSite(link, site) && name.isNotBlank()) Folder(name, link) else null
    }.distinctBy { it.url }
    val saved = doc.select(".b-videosaves__list_item").mapNotNull { item ->
        val a = item.selectFirst(".title a") ?: return@mapNotNull null
        val link = a.absUrl("href")
        if (!onSite(link, site) || a.text().isBlank()) return@mapNotNull null
        val info = item.select(".title small, .info, .date").eachText().joinToString(" · ")
        Film(a.text(), link, item.selectFirst("img")?.absUrl("src")?.let(::validatedUrl)?.toString(), info)
    }
    val films = saved.ifEmpty { cards(doc, site) }
    val login = films.isEmpty() && doc.selectFirst("form#loginForm input[name=login_password]") != null
    val next = doc.selectFirst("a[rel=next], .b-navigation__next a, a.b-navigation__next, .b-navigation .current + a")
        ?.absUrl("href")?.takeIf { onSite(it, site) && it != url }
    return Catalog(films, login, folders, next)
}


private val extension = Regex("""(?i)\.(mp4|m4v|mov|webm|mkv|avi|ts|flv|wmv|3gp)$""")
private val suffix = Regex("""(?i)^(?:19\d{2}|20\d{2}|\d{3,4}p?|[48]k|авто|auto|hd|fullhd|uhd|hdr|web|webrip|bluray|bdrip|dvdrip|h26[45]|x26[45]|hdrezka|резка|дубляж|озвучка|season|episode|сезон|серия|s\d{1,3}(?:e\d{1,4})?|e\d{1,4}|\d{1,3} (?:сезон|серия|серии)|[a-z0-9]{12,})(?: |$)""")
private val headingSuffix = Regex("""(?i)\s+(?:смотреть онлайн|на HDrezka|[|–—-] HDrezka).*""")

fun heading(raw: String) = raw.replace(headingSuffix, "").trim()
fun titleKey(value: String) = heading(value).replace(extension, "").lowercase().replace('ё','е')
    .map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter(String::isNotEmpty).joinToString(" ")

// Prefix matches require a recognizable metadata boundary. Never treat "Дюна 2" as "Дюна".
fun sameTitle(key: String, candidate: String): Boolean {
    if (key.isEmpty()) return false
    if (key == candidate) return true
    if (!candidate.startsWith("$key ")) return false
    return suffix.containsMatchIn(candidate.drop(key.length + 1))
}

fun returnToApp(sawLogin: Boolean, loginVisible: Boolean, accountPage: Boolean, sameSite: Boolean) =
    sawLogin && !loginVisible && accountPage && sameSite
