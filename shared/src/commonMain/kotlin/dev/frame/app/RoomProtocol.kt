package dev.frame.app

data class ByteSlice(val start: Long, val endExclusive: Long) {
    val length get() = endExclusive - start
}

object RoomProtocol {
    private val videoID = Regex("""[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}""")

    fun localVideo(path: String, token: String): Boolean {
        val prefix = "/$token/video/"
        return path.startsWith(prefix) && videoID.matches(path.removePrefix(prefix))
    }

    // Single-range HTTP requests, end exclusive. Never expose a filesystem path.
    fun slice(header: String?, size: Long): ByteSlice? {
        if (size < 0) return null
        if (header == null) return ByteSlice(0, size)
        if (!header.startsWith("bytes=") || size == 0L) return null
        val parts = header.drop(6).split('-')
        if (parts.size != 2 || parts.any { part -> part.any { it !in '0'..'9' } }) return null
        if (parts[0].isEmpty()) {
            val suffix = parts[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
            return ByteSlice(maxOf(0, size - suffix), size)
        }
        val start = parts[0].toLongOrNull()?.takeIf { it < size } ?: return null
        if (parts[1].isEmpty()) return ByteSlice(start, size)
        val end = parts[1].toLongOrNull()?.takeIf { it >= start } ?: return null
        return ByteSlice(start, minOf(size - 1, end) + 1)
    }
}
