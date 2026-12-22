package dev.frame.app

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private data class EpisodeKey(
    val series: String, val season: Int, val number: Int, val voice: String, val quality: String
)

private val markers = listOf(
    Regex("""(?:^| )s(\d{1,3}) *e(\d{1,4})(?= |$)"""),
    Regex("""(?:^| )(\d{1,3}) *[xх] *(\d{1,4})(?= |$)"""),
    Regex("""(?:^| )(?:сезон|season) *(\d{1,3}) *(?:серия|episode) *(\d{1,4})(?= |$)"""),
    Regex("""(?:^| )(\d{1,3}) *сезон (\d{1,4}) *серия(?= |$)""")
)
private val resolution = Regex("""(?:^| )(\d{3,4}p|[48]k)(?= |$)""")

// Managed episodes carry canonical IDs. Only infer an episode from a file name
// when both the season and the episode are explicitly marked.
private fun Video.episodeKey(): EpisodeKey? {
    if (url.startsWith("kadr:")) {
        val uri = url.replaceFirst("kadr:", "https:").toHttpUrlOrNull() ?: return null
        if (uri.host != "episode") return null
        return EpisodeKey(uri.queryParameter("page") ?: return null,
            uri.queryParameter("season")?.toIntOrNull() ?: return null,
            uri.queryParameter("episode")?.toIntOrNull() ?: return null,
            uri.queryParameter("voice") ?: return null, uri.queryParameter("quality").orEmpty())
    }
    val name = titleKey(title)
    val match = markers.firstNotNullOfOrNull { it.find(name) } ?: return null
    val series = name.take(match.range.first).trim().ifEmpty { return null }
    val tail = name.drop(match.range.last + 1).trim()
    return EpisodeKey(series, match.groupValues[1].toInt(), match.groupValues[2].toInt(),
        tail.replace(resolution, "").trim(), resolution.find(tail)?.groupValues?.get(1).orEmpty())
}

// Keep standalone films and series groups in their original (newest first) order.
fun <T> List<T>.inViewingOrder(video: (T) -> Video): List<T> {
    val groups = linkedMapOf<String, MutableList<Pair<T, EpisodeKey?>>>()
    forEachIndexed { index, item ->
        val key = video(item).episodeKey()
        val group = if (key == null) "single:$index" else "series:" + key.series
        groups.getOrPut(group) { mutableListOf() }.add(item to key)
    }
    return groups.values.flatMap { group ->
        group.sortedWith(compareBy({ it.second?.season }, { it.second?.number })).map { it.first }
    }
}

fun Video.nextOffline(ready: List<Video>): Video? {
    val key = episodeKey() ?: return null
    return ready.firstOrNull {
        val other = it.episodeKey()
        other != null && other.series == key.series && other.season == key.season &&
            other.number == key.number + 1 && other.voice == key.voice && other.quality == key.quality
    }
}

fun Episode.following(available: List<Episode>): Episode? {
    val s = season.toIntOrNull() ?: return null
    val n = number.toIntOrNull() ?: return null
    if (available.none { it.season.toIntOrNull() == s && it.number.toIntOrNull() == n }) return null
    val later = available.filter { it.season.toIntOrNull() == s && (it.number.toIntOrNull() ?: 0) > n }
    // A missing episode is a gap, not a season finale.
    if (later.isNotEmpty()) return later.find { it.number.toIntOrNull() == n + 1 }
    return available.find { it.season.toIntOrNull() == s + 1 && it.number.toIntOrNull() == 1 }
}

data class UpNext(val title: String, val open: suspend () -> Video)

suspend fun Frame.upNext(current: Video, ready: List<Video>): UpNext? {
    val plan = current.series
    if (plan == null) {
        val file = current.nextOffline(ready) ?: return null
        return UpNext(file.title) { file }
    }
    // Never persist the page HTML, session fields or a future stream URL.
    val lineup = current.lineup.ifEmpty {
        val page = details(plan.page)
        val voice = page.voices.find { it.id == plan.voiceId } ?: throw SiteMessage("Озвучка недоступна.")
        episodeList(page, voice)
    }
    val next = plan.copy(episode = plan.episode.following(lineup) ?: return null)
    return UpNext(next.name) {
        val page = details(next.page)
        val voice = page.voices.find { it.id == next.voiceId } ?: throw SiteMessage("Озвучка недоступна.")
        val source = sources(page, voice, next.episode).exactQuality(next.quality)
            ?: throw SiteMessage("У следующей серии нет качества " + next.quality + ". Выберите другое в карточке.")
        Video(source.url, next.name, series = next, lineup = lineup)
    }
}
