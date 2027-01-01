package dev.frame.app

internal expect fun resolveStream(base: String, reference: String): String?

// The viewer can request only opaque paths issued for this playback generation.
// The native host serializes access and discards this index when the source changes.
class RoomStreams(private val root: String, private val source: String) {
    private val paths = mutableMapOf<String,String>()
    private val urls = mutableMapOf<String,String>()
    val entry = register(source,mediaFormat(source) == "HLS")

    fun lookup(path: String): String? = urls[path]

    private fun register(url: String, playlist: Boolean): String {
        paths[url]?.let { return it }
        val ext = url.substringBefore('?').substringBefore('#').substringAfterLast('.').lowercase()
        val path = when {
            playlist -> "$root/" + paths.size + ".m3u8"
            paths.isEmpty() -> root
            else -> "$root/" + paths.size + "." + (ext.takeIf { it in setOf("ts","mp4","m4s","aac","vtt") } ?: "bin")
        }
        paths[url] = path
        urls[path] = url
        return path
    }

    // Only clear HLS with same-origin resources. Never forward a key, licence
    // request, original URL, arbitrary metadata or a guest-supplied target.
    fun playlist(path: String, text: String): String? {
        val base = lookup(path) ?: return null
        if (!path.endsWith(".m3u8") || !text.startsWith("#EXTM3U") || text.length > 1048576) return null
        fun route(ref: String, child: Boolean): String? {
            if (urls.size >= 30000 || ref.length > 8192) return null
            val url = resolveStream(base,ref) ?: return null
            return register(url,child || mediaFormat(url) == "HLS")
        }
        val result = StringBuilder()
        var variant = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (!line.startsWith('#')) {
                result.appendLine(route(line,variant) ?: return null)
                variant = false
                continue
            }
            val tag = line.substringBefore(':')
            when (tag) {
                "#EXT-X-KEY" -> if (line != "#EXT-X-KEY:METHOD=NONE") return null
                "#EXT-X-SESSION-KEY", "#EXT-X-CONTENT-STEERING", "#EXT-X-DEFINE" -> return null
                "#EXT-X-MAP", "#EXT-X-MEDIA", "#EXT-X-I-FRAME-STREAM-INF" -> {
                    val attr = uri.find(line)
                    if (attr != null) {
                        val target = route(attr.groupValues[1],tag != "#EXT-X-MAP") ?: return null
                        val rewritten = line.replaceRange(attr.range,"URI=\"$target\"")
                        if (rewritten.contains("://") || uri.findAll(rewritten).count() != 1) return null
                        result.appendLine(rewritten)
                        continue
                    }
                }
                "#EXT-X-STREAM-INF" -> variant = true
                "#EXTINF" -> {
                    result.appendLine(line.substringBefore(',') + ",")
                    continue
                }
                "#EXTM3U", "#EXT-X-VERSION", "#EXT-X-PLAYLIST-TYPE", "#EXT-X-TARGETDURATION",
                "#EXT-X-MEDIA-SEQUENCE", "#EXT-X-INDEPENDENT-SEGMENTS", "#EXT-X-BYTERANGE",
                "#EXT-X-ENDLIST", "#EXT-X-DISCONTINUITY", "#EXT-X-DISCONTINUITY-SEQUENCE",
                "#EXT-X-PROGRAM-DATE-TIME", "#EXT-X-START", "#EXT-X-GAP" -> Unit
                else -> continue
            }
            if (line.contains("://") || line.contains("URI=",ignoreCase=true)) return null
            result.appendLine(line)
        }
        return result.toString()
    }

    private companion object {
        val uri = Regex("""\bURI="([^"]+)"""")
    }
}
