package dev.frame.app

import org.junit.Assert.*
import org.junit.Test

class CatalogTest {
    private val base = "https://rezka.fi"
    @Test fun siteBoundary() {
        assertEquals(base, origin("  rezka.fi/ "))
        assertTrue(belongs("$base/path/?t=7", base))
        for (url in listOf("http://rezka.fi", "$base.example.org", "$base@fake.org", "$base:8080",
            "https://fake.org\\@rezka.fi", "file:///data", "javascript:alert(1)", "//rezka.fi")) {
            assertFalse(url, belongs(url, base))
        }
        assertNull(origin("$base/?token=x"))
        assertNull(origin("$base/film"))
    }
    @Test fun catalogUsesLocalLinksAndLazyImages() {
        val card = """<div class="b-content__inline_item"><img src="a" data-src="/cover.png">
            <div class="b-content__inline_item-link"><a href="/film">Кадр</a><div>2026</div></div></div>"""
        val result = catalogPage(card + card + card.replace("/film", "https://fake.org/"), base)
        assertFalse(result.login)
        assertEquals(listOf(Film("Кадр","$base/film","$base/cover.png","2026")),result.films)
    }
    @Test fun loginIsDistinctFromMissingCards() {
        assertTrue(catalogPage("<form id=loginForm><input name=login_password></form>",base).login)
        assertFalse(catalogPage("<html>Пусто</html>",base).login)
    }
    @Test fun searchEscapesParameters() {
        assertEquals("тест&x=3", secure(searchUrl(base," тест&x=3 "))!!.queryParameter("q"))
        assertEquals("$base/", searchUrl(base,"   "))
    }
    @Test fun streamTypes() {
        assertEquals("HLS", mediaType("$base/stream.m3u8?x=3"))
        assertEquals("MP4", mediaType("$base/video.MP4#t=15"))
        assertNull(mediaType("$base/film?q=x.mp4"))
        assertNull(mediaType("http://example.org/a.mp4"))
    }
    @Test fun resume() {
        assertEquals(0L,resumeAt(100,3000))
        assertEquals(2000L,resumeAt(2000,6000))
        assertEquals(0L,resumeAt(5990,6000))
    }
}
