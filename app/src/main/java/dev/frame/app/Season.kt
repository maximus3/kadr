package dev.frame.app

import okhttp3.HttpUrl.Companion.toHttpUrl

fun Episode.code() = "S${season.padStart(2, '0')}E${number.padStart(2, '0')}"

data class EpisodePlan(
    val page: String, val title: String, val voiceId: String, val voiceName: String,
    val quality: String, val episode: Episode, val post: String = "", val following: Episode? = null
) {
    fun siteRef() = SiteMedia(page, post.ifEmpty { page.postNumber() }, voiceId, episode, following, quality)

    val name get() = listOf(title, episode.code(), quality, voiceName).joinToString(" · ")

    // Media3 stores this local identifier in its index. Resolve a fresh CDN link
    // when the worker actually starts, even if the device was offline for days.
    fun descriptor(): String {
        val pageUrl = page.toHttpUrl().newBuilder().fragment(null).build()
        return "https://episode/".toHttpUrl().newBuilder()
            .addQueryParameter("page", pageUrl.toString())
            .addQueryParameter("voice", voiceId)
            .addQueryParameter("quality", quality.trim().lowercase())
            .addQueryParameter("season", episode.season)
            .addQueryParameter("episode", episode.number)
            .build().toString().replaceFirst("https:", "kadr:")
    }
}

fun seasonPlan(
    details: Details, voice: Voice, quality: String, season: String,
    available: List<Episode>, selected: Set<String>
): List<EpisodePlan> = available.asSequence()
    .filter { it.season == season && it.number in selected }
    .distinct()
    .sortedBy { it.number.toIntOrNull() ?: Int.MAX_VALUE }
    .map { EpisodePlan(details.url, details.title, voice.id, voice.name, quality, it, details.id, it.following(available)) }
    .toList()

fun List<Source>.exactQuality(quality: String) = firstOrNull {
    it.quality.trim().equals(quality.trim(), ignoreCase = true)
}

fun List<EpisodePlan>.excludingKnown(existing: Set<String>, titles: Set<String>) =
    distinctBy { it.descriptor() }.filterNot { it.descriptor() in existing || it.name in titles }
