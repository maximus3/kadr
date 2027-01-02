package dev.frame.app

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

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

fun Video.checkpoint(at: Long, length: Long, ended: Boolean): Video {
    val done = ended || nearEnd(at, length)
    return copy(position = if (done) 0 else resumeAt(at, length), duration = length,
        watched = done, media = siteMedia(), lineup = emptyList(), streams = emptyList())
}

fun Video.atQuality(source: Source, at: Long): Video {
    val ref = requireNotNull(siteMedia())
    val plan = series?.copy(quality = source.quality)
    val name = plan?.name ?: title.replace(" · ${ref.quality} · ", " · ${source.quality} · ")
    return copy(url = source.url, position = at, title = name, series = plan,
        media = ref.copy(quality = source.quality), watched = false)
}

fun Video.titleInfo() = titleInfo(title, siteMedia(), series?.title)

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
    val points = history.mapIndexed { i, video ->
        val info = index.get(video)
        val ep = if (info.serial) Episode(info.season.toString(),info.number.toString()) else null
        WatchPoint(i,index.group(video),ep,video.watched,video.position)
    }
    for (point in continueHeads(points)) {
        val local = byTitle[point.group].orEmpty()
        val head = history[point.index]
        val matching = local.filter { it.samePlayback(head) }
        val preferred = matching.firstOrNull { index.get(it).quality == index.get(head).quality }
            ?: matching.firstOrNull()
        if (point.episode == null) {
            if (preferred != null) result.add(preferred.withProgress(head))
            else if (!head.url.startsWith("kadr:")) result.add(head.reopen())
            continue
        }
        val ref = head.siteMedia()
        if (!head.watched) {
            val part = index.get(head).part
            val file = preferred ?: local.find {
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
            val plan = head.series.copy(episode = requireNotNull(ref.next))
            result.add(Video("", plan.name, series = plan, media = ref.copy(episode = ref.next, next = null)))
        }
    }
    return result
}
