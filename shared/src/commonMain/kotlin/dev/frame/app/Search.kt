package dev.frame.app

enum class InputKind { TITLE, ROOM, INCOMPLETE_ROOM, PAGE, MEDIA, OTHER_LINK }

private val room = Regex("""http://(\d{1,3}(?:\.\d{1,3}){3}):(\d{1,5})/#([a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12})""")
private val partialRoom = Regex("""(?i)(?:\d{1,3}\.){3}\d{1,3}:\d+|/#?[0-9a-f]{8}-[0-9a-f]{4}-""")
private val domain = Regex("""(?i)(?:[a-z0-9-]+\.)+[a-z]{2,}(?:/\S*)?""")
private val videoExtensions = setOf("mp4","m4v","mov","mkv","webm","avi","ts","flv","wmv","3gp","m3u8")

// Accept only the LAN or overlay invitation format emitted by the host. A room token
// must never be embedded in a search request, even in a partial paste.
fun isInvite(raw: String, allowLoopback: Boolean = false): Boolean {
    val (ip, port) = room.matchEntire(raw.trim())?.destructured ?: return false
    val bytes = ip.split('.').map { it.toInt() }
    if (bytes.any { it > 255 } || bytes.joinToString(".") != ip || port.toInt() !in 1..65535) return false
    return RoomProtocol.onlineAddress(ip) || bytes[0] == 10 || bytes[0] == 192 && bytes[1] == 168 ||
        bytes[0] == 169 && bytes[1] == 254 || bytes[0] == 172 && bytes[1] in 16..31 ||
        allowLoopback && ip == "127.0.0.1"
}

fun classifyInput(raw: String, site: String): InputKind {
    val text = raw.trim()
    if (isInvite(text)) return InputKind.ROOM
    if (text.startsWith("https://") && text.none { it.isWhitespace() } && validatedUrl(text) != null) {
        val ext = text.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase()
        if (ext == "html" && text.startsWith("$site/")) return InputKind.PAGE
        if (ext in videoExtensions) return InputKind.MEDIA
    }
    if (partialRoom.containsMatchIn(text)) return InputKind.INCOMPLETE_ROOM
    if ("://" in text || text.startsWith("www.", true) || domain.matches(text)) return InputKind.OTHER_LINK
    return InputKind.TITLE
}
