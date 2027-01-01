package dev.frame.app

fun origin(input: String): String? {
    val raw = input.trim()
    val address = secure(if ("://" in raw) raw else "https://$raw") ?: return null
    if (address.encodedPath != "/" || address.query != null || address.fragment != null) return null
    return address.toString().dropLast(1)
}

fun belongs(url: String, site: String) = site.isNotEmpty() &&
    secure(url)?.newBuilder()?.encodedPath("/")?.query(null)?.fragment(null)?.build()?.toString() == "$site/"

fun searchUrl(site: String, term: String): String {
    if (term.isBlank() || classifyInput(term, site) != InputKind.TITLE) return "$site/"
    return requireNotNull(secure(site)).newBuilder().encodedPath("/search/")
        .addQueryParameter("do", "search").addQueryParameter("subaction", "search")
        .addQueryParameter("q", term.trim()).build().toString()
}

fun mediaType(url: String) = mediaFormat(url)

fun filmUrl(url: String): Boolean {
    val uri = secure(url) ?: return false
    return uri.pathSegments.firstOrNull() in setOf("films", "series", "cartoons", "animation", "anime") &&
        uri.pathSegments.last().endsWith(".html")
}

fun fileName(title: String, type: String): String {
    val ext = when (type) { "WebM" -> "webm"; "MKV" -> "mkv"; else -> "mp4" }
    val clean = title.replace(Regex("""(?i)\.(mp4|m4v|mov|webm|mkv|avi|ts|flv|wmv|3gp)$"""), "").replace(Regex("""[\p{C}\\/:*?"<>|]+"""), " ")
        .trim(' ', '.').take(72).trim().ifBlank { "Видео" }
    return "$clean.$ext"
}
