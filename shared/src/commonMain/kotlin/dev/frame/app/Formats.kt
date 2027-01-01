package dev.frame.app

fun mediaFormat(url: String): String? {
    val path = validatedUrl(url)?.substringBefore('?')?.substringBefore('#')?.substringAfter("://")?.substringAfter('/', "")?.lowercase() ?: return null
    return when {
        path.endsWith(".m3u8") -> "HLS"
        path.endsWith(".mp4") || path.endsWith(".m4v") -> "MP4"
        path.endsWith(".webm") -> "WebM"
        path.endsWith(".mkv") -> "MKV"
        else -> null
    }
}
