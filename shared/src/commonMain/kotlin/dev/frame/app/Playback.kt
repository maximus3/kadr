package dev.frame.app

// Only catalogue entries and our download descriptors can supply a server identity.
// File-name guesses are for the local library only.
data class SiteMedia(val page: String, val post: String, val voice: String, val episode: Episode? = null,
                     val next: Episode? = null, val quality: String = "") {
    val identity get() = page.substringBefore('#').substringBefore('?').trimEnd('/')
    // Resolution and signed stream URLs may change mid-session. The cut and
    // episode identify the timeline, independently of the download identifier.
    val playbackKey get() = listOf("catalog", identity, voice, episode?.season.orEmpty(),
        episode?.number.orEmpty()).joinToString("|")
}

fun nearEnd(position: Long, duration: Long) =
    duration > 0 && position > 0 && duration - position <= minOf(60_000L, duration / 5)

// The queue contains catalogue IDs and timestamps only, never cookies, filenames or CDN URLs.
fun playbackFields(ref: SiteMedia, position: Long, duration: Long): Map<String, String>? {
    if (duration <= 0 || position <= 0) return null
    val episode = ref.episode
    fun valid(value: String) = (value.toLongOrNull() ?: 0) > 0
    if (!valid(ref.post) || !valid(ref.voice)) return null
    if (episode != null && (!valid(episode.season) || !valid(episode.number))) return null
    return mapOf("post_id" to ref.post, "translator_id" to ref.voice,
        "season" to (episode?.season ?: "0"), "episode" to (episode?.number ?: "0"),
        "current_time" to (position.coerceAtMost(duration) / 1000.0).toString(),
        "duration" to (duration / 1000.0).toString())
}

private val marker = Regex(
    """(?i)(?:^|[^a-zA-Zа-яА-ЯёЁ\d])(?:s\s*(\d{1,3})[\s._-]*e\s*(\d{1,4})|(\d{1,3})\s*[xх]\s*(\d{1,4})|(?:сезон|season)[\s.:_-]*(\d{1,3})[\s.,:_-]*(?:серия|episode)[\s.:_-]*(\d{1,4})|(\d{1,3})[\s._-]*сезон[\s.,:_-]+(\d{1,4})[\s._-]*серия)(?![a-zA-Zа-яА-ЯёЁ\d])"""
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

fun titleInfo(title: String, ref: SiteMedia?, seriesName: String?): TitleInfo {
    val base = title.replace(videoExt, "")
    val match = if (ref == null || ref.episode != null) marker.find(base) else null
    val values = match?.groupValues?.drop(1)?.filter { it.isNotBlank() }.orEmpty()
    val name = seriesName ?: (if (match != null) base.take(match.range.first) else base.substringBefore(" · "))
        .trim(' ', '·', '.', '_', '-', '[', '(').ifEmpty { base }
    val suffix = if (match != null) titleKey(base.drop(match.range.last + 1)) else ""
    return TitleInfo(name, ref?.identity, (ref?.episode?.season ?: values.getOrNull(0))?.toIntOrNull(),
        (ref?.episode?.number ?: values.getOrNull(1))?.toIntOrNull(),
        ref?.voice ?: suffix.replace(resolution, "").trim(),
        ref?.quality?.lowercase() ?: resolution.find(suffix)?.groupValues?.get(1).orEmpty())
}


data class WatchPoint(val index: Int, val group: String, val episode: Episode?, val watched: Boolean, val position: Long)

// Input order is most recently played first. Keep each movie's progress,
// but use only the furthest episode of a show, even when it is finished.
fun continueHeads(history: List<WatchPoint>): List<WatchPoint> {
    val result = mutableListOf<WatchPoint>()
    val shows = mutableMapOf<String, Int>()
    val order = compareBy<WatchPoint>({ it.episode?.season?.toIntOrNull() }, { it.episode?.number?.toIntOrNull() })
    for (point in history) {
        if (point.episode == null) {
            if (!point.watched && point.position > 0) result.add(point)
        } else {
            val slot = shows.getOrPut(point.group) { result.size }
            if (slot == result.size) result.add(point)
            else if (order.compare(point,result[slot]) > 0) result[slot] = point
        }
    }
    return result
}
