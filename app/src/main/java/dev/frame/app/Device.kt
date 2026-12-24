@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.frame.app

import android.Manifest
import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.media3.exoplayer.offline.Download
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Copy(val video: Video, val uri: Uri?, val bytes: Long, val source: String) {
    val key = titleKey(video.title)
}
fun List<Copy>.matches(name: String): List<Copy> {
    val key = titleKey(name)
    return filter { sameTitle(key, it.key) }
}

fun readPermissions() = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

fun Frame.scanning() = getSharedPreferences("library", 0).getBoolean("scan", false) &&
    readPermissions().any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

fun Frame.enableScan(enabled: Boolean) {
    getSharedPreferences("library", 0).edit().putBoolean("scan", enabled).apply()
}

private fun Frame.selected(uri: Uri): Copy? = runCatching {
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    contentResolver.query(uri, columns, null, null, null)?.use { c ->
        if (!c.moveToFirst()) return@use null
        Copy(Video(uri.toString(), c.getString(0) ?: "Видео"), uri, c.getLong(1), "Выбранный файл")
    }
}.getOrNull()

suspend fun Frame.deviceFiles(): List<Copy> = withContext(Dispatchers.IO) {
    val saved = getSharedPreferences("library", 0).getStringSet("linked", emptySet()).orEmpty()
    val result = saved.mapNotNull { selected(Uri.parse(it)) }.toMutableList()
    val scan = scanning()
    val modern = Build.VERSION.SDK_INT >= 29
    if (modern || scan) {
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.SIZE)
        val column = if (modern) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.Video.Media.DATA
        @Suppress("DEPRECATION")
        val prefix = if (modern) (if (scan) "Download/" else DESTINATION)
            else Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path + "/"
        try {
            contentResolver.query(collection, columns,
                "$column LIKE ? AND _size > 0" + if (modern) " AND is_pending=0" else "",
                arrayOf("$prefix%"), "date_added DESC")?.use { c ->
                while (c.moveToNext()) {
                    val uri = ContentUris.withAppendedId(collection, c.getLong(0))
                    val name = c.getString(1) ?: continue
                    result.add(Copy(Video(uri.toString(), name), uri, c.getLong(2), "Downloads"))
                }
            }
        } catch (_: SecurityException) { /* Access can change while the picker is open. */ }
    }
    result.distinctBy { it.video.title to it.bytes }.inViewingOrder { it.video }
}

suspend fun Frame.linkFiles(uris: List<Uri>): Int = withContext(Dispatchers.IO) {
    val prefs = getSharedPreferences("library", 0)
    val existing = prefs.getStringSet("linked", emptySet()).orEmpty()
    val accepted = uris.filter { uri ->
        uri.scheme == "content" && runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        }.getOrDefault(false)
    }
    prefs.edit().putStringSet("linked", existing + accepted.map { it.toString() }).apply()
    accepted.size
}

fun Frame.unlink(uri: Uri) {
    val prefs = getSharedPreferences("library", 0)
    prefs.edit().putStringSet("linked", prefs.getStringSet("linked", emptySet()).orEmpty() - uri.toString()).apply()
    if (history.none { it.url == uri.toString() }) runCatching {
        contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

fun Frame.copyOf(d: Download): Copy {
    val uri = published(d.request.id)
    return Copy(store.enrich(d.video), uri, d.bytesDownloaded, if (uri == null) "В Кадре" else "Download/Kadr")
}

fun Frame.untracked(files: List<Copy>, jobs: List<Download>): List<Copy> {
    val ids = jobs.mapNotNull { published(it.request.id)?.lastPathSegment }.toSet()
    return files.filterNot { it.uri?.authority == "media" && it.uri.lastPathSegment in ids }
}

fun Activity.external(uri: Uri) {
    if (uri.scheme != "content") return
    try {
        val mime = contentResolver.getType(uri)?.takeIf { it.startsWith("video/") } ?: "video/*"
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {
                clipData = ClipData.newRawUri("Видео", uri)
            }
        startActivity(Intent.createChooser(intent, "Открыть в плеере"))
    } catch (_: Exception) {
        Toast.makeText(this, "Не удалось открыть файл. Проверьте доступ и наличие видеоплеера.", Toast.LENGTH_LONG).show()
    }
}
