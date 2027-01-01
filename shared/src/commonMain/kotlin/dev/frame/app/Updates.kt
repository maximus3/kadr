package dev.frame.app

private const val RELEASES = "https://github.com/maximus3/kadr/releases"

// Only the release number varies. Never accept a download URL from a feed.
class KadrRelease internal constructor(
    val version: String, val build: Int, val apkHash: String, val pkgHash: String,
    val zipHash: String, val message: String, val signature: String
) {
    private val base = "$RELEASES/download/v$version"
    val apkUrl = "$base/Kadr-$version.apk"
    val pkgUrl = "$base/Kadr-$version.pkg"
    val zipUrl = "$base/Kadr-macOS-$version.zip"

    fun newerThan(installed: String, code: Int): Boolean {
        if (build <= code) return false
        val current = installed.split('.').map { it.toIntOrNull() ?: return false }
        if (current.size != 3) return false
        for ((i, part) in version.split('.').withIndex()) {
            val value = part.toInt()
            if (value != current[i]) return value > current[i]
        }
        return false
    }
}

object UpdateFeed {
    val latest = "$RELEASES/latest/download/update.txt"
    // Public signing certificate from the 0.8.1 APK. Never trust a key supplied by a release.
    val certificate = "MIID4DCCAkigAwIBAgIJAORjbn5YRuoZMA0GCSqGSIb3DQEBDAUAMB0xGzAZBgNVBAMTEkthZHIgbG9jYWwgc2lnbmluZzAgFw0yNjEyMTkxMTU2NTFaGA8yMDU0MDUwNjExNTY1MVowHTEbMBkGA1UEAxMSS2FkciBsb2NhbCBzaWduaW5nMIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEAm/bWKBAXO1u4ykEKAvGnJfxABPrS0E39v84Xlk08zffiY0F/cNls80631Qi76zI5JD6zu+7UCGRwjX0zL5c5Ri5742GKifDRuM+Dy+ayif2eCmwjcDmsHU5THurdlvvIQ64jfY1HwSWeQbRLbvFFgmNBOxv1fg7EYRFCLhriySLzvH6xFuVX+cmDQH3YtkLIn+UFwpwunOFzbioEMzexBYGqRee7yE0aREvdPSs2oLCPsz6OoQ1k4wQcNfJLfZuZ+E7oxOwg0YTO/qVWzgUlhK4AEiSSwc8RWZf/f2le8BfctVnQ5v64ldQq5CilLg2bXKwVfGVjvrKbWzgv9lrjbRLwbGEgzrAuYtspO+wlCsSzZ5kR50sUKeKE5qg/9gDmQPN/N0T9zsUC+yCGYDvSiASqD8JIcHKWI2qMe9l5Ki/arpnL6OI8JTnYlCMivBWH2UzAgTcP2aR57J6Fnm/vQ5av1rpYUHJbAvKlayCx2UBM9k/R9RCAbIccuJUlpEyJAgMBAAGjITAfMB0GA1UdDgQWBBQ/18EbRbwZt4o6xHF8s3V17sfWJzANBgkqhkiG9w0BAQwFAAOCAYEAQ3s7jNsVDE5aZjxdLmAj0WmKxtQdaaXFH92FpkqB+LJGUvT+BqiDZ6XneU7iRBJdQ/4lNfGMBKqgOFioXobBkwrUEHwgekQdKH/A2Qs3e9nVZcqatgmHIn+hAxTlA+TwdKMmEDYuE6VufgFvvopkt/vhII5HXw6bjjguzJc+aHSbj7VdWfRq/9JP3c/rVjTitRdf01KYH8d9vj5jgNZS/aNH/tlI6FQL6pLfxysVzJMAis9h3qzrWBx0jmQzosQzJ8vRb806FGvw5YfWPOLRcOh/FNalbw3wUWlyMVA/rik2cojVCJoprobCthZXYsxa11iWmfbxWvtp/wIhks8rjF2uS7eKdOMjh1q28bteDYbFOxebf8louedrKK6iZydlI2tfP930qitGGj1gJASuPRNSSNYyB8OArO8NT/1dmMEmcVso9ajHcUREih2Pjtw09N32ifFGErGUp721fhsx1zPec/3bl+Ap7dWf2Cu2GJI293UsPO0Tu2GqmQc4/R5C"
    private val versionPattern = Regex("""(?:0|[1-9][0-9]{0,7})(?:[.](?:0|[1-9][0-9]{0,7})){2}""")
    private val digest = Regex("[0-9a-f]{64}")
    private val signature = Regex("[A-Za-z0-9+/]{512}")

    // Each client verifies the signature over the exact first line before use.
    fun parse(text: String): KadrRelease? {
        if (text.length > 2048) return null
        val lines = text.removeSuffix("\n").split('\n')
        if (lines.size != 2 || !signature.matches(lines[1])) return null
        val parts = lines[0].split(' ')
        if (parts.size != 6 || parts[0] != "Kadr-update-v1" || !versionPattern.matches(parts[1])) return null
        val build = parts[2].toIntOrNull() ?: return null
        if (build <= 0 || build.toString() != parts[2] || !parts.drop(3).all(digest::matches)) return null
        return KadrRelease(parts[1],build,parts[3],parts[4],parts[5],lines[0],lines[1])
    }
}
