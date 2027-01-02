package dev.frame.app

import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element

data class FilmRating(val label: String, val score: String, val votes: String)
data class FilmFact(val label: String, val value: String)
data class FilmPart(val number: String, val title: String, val year: String, val score: String,
                    val url: String, val current: Boolean)

private val whitespace = Regex("""[\s\u00a0\u202f]+""")
private val scorePattern = Regex("""(?<![\d.,])(?:10(?:[.,]0+)?|[0-9](?:[.,]\d{1,2})?)(?![\d.,])""")
private val yearPattern = Regex("""\b(?:18|19|20)\d{2}\b""")
private val countPattern = Regex("""\(([0-9 ]+)\)""")
private val labelNames = mapOf(
    "дата выхода" to "Дата выхода", "год" to "Год", "страна" to "Страна", "страны" to "Страны",
    "режиссер" to "Режиссёр", "режиссеры" to "Режиссёры", "жанр" to "Жанр", "жанры" to "Жанры",
    "возраст" to "Возраст", "возрастное ограничение" to "Возраст", "время" to "Длительность",
    "продолжительность" to "Длительность", "длительность" to "Длительность",
    "в ролях" to "В ролях", "в ролях актеры" to "В ролях", "актеры" to "В ролях",
    "слоган" to "Слоган", "из серии" to "Подборки", "в переводе" to "Перевод", "в качестве" to "Качество"
)
private fun String.clean() = replace(whitespace," ").trim()
private fun Element.fieldText() = attr("content").ifBlank { text() }.clean()
private fun Element.read(selector: String) = selectFirst(selector)?.fieldText().orEmpty()
private fun Element.property(name: String) = select("[itemprop]").firstOrNull {
    it.attr("itemprop").equals(name,ignoreCase=true)
}?.fieldText().orEmpty()
private fun String.score() = scorePattern.find(this)?.value?.replace(',','.').orEmpty()
private fun String.votes() = filter { it in '0'..'9' }.reversed().chunked(3).joinToString(" ").reversed()

internal fun Document.filmFacts(): List<FilmFact> {
    val result = select(".b-post__info tr, .b-post__info_item").mapNotNull { row ->
        val cells = row.children()
        if (cells.size < 2) return@mapNotNull null
        val key = cells.first()!!.text().clean().trimEnd(':',' ').lowercase().replace('ё','е')
        val label = labelNames[key] ?: return@mapNotNull null
        val value = cells.drop(1).joinToString(" ") { it.text() }.clean()
        if (value.isBlank() || value == "—" || value == "-") null else FilmFact(label,value)
    }.distinctBy { it.label }.toMutableList()
    val date = property("datePublished")
    if (date.isNotEmpty() && result.none { it.label == "Дата выхода" || it.label == "Год" }) {
        result.add(0,FilmFact("Дата выхода",date))
    }
    return result
}

internal fun Document.filmRatings(): List<FilmRating> = buildList {
    fun addRating(label: String, raw: String, count: String) {
        val rating = raw.score()
        if (rating.isNotEmpty()) add(FilmRating(label,rating,count.votes()))
    }
    val local = selectFirst(".b-post__rating, #post-rating, .b-post__rating_value, #votes")
    val properties = select("[itemprop]").filter {
        it.closest(".b-post__info, .b-post__partcontent, .b-content__inline_item, .b-comments") == null
    }
    fun siteProperty(name: String) = properties.firstOrNull {
        it.attr("itemprop").equals(name,ignoreCase=true)
    }?.fieldText().orEmpty()
    val score = read(".b-post__rating_value .num, #ratingValue, #votes .num")
        .ifBlank { local?.read(".rating-value, .num").orEmpty() }
        .ifBlank { siteProperty("ratingValue") }
        .ifBlank { read(".b-post__rating_value").substringBefore('(') }
    val votes = read(".b-post__rating_votes, #ratingCount, #votes .votes")
        .ifBlank { local?.read(".votes, .count").orEmpty() }
        .ifBlank { siteProperty("ratingCount") }
        .ifBlank { countPattern.find(local?.text().orEmpty().clean())?.groupValues?.get(1).orEmpty() }
    addRating("HDRezka", score, votes)
    for ((label,selector) in listOf(
        "IMDb" to ".b-post__info .imdb, .b-post__info_rates.imdb, span.imdb",
        "Кинопоиск" to ".b-post__info .kp, .b-post__info .kinopoisk, .b-post__info_rates.kp, span.kp"
    )) {
        val node = selectFirst(selector) ?: continue
        val text = node.text().clean()
        val count = node.property("ratingCount").ifBlank { node.read(".votes, .count, i, small") }
            .ifBlank { countPattern.find(text)?.groupValues?.get(1).orEmpty() }
        addRating(label,node.property("ratingValue").ifBlank { node.read(".rating, .score, b") }.score()
            .ifBlank { text.substringBefore('(') },count)
    }
}

internal fun Document.filmParts(page: String, title: String): List<FilmPart> {
    val canonical = validatedUrl(page)?.substringBefore('#')?.substringBefore('?') ?: return emptyList()
    val rows = select(".b-post__partcontent_item, .b-post__partcontent tr")
    val parts = rows.mapNotNull { row ->
        val link = row.selectFirst(".title a[href], a.title[href], a[href]")
        val raw = row.attr("data-url").ifBlank { link?.attr("href").orEmpty() }.trim()
        val name = row.read(".title, .name").ifBlank { link?.text()?.clean().orEmpty() }
        if (name.isBlank()) return@mapNotNull null
        val selected = row.hasClass("current") || row.hasClass("active") || row.hasClass("selected")
        val address = if (raw.isEmpty() || raw == "#") {
            if (!selected && !name.equals(title,true)) return@mapNotNull null
            canonical
        } else {
            val url = resolveStream(canonical,raw)?.substringBefore('#')?.substringBefore('?') ?: return@mapNotNull null
            if (!url.endsWith(".html",ignoreCase=true)) return@mapNotNull null
            url
        }
        val fields = row.children().map { it.fieldText() }.filter { it != name }
        val number = row.read(".num, .number, .index").filter { it.isDigit() }
            .ifBlank { fields.firstOrNull { it.length in 1..3 && it.all(Char::isDigit) }.orEmpty() }
        val year = yearPattern.find(row.read(".year, .date"))?.value
            ?: fields.firstNotNullOfOrNull { yearPattern.find(it)?.value }.orEmpty()
        val rating = row.read(".rating, .rate, .score, .kp").ifBlank { row.property("ratingValue") }.score()
            .ifBlank { fields.firstOrNull { ('.' in it || ',' in it) && scorePattern.matches(it) }?.score().orEmpty() }
        FilmPart(number,name,year,rating,address,selected || address == canonical)
    }.distinctBy { it.url }
    return parts.takeIf { it.any { p -> !p.current } }.orEmpty()
}
