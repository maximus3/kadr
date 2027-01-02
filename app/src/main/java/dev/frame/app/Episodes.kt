@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.frame.app

import androidx.media3.exoplayer.offline.Download
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun <T> List<T>.inViewingOrder(video: (T) -> Video): List<T> {
    val index = TitleIndex(map(video))
    return groupBy { index.group(video(it)) }.values.flatMap { group ->
        group.sortedWith(compareBy({ index.get(video(it)).season }, { index.get(video(it)).number }))
    }
}

data class UpNext(val title: String, val open: suspend () -> Video)

suspend fun Frame.resolveStream(video: Video): Video {
    val ref = video.siteMedia() ?: throw SiteMessage("Откройте карточку заново.")
    val page = details(ref.page)
    val voice = page.voices.find { it.id == ref.voice } ?: throw SiteMessage("Озвучка недоступна.")
    val list = if (ref.episode == null) emptyList() else video.lineup.ifEmpty { episodeList(page, voice) }
    if (ref.episode != null && ref.episode !in list) throw SiteMessage("Серия больше не доступна в этой озвучке.")
    val options = sources(page, voice, ref.episode).distinctBy { it.quality }
    val source = options.exactQuality(ref.quality) ?: options.firstOrNull()
        ?: throw SiteMessage("Нет доступных источников для этой озвучки.")
    return video.copy(lineup = list, streams = options,
        media = ref.copy(post = page.id, next = ref.episode?.following(list))).atQuality(source, video.position)
}

suspend fun Frame.upNext(current: Video): UpNext? {
    val plan = current.series
    if (plan == null) {
        if (!current.titleInfo().serial) return null
        // Refresh at the end of playback. The last visible library list can be stale
        // after a cold start, a background download or a change to the files on disk.
        val jobs = downloads().filter { it.state == Download.STATE_COMPLETED }
        val files = deviceFiles()
        val file = withContext(Dispatchers.Default) {
            val available = jobs.map { store.enrich(it.video) } + untracked(files, jobs).map { it.video }
            current.nextOffline(available)
        } ?: return null
        return UpNext(file.title) { file }
    }
    val ep = current.siteMedia()?.next ?: plan.episode.following(current.lineup) ?: return null
    val next = plan.copy(episode = ep)
    val target = Video("", next.name, series = next, lineup = current.lineup, media = next.siteRef())
    return UpNext(next.name) { resolveStream(target) }
}
