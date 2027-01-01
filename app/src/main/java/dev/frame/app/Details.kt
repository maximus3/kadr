package dev.frame.app

class SiteMessage(val reason: String, val login: Boolean = false) : java.io.IOException(reason)

fun detailsOf(html: String, url: String): Details = try {
    parseDetails(html, url)
} catch (error: PageError) {
    throw SiteMessage(error.reason, error.login)
}
