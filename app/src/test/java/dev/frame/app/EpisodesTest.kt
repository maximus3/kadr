package dev.frame.app

import org.junit.Assert.*
import org.junit.Test

class EpisodesTest {
    private fun saved(s: Int, n: Int, voice: String = "7", quality: String = "720p", page: String = "1") : Video {
        val plan = EpisodePlan("https://example.org/series/$page.html", "Орбита", voice, "Дубляж",
            quality, Episode(s.toString(), n.toString()))
        return Video(plan.descriptor(), plan.name)
    }
    private fun file(name: String) = Video("content://video/$name", "$name.mp4")

    @Test fun orderAcrossBatchesAndSeasonsWithoutReorderingMovies() {
        val film = file("Кино")
        val ten = saved(1,10)
        val two = saved(1,2,"8")
        val other = saved(1,1,page="2")
        val second = saved(2,1)
        val first = saved(1,1,quality="1080p")
        val items = listOf(second,film,ten,other,two,first)
        assertEquals(listOf(first,two,ten,second,film,other), items.inViewingOrder { it })
    }

    @Test fun importedFilesWithDifferentNames() {
        val items = listOf("Орбита.S1E10","Орбита сезон 2 серия 1","Орбита 1 сезон 3 серия","Орбита 1x2","Орбита.S01.E01")
            .map(::file)
        assertEquals(listOf(4,3,2,0,1).map(items::get),items.inViewingOrder { it })
        assertEquals(items[3],items[4].nextOffline(items))
        assertNull(file("Дюна 1").nextOffline(listOf(file("Дюна 2"))))
    }

    @Test fun offlineRequiresSamePageVoiceAndQuality() {
        val unrelated = listOf(saved(1,2,"9"),saved(1,2,quality="480p"),saved(1,2,page="2"),
            saved(2,1),saved(1,3))
        assertNull(saved(1,1).nextOffline(unrelated))
        assertEquals(saved(1,2),saved(1,1).nextOffline(unrelated + saved(1,2)))
        assertNull(file("А.S01E01.720p.Дубляж").nextOffline(listOf(file("А.S01E02.720p.Оригинал"))))
    }

    @Test fun catalogChecksGapsAndSeasonBoundaries() {
        val e1 = Episode("1","1")
        val e2 = Episode("1","2")
        val e3 = Episode("1","3")
        val s2 = Episode("2","1")
        val catalog = listOf(s2,e3,e1,e2)
        assertEquals(e2,e1.following(catalog))
        assertEquals(s2,e3.following(catalog))
        assertNull(s2.following(catalog))
        assertNull(e1.following(catalog - e2))
        assertNull(e3.following(catalog - e3))
    }

    @Test fun refreshedStreamRetainsProgressOnlyForSameEpisode() {
        val plan = EpisodePlan("https://example.org/series/1.html","Орбита","7","Оригинал","720p",Episode("1","1"))
        val video = Video("https://example.org/one.mp4",plan.name,series=plan)
        assertTrue(video.samePlayback(video.copy(url="https://example.org/other.mp4")))
        assertFalse(video.samePlayback(video.copy(series=plan.copy(episode=Episode("1","2")))))
    }
}
