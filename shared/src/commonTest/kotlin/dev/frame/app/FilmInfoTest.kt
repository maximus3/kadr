package dev.frame.app

import kotlin.test.*

class FilmInfoTest {
    private val page = "https://example.org/films/1-horizon.html"
    private val title = "<div class=b-post__title><h1>Горизонт</h1></div>"

    @Test fun filmCard() {
        val d = parseDetails("""
          <meta name="description" content="Кратко">
          $title<div class=b-post__origtitle>Horizon</div>
          <table class=b-post__info>
            <tr><td class=l>Рейтинги:</td><td>
              <span class="b-post__info_rates imdb"><a>IMDb</a>: <span>5.4</span> <i>(542 327)</i></span>
              <span class="b-post__info_rates kp"><a>Кинопоиск</a>: <span>6.71</span> <i>(478&nbsp;083)</i></span>
            </td></tr>
            <tr><td>Дата выхода:</td><td>17 ноября <a>2008 года</a></td></tr>
            <tr><td>Режиссер:</td><td><span>А. Иванов</span></td></tr>
            <tr><td>Жанр:</td><td><a>Драмы</a>, <a>Детективы</a></td></tr>
            <tr><td>В ролях актеры:</td><td>Анна, Андрей</td></tr>
            <tr><td>Время:</td><td>122 мин.</td></tr>
            <tr><td>Страна:</td><td>—</td></tr>
          </table>
          <div class=b-post__description_text>Описание <b>без</b> сокращений.</div>
          <div class=b-post__rating>
            <span itemprop=ratingValue>8.75</span><span itemprop=ratingCount>(17546)</span>
          </div>
          <div class=b-post__partcontent>
            <div class=b-post__partcontent_item data-url="/films/2-continuation.html">
              <span class=num>2</span><span class=title>Продолжение</span>
              <div class=year>2012 год</div><div class=rating>6.60</div>
            </div>
            <div class="b-post__partcontent_item current"><span class=title>Горизонт</span>
              <div class=year>2008 год</div><div class=rating>6.71</div>
            </div>
          </div>""",page)
        assertEquals("Horizon",d.meta)
        assertEquals("Описание без сокращений.",d.summary)
        assertEquals(listOf(FilmRating("HDRezka","8.75","17 546"),FilmRating("IMDb","5.4","542 327"),
            FilmRating("Кинопоиск","6.71","478 083")),d.ratings)
        assertEquals(listOf("Дата выхода","Режиссёр","Жанр","В ролях","Длительность"),d.facts.map { it.label })
        assertEquals("Драмы, Детективы",d.facts[2].value)
        assertEquals(listOf(FilmPart("2","Продолжение","2012","6.60","https://example.org/films/2-continuation.html",false),
            FilmPart("","Горизонт","2008","6.71",page,true)),d.parts)
    }

    @Test fun partsAreLocalAndUnique() {
        val html = listOf("https://elsewhere.org/part.html","//other.org/f.html","javascript:void(0)",
            "/account/logout/","https://example.org:555/p.html","2-next.html","/films/2-next.html#part","1-horizon.html")
            .joinToString("") { "<div class=b-post__partcontent_item><a class=title href='$it'>Часть</a></div>" }
        val d = parseDetails(title + html,page+"?from=search")
        assertEquals(listOf("https://example.org/films/2-next.html",page),d.parts.map { it.url })
        assertTrue(d.parts.last().current)
    }

    @Test fun alternateMarkup() {
        val d = parseDetails(title + """
            <div class=b-post__rating_value><span class=num>8,75</span> (17&nbsp;546)</div>
            <table class=b-post__partcontent><tr data-url="2-next.html">
              <td>2</td><td class=title>Горизонт 2000</td><td>2025 год</td><td>6,70</td>
            </tr></table>""",page)
        assertEquals(FilmRating("HDRezka","8.75","17 546"),d.ratings.single())
        assertEquals(FilmPart("2","Горизонт 2000","2025","6.70","https://example.org/films/2-next.html",false),d.parts.single())
    }

    @Test fun standaloneWithoutRatings() {
        val d = parseDetails(title + """<meta property="og:description" content="Описание">
            <div class=b-content__inline_item><span itemprop=ratingValue>9.9</span></div>""",page)
        assertEquals("Описание",d.summary)
        assertTrue(d.facts.isEmpty() && d.ratings.isEmpty() && d.parts.isEmpty())
    }
}
