package dev.frame.app

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI

// Reject ambiguous authorities before passing a URL between WebView and OkHttp.
fun secure(raw: String): HttpUrl? {
    val s = raw.trim()
    if ('\\' in s || s.any { it.isISOControl() }) return null
    val uri = runCatching { URI(s) }.getOrNull() ?: return null
    if (uri.rawUserInfo != null || uri.host == null || uri.scheme != "https") return null
    return s.toHttpUrlOrNull()?.takeIf { it.host.equals(uri.host, true) }
}


internal actual fun validatedUrl(input: String): String? = secure(input)?.toString()


internal actual fun resolveStream(base: String, reference: String): String? {
    val origin = secure(base) ?: return null
    val target = origin.resolve(reference) ?: return null
    return target.takeIf { it.isHttps && it.host == origin.host && it.port == origin.port &&
        it.username.isEmpty() && it.password.isEmpty() }?.toString()
}
