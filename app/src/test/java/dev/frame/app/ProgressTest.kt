package dev.frame.app

import org.junit.Assert.*
import org.junit.Test

class ProgressTest {
    private fun file(name: String) = Video("content://files/$name", "$name.mp4")
    private fun episode(n: Int) = file("Orbit.S1E$n")
    private val page = "https://example.org/series/55-orbit.html"
    private val ref = SiteMedia(page, "55", "7", Episode("1","8"), Episode("1","9"), "720p")
    private val plan = EpisodePlan(page, "Orbit", "7", "Дубляж", "720p", Episode("1","8"))
    private val length = 1_800_000L
    private fun partial(v: Video) = v.checkpoint(98_000, length, false)
    private fun watched(v: Video) = v.checkpoint(length - 30_000, length, false)

    @Test fun changingQualityKeepsTimelineAndDownloadIdsSeparate() {
        val links = listOf(Source("1080p","https://cdn.test/high.mp4"), Source("720p","https://cdn.test/low.mp4"))
        val movie = Video(links.last().url, "Orbit · 720p · Дубляж", media = ref.copy(episode = null), streams = links)
        val high = movie.atQuality(links.first(), 87_654)
        assertEquals(87_654L, high.position)
        assertEquals("Orbit · 1080p · Дубляж", high.title)
        assertEquals(movie.historyId, high.historyId)
        assertNotEquals(movie.id, high.id)
        assertTrue(movie.samePlayback(high.copy(downloaded = true)))
        assertFalse(movie.samePlayback(high.copy(media = ref.copy(voice = "9", episode = null))))
        assertTrue(partial(high).streams.isEmpty())
        val episode = Video(movie.url, plan.name, media = ref, series = plan, streams = links)
        val switched = episode.atQuality(links.first(), 13_456)
        assertEquals(ref.next, switched.media?.next)
        assertEquals("1080p", switched.series?.quality)
        assertEquals(episode.historyId, switched.historyId)
        assertNotEquals(episode.historyId, movie.historyId)
        assertTrue(switched.samePlayback(Video(plan.descriptor(), plan.name, downloaded = true)))
        assertFalse(episode.samePlayback(switched.copy(media = ref.copy(episode = ref.next))))
    }

    @Test fun creditsAndShortFilms() {
        assertTrue(watched(episode(8)).watched)
        assertEquals(0L, watched(episode(8)).position)
        assertFalse(nearEnd(5000,15000))
        assertFalse(nearEnd(length - 61_000, length))
        assertTrue(episode(8).checkpoint(0, length, true).watched)
    }

    @Test fun neverRecommendSevenAfterWatchingEight() {
        val history = listOf(watched(episode(8)), partial(episode(7)))
        assertTrue(continueWatching(history, emptyList()).isEmpty())
        assertEquals(listOf(episode(9)),continueWatching(history, listOf(episode(7),episode(9))))
        assertTrue(continueWatching(history, listOf(episode(10))).isEmpty())
    }

    @Test fun onePerShowPlusMovies() {
        val history = listOf(partial(file("Movie")),partial(episode(7)),partial(episode(8)),
            partial(file("New.S2E1")),watched(file("Done")))
        val resume = continueWatching(history,emptyList())
        assertEquals(listOf("Movie.mp4","Orbit.S1E8.mp4","New.S2E1.mp4"),resume.map { it.title })
        assertTrue(resume.all { it.position == 98000L })
    }

    @Test fun distinctMovieFilesKeepTheirOwnPosition() {
        val one = partial(file("Film · 720p · Voice"))
        val two = partial(file("Film · 1080p · Voice"))
        assertEquals(listOf(one, two), continueWatching(listOf(one,two),listOf(one,two)))
    }

    @Test fun distinctShowsPlusLegacyAndManagedContent() {
        val current = Video(plan.descriptor(),plan.name,downloaded=true)
        val duplicateTitle = plan.copy(page = "https://example.org/series/56-orbit.html")
        val unrelated = Video(duplicateTitle.descriptor(),duplicateTitle.name)
        assertNull(current.nextOffline(listOf(unrelated)))
        val index = TitleIndex(listOf(current,episode(9)))
        assertEquals(index.group(current),index.group(episode(9)))
        val collision = TitleIndex(listOf(current,unrelated,episode(9)))
        assertNotEquals(collision.group(current),collision.group(unrelated))
        assertNotEquals(collision.group(current),collision.group(episode(9)))
    }

    @Test fun onlineProgressUsesFreshStreamOrReadyFile() {
        val online = Video("https://cdn.test/video", plan.name, series=plan,media=ref)
        val next = continueWatching(listOf(watched(online)),emptyList()).single()
        assertEquals(ref.next,next.series?.episode)
        assertEquals("",next.url)
        val p = plan.copy(episode=ref.next!!)
        val offline = Video(p.descriptor(),p.name,downloaded=true)
        assertEquals(offline,continueWatching(listOf(watched(online)),listOf(offline)).single())
        assertEquals("55",offline.siteMedia()?.post)
        assertNull(episode(7).siteMedia())
    }

    @Test fun seasonBoundaryNeedsPositiveEvidenceOffline() {
        val next = plan.copy(episode=Episode("2","1"))
        val file = Video(next.descriptor(),next.name,downloaded=true)
        val prev = Video(plan.descriptor(),plan.name,downloaded=true)
        assertNull(prev.nextOffline(listOf(file)))
        assertEquals(file,prev.copy(media=ref.copy(next=next.episode)).nextOffline(listOf(file)))
    }

    @Test fun singleOfflineQualityFallbackKeepsVoice() {
        val next = plan.copy(episode = Episode("1","9"), quality = "480p")
        val current = Video(plan.descriptor(),plan.name)
        val local = Video(next.descriptor(),next.name)
        assertEquals(local, current.nextOffline(listOf(local)))
        assertNull(current.nextOffline(listOf(local.copy(url = next.copy(voiceId = "18").descriptor()))))
    }

    @Test fun progressRequestNeverUsesFileNamesOrUnknownIds() {
        assertEquals(mapOf("post_id" to "55","translator_id" to "7","season" to "1","episode" to "8",
            "current_time" to "83.25","duration" to "3600.0"),playbackFields(ref,83250,3600000))
        assertEquals("0",playbackFields(ref.copy(episode=null),1000,2000)?.get("season"))
        assertNull(playbackFields(ref.copy(post=""),1000,2000))
        assertNull(playbackFields(ref,0,2000))
        assertNull(accountId("dle_user_id=deleted"))
        assertEquals("12",accountId("language=ru; dle_user_id=12; theme=dark"))
    }
}
