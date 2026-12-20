package dev.frame.app

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class DetailsTest {
    private val site = "https://example.org"
    private val html = """
        <div class=b-post__title><h1>Орбита</h1></div>
        <input id=ctrl_favs value=abc>
        <li class="b-translator__item active" data-translator_id=7 title="Первая"></li>
        <li class=b-translator__item data-translator_id=8 title="Вторая" data-director=1></li>
        <ul id="simple-episodes-list-2">
           <li class=active data-episode_id=3></li><li data-episode_id=4 data-season_id=2></li>
        </ul>
        <script>sof.tv.initCDNSeriesEvents(55,7,2,3,{"streams":"[720p]https://test.org/3.mp4"});</script>
    """
    @Test fun serial() {
        val d = detailsOf(html, "$site/series/55-orbit.html")
        assertTrue(d.serial)
        assertEquals("55", d.id)
        assertEquals(listOf("Первая","Вторая"), d.voices.map { it.name })
        assertEquals(Episode("2","3"), d.active)
        assertEquals(listOf(Episode("2","3"), Episode("2","4")), d.episodes)
        assertEquals("https://test.org/3.mp4", d.initial.single().url)
        assertEquals("get_episodes",selection(d, d.voices[1],null)["action"])
        assertEquals(mapOf("id" to "55", "translator_id" to "8", "season" to "2", "episode" to "4",
            "action" to "get_stream","favs" to "abc"),selection(d, d.voices[1],d.episodes[1]))
    }
    @Test fun movie() {
        val d = detailsOf(html.substringBefore("<ul"), "$site/films/55-orbit.html")
        assertFalse(d.serial)
        assertEquals("55", d.id)
        assertEquals("get_movie",selection(d, d.voices[1],null)["action"])
        assertEquals("1",selection(d,d.voices[1],null)["is_director"])
    }
    @Test fun singleVoice() {
        val d = detailsOf("""<h1>Тест</h1><script>initCDNMoviesEvents(7, 42, {"streams":"[480p]https://test.org/1.mp4"})</script>""",site)
        assertEquals("42",d.voice)
        assertEquals("480p",d.initial.single().quality)
    }
    @Test fun qualities() {
        val data = "[480p]https://test.org/v.mp4,[1080p]https://test.org/h.m3u8 or https://test.org/f.mp4,[360p]http://test.org/v.mp4"
        val encoded = Base64.getEncoder().encodeToString(data.toByteArray())
        val sources = parseSources("#h"+encoded.take(9)+"//_//JCQjISFAIyFAIyM="+encoded.drop(9))
        assertEquals(3,sources.size)
        assertEquals("https://test.org/f.mp4", sources.first().url)
        assertEquals(listOf("1080p","480p"),sources.map { it.quality }.distinct())
        assertTrue(parseSources("#h%%%").isEmpty())
    }
    @Test fun titles() {
        val key = titleKey("Чёрное зеркало")
        listOf("Черное.зеркало.S01E02.1080p.mkv","Чёрное зеркало 1 сезон 2 серия 720p s.mp4",
            "Черное зеркало · 720p · Озвучка.mp4","ЧЕРНОЕ ЗЕРКАЛО.mp4").forEach { assertTrue(it,sameTitle(key,titleKey(it))) }
        assertFalse(sameTitle("дюна","дюна 2 2024"))
        assertFalse(sameTitle("оно","оно вернулось"))
        assertFalse(sameTitle("","что-то"))
        assertEquals("Орбита.mp4",fileName("../Орбита.mp4","MP4"))
    }
    @Test fun account() {
        val result = catalogPage("""<a class=b-favorites_content__cats_list_link href="/favorites/3/"><span class=name>Кино</span></a>
            <div class=b-videosaves__list_item><div class=title><a href="/film">Фильм</a><small>7 серия</small></div></div>
            <a rel=next href="/continue/page/2/">→</a>""",site)
        assertEquals("Кино",result.folders.single().name)
        assertEquals("7 серия",result.films.single().info)
        assertEquals("$site/continue/page/2/",result.next)
    }
    @Test fun authTransition() {
        assertTrue(returnToApp(true,false,true,true))
        assertFalse(returnToApp(false,false,true,true))
        assertFalse(returnToApp(true,true,true,true))
        assertFalse(returnToApp(true,false,false,true))
        assertFalse(returnToApp(true,false,true,false))
    }
}
