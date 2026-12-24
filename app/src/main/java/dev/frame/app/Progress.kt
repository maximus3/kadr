package dev.frame.app

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Only catalogue entries and our download descriptors can supply a server identity.
// File-name guesses are for the local library only.
data class SiteMedia(val page: String, val post: String, val voice: String, val episode: Episode? = null,
                     val next: Episode? = null, val quality: String = "") {
    val identity get() = page.substringBefore('#').substringBefore('?').trimEnd('/')
}

fun String.postNumber() = secure(this)?.pathSegments?.lastOrNull()?.substringBefore('-')
    ?.takeIf { it.toLongOrNull()?.let { n -> n > 0 } == true }.orEmpty()

fun Video.siteMedia(): SiteMedia? {
    media?.let { return it }
    series?.let {
        return SiteMedia(it.page, it.page.postNumber(), it.voiceId, it.episode,
            it.episode.following(lineup), it.quality)
    }
    if (!url.startsWith("kadr:")) return null
    val uri = url.replaceFirst("kadr:", "https:").toHttpUrlOrNull() ?: return null
    if (uri.host != "episode") return null
    val page = uri.queryParameter("page") ?: return null
    return SiteMedia(page, page.postNumber(), uri.queryParameter("voice") ?: return null,
        Episode(uri.queryParameter("season") ?: return null, uri.queryParameter("episode") ?: return null),
        quality = uri.queryParameter("quality").orEmpty())
}

fun nearEnd(position: Long, duration: Long) =
    duration > 0 && position > 0 && duration - position <= minOf(60_000L, duration / 5)

fun Video.checkpoint(at: Long, length: Long, ended: Boolean): Video {
    val done = ended || nearEnd(at, length)
    return copy(position = if (done) 0 else resumeAt(at, length), duration = length,
        watched = done, media = siteMedia(), lineup = emptyList())
}

private val marker = Regex(
    """(?i)(?:^|[^\p{L}\d])(?:s\s*(\d{1,3})[\s._-]*e\s*(\d{1,4})|(\d{1,3})\s*[xх]\s*(\d{1,4})|(?:сезон|season)[\s.:_-]*(\d{1,3})[\s.,:_-]*(?:серия|episode)[\s.:_-]*(\d{1,4})|(\d{1,3})[\s._-]*сезон[\s.,:_-]+(\d{1,4})[\s._-]*серия)(?![\p{L}\d])"""
)
private val resolution = Regex("""(?:^| )(\d{3,4}p|[48]k)(?= |$)""")
private val videoExt = Regex("""(?i)\.(mp4|m4v|mov|webm|mkv|avi|ts|flv|wmv|3gp)$""")

data class TitleInfo(val name: String, val page: String?, val season: Int?, val number: Int?,
                     val voice: String, val quality: String) {
    val serial get() = season != null && number != null
    val label get() = if (serial) "Сезон $season  ·  Серия $number" else "Фильм"
    val alias get() = (if (serial) "series:" else "film:") + titleKey(name)
    val part get() = (season ?: 0) to (number ?: 0)
}

fun Video.titleInfo(): TitleInfo {
    val ref = siteMedia()
    val base = title.replace(videoExt, "")
    val match = if (ref == null || ref.episode != null) marker.find(base) else null
    val values = match?.groupValues?.drop(1)?.filter { it.isNotBlank() }.orEmpty()
    val name = series?.title ?: (if (match != null) base.take(match.range.first) else base.substringBefore(" · "))
        .trim(' ', '·', '.', '_', '-', '[', '(').ifEmpty { base }
    val suffix = if (match != null) titleKey(base.drop(match.range.last + 1)) else ""
    return TitleInfo(name, ref?.identity, (ref?.episode?.season ?: values.getOrNull(0))?.toIntOrNull(),
        (ref?.episode?.number ?: values.getOrNull(1))?.toIntOrNull(),
        ref?.voice ?: suffix.replace(resolution, "").trim(),
        ref?.quality?.lowercase() ?: resolution.find(suffix)?.groupValues?.get(1).orEmpty())
}

// Merge old files with managed copies only when a title points to a single catalogue page.
class TitleIndex(videos: List<Video>) {
    private val info = videos.associateWith { it.titleInfo() }
    private val pages = info.values.filter { it.page != null }.groupBy { it.alias }
        .mapValues { (_, entries) -> entries.map { it.page }.distinct().singleOrNull() }
    fun get(v: Video) = info[v] ?: v.titleInfo()
    fun group(v: Video): String {
        val t = get(v)
        return t.page ?: pages[t.alias] ?: t.alias
    }
}

fun Video.nextOffline(ready: List<Video>): Video? {
    val index = TitleIndex(ready + this)
    val current = index.get(this)
    if (!current.serial) return null
    val next = siteMedia()?.next
    val expected = if (next != null) next.season.toIntOrNull() to next.number.toIntOrNull()
        else current.season to (current.number!! + 1)
    val candidates = ready.filter { index.group(it) == index.group(this) && index.get(it).part == expected }
    val same = candidates.filter { index.get(it).voice == current.voice }
    return same.firstOrNull { index.get(it).quality == current.quality }
        // A sole local copy may have a different resolution. Never guess between different versions.
        ?: same.singleOrNull()?.takeIf { candidates.size == 1 }
        ?: candidates.singleOrNull()?.takeIf { candidate ->
            // The old filename lacks the numeric translator ID. Compare printed voice labels.
            val other = index.get(candidate)
            (current.page == null) != (other.page == null) &&
                titleKey(title.substringAfterLast(" · ", "")) == titleKey(candidate.title.substringAfterLast(" · ", ""))
        }
}

fun Video.withProgress(previous: Video?) = if (previous == null) this else
    copy(position = previous.position, duration = previous.duration, watched = previous.watched)

fun Video.reopen(): Video {
    val ref = siteMedia()
    // Resolve a fresh stream on tap. A stored CDN link may already have expired.
    return if (ref != null && !local && !url.startsWith("kadr:") && !downloaded)
        copy(url = "", media = ref) else this
}

fun continueWatching(history: List<Video>, ready: List<Video>): List<Video> {
    val index = TitleIndex(history + ready)
    val byTitle = ready.groupBy(index::group)
    val result = mutableListOf<Video>()
    for ((id, entries) in history.groupBy(index::group)) {
        val local = byTitle[id].orEmpty()
        val first = entries.first()
        if (!index.get(first).serial) {
            // Different movie files have independent positions.
            entries.filter { !it.watched && it.position > 0 }.forEach { movie ->
                val copy = local.find { it.samePlayback(movie) }
                if (copy != null) result.add(copy.withProgress(movie))
                else if (!movie.url.startsWith("kadr:")) result.add(movie.reopen())
            }
            continue
        }
        // Never fall back to an older unfinished episode when the newest one is complete.
        val head = entries.maxWithOrNull(compareBy({ index.get(it).season }, { index.get(it).number }))!!
        val ref = head.siteMedia()
        if (!head.watched) {
            val part = index.get(head).part
            val file = local.find { it.samePlayback(head) } ?: local.find {
                val other = index.get(it)
                other.part == part && other.voice == index.get(head).voice && other.quality == index.get(head).quality
            }
            if (file != null) result.add(file.withProgress(head))
            else if (!head.url.startsWith("kadr:")) result.add(head.reopen())
            continue
        }
        val follow = head.nextOffline(local)
        if (follow != null) result.add(follow)
        else if (ref?.next != null && head.series != null) {
            val plan = head.series.copy(episode = ref.next)
            result.add(Video("", plan.name, series = plan, media = ref.copy(episode = ref.next, next = null)))
        }
    }
    return result
}
