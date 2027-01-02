@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package dev.frame.app

import com.fleeksoft.ksoup.Ksoup
import kotlin.io.encoding.Base64

data class Voice(val id: String, val name: String, val flags: Map<String, String> = emptyMap())
data class Episode(val season: String, val number: String)
data class Source(val quality: String, val url: String)
data class Details(
    val title: String, val cover: String?, val summary: String, val meta: String,
    val id: String, val url: String, val favs: String, val voices: List<Voice>,
    val voice: String, val serial: Boolean, val episodes: List<Episode>,
    val active: Episode?, val initial: List<Source>,
    val ratings: List<FilmRating> = emptyList(), val facts: List<FilmFact> = emptyList(),
    val parts: List<FilmPart> = emptyList()
)
class PageError(val reason: String, val login: Boolean = false) : Exception(reason)

private val event = Regex("""initCDN(Series|Movies)Events\s*\(\s*['"]?(\d+)['"]?\s*,\s*['"]?(\d+)['"]?(?:\s*,\s*['"]?(\d+)['"]?\s*,\s*['"]?(\d+))?""")
private val streamField = Regex("""["']streams["']\s*:\s*"([^"]*)"""")
private val digits = Regex("""\d+""")
private fun String.number() = takeIf { digits.matches(it) }.orEmpty()
private fun episodeOf(item: com.fleeksoft.ksoup.nodes.Element): Episode? {
    val season = item.attr("data-season_id").number().ifBlank {
        item.closest("[id^=simple-episodes-list-]")?.id()?.substringAfterLast('-')?.number().orEmpty()
    }
    val ep = item.attr("data-episode_id").number()
    return if (season.isNotEmpty() && ep.isNotEmpty()) Episode(season, ep) else null
}

@Throws(Exception::class)
fun episodesOf(html: String): List<Episode> = Ksoup.parseBodyFragment(html)
    .select("[data-episode_id]").mapNotNull(::episodeOf).distinct()

@Throws(Exception::class)
fun parseDetails(html: String, url: String): Details {
    val doc = Ksoup.parse(html, url)
    val title = doc.selectFirst(".b-post__title h1, h1[itemprop=name]")?.text()
        ?: doc.selectFirst("meta[property=og:title]")?.attr("content") ?: doc.selectFirst("h1")?.text()
    if (doc.selectFirst("form#loginForm input[name=login_password]") != null && doc.selectFirst(".b-post__title") == null)
        throw PageError("Войдите на сайт, чтобы открыть карточку.", true)
    if (title.isNullOrBlank()) throw PageError("Сайт не вернул карточку фильма.")
    val cover = listOf(doc.selectFirst(".b-sidecover img")?.absUrl("src"),
        doc.selectFirst("meta[property=og:image]")?.absUrl("content"), doc.selectFirst(".b-sidecover a")?.absUrl("href"))
        .firstNotNullOfOrNull { it?.let(::validatedUrl)?.toString() }
    val found = event.find(html)
    val args = found?.groupValues.orEmpty()
    val elements = doc.select(".b-translator__item[data-translator_id]")
    val id = args.getOrNull(2) ?: elements.firstOrNull()?.attr("data-id")?.number()?.takeIf { it.isNotBlank() }
        ?: doc.selectFirst("#post_id, input[name=post_id]")?.attr("value")?.number()?.takeIf { it.isNotBlank() }
        ?: validatedUrl(url)?.substringBefore("?")?.substringAfterLast("/")?.substringBefore('-')?.number().orEmpty()
    val voices = elements.mapNotNull { item ->
        val tid = item.attr("data-translator_id").number()
        if (tid.isBlank()) return@mapNotNull null
        val label = item.attr("title").ifBlank { item.text() }.ifBlank { "Озвучка $tid" }
        Voice(tid, label, listOf("camrip","ads","director").associate {
            "is_$it" to item.attr("data-$it").number().ifBlank { "0" }
        })
    }.distinctBy { it.id }.ifEmpty { listOf(Voice(args.getOrNull(3).orEmpty(), "Основная")) }
    val current = elements.firstOrNull { it.hasClass("active") }?.attr("data-translator_id") ?: args.getOrNull(3)
    val activeVoice = voices.firstOrNull { it.id == current } ?: voices.first()
    val rows = doc.select("[data-episode_id]")
    val episodes = rows.mapNotNull(::episodeOf).distinct()
    val serial = args.getOrNull(1) == "Series" || episodes.isNotEmpty() ||
        doc.selectFirst("meta[property=og:type]")?.attr("content") in listOf("video.tv_show","video.episode")
    val active = rows.firstOrNull { it.hasClass("active") }?.let(::episodeOf)
        ?: if (serial && !args.getOrNull(5).isNullOrEmpty()) Episode(args[4], args[5]) else null
    val summary = doc.selectFirst(".b-post__description_text")?.text().orEmpty()
        .ifBlank { doc.selectFirst("[itemprop=description]")?.text().orEmpty() }
        .ifBlank { doc.selectFirst("meta[property=og:description], meta[name=description]")?.attr("content").orEmpty() }
    val meta = doc.selectFirst(".b-post__origtitle")?.text().orEmpty()
    val init = if (found != null) streamField.find(html, found.range.last + 1)?.groupValues?.get(1) else null
    val inline = init?.let { parseSources(it.replace("\\/","/")) }.orEmpty()
    val options = doc.select("#player video source[src], #player video[src], .b-player video source[src], .b-player video[src]").mapNotNull {
        val link = it.absUrl("src")
        if (mediaFormat(link) != null) Source(it.attr("label").ifBlank { "Авто" }, link) else null
    }
    return Details(heading(title), cover, summary, meta, id, url,
        doc.selectFirst("#ctrl_favs, input[name=favs]")?.attr("value").orEmpty(),
        voices, activeVoice.id, serial, episodes, active, inline.ifEmpty { options },
        doc.filmRatings(), doc.filmFacts(), doc.filmParts(url,heading(title)))
}

private val quality = Regex("""\[([^\[\]]{1,40})\]""")
private val separators = listOf("$$!!@$$@^!@#$$@", "@@@@@!##!^^^", "####^!!##!@@", "^^^!@##!!##", "$$#!!@#!@##")
    .map { "//_//" + Base64.encode(it.encodeToByteArray()) }

// Site playlists may be plain strings or a tagged Base64 list with separators.
fun parseSources(raw: String): List<Source> {
    val value = raw.trim().replace("\\/", "/")
    val text = if (value.startsWith("#") && value.length > 2) {
        val body = separators.fold(value.drop(2)) { s, delimiter -> s.replace(delimiter, "") }
        runCatching { Base64.decode(body).decodeToString() }.getOrNull() ?: return emptyList()
    } else value
    val labels = quality.findAll(text).toList()
    if (labels.isEmpty()) return validatedUrl(text)?.let { listOf(Source("Авто", it.toString())) }.orEmpty()
    return labels.flatMapIndexed { index, match ->
        val chunk = text.substring(match.range.last + 1, labels.getOrNull(index + 1)?.range?.first ?: text.length)
        chunk.trim().trimEnd(',').split(" or ").mapNotNull { part ->
            val url = validatedUrl(part.trim().removePrefix("#EXT-X-STREAM-INF:")) ?: return@mapNotNull null
            Source(match.groupValues[1].trim(), url.toString())
        }
    }.distinctBy { it.url }.sortedWith(compareByDescending<Source> {
        digits.find(it.quality)?.value?.toIntOrNull() ?: 0
    }.thenBy { mediaFormat(it.url) == "HLS" })
}

fun selection(d: Details, v: Voice, ep: Episode?) = requestFields(d.id, d.favs, d.serial, v, ep)

fun requestFields(post: String, favs: String, serial: Boolean, v: Voice, ep: Episode?): Map<String,String> = buildMap {
    put("id", post)
    put("translator_id", v.id)
    put("favs", favs)
    if (!serial) {
        put("action", "get_movie")
        putAll(v.flags)
    } else if (ep == null) put("action", "get_episodes")
    else {
        put("action", "get_stream")
        put("season", ep.season)
        put("episode", ep.number)
    }
}
