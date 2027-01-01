package dev.frame.app

import platform.Foundation.NSURL

internal actual fun validatedUrl(input: String): String? {
    val value = input.trim()
    if ('\\' in value || value.any { it.isISOControl() }) return null
    val url = NSURL.URLWithString(value) ?: return null
    if (url.scheme != "https" || url.host.isNullOrEmpty() || url.user != null || url.password != null) return null
    return url.absoluteString
}
