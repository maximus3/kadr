@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.frame.app

import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

const val PUBLIC_KEY = "downloads-v2:"
val DownloadRequest.publicFile get() = customCacheKey == PUBLIC_KEY + id
const val DESTINATION = "Download/Kadr/"

fun Frame.published(id: String): Uri? =
    getSharedPreferences("published", 0).getString(id, null)?.let(Uri::parse)

// This downloader runs on Media3's worker thread. IS_PENDING keeps a partial file
// private until the last byte. The saved row belongs to this request only.
@RequiresApi(29)
class PublicVideo(private val app: Frame, private val job: DownloadRequest,
                  private val client: OkHttpClient) : Downloader {
    private val files = app.contentResolver
    private val prefs = app.getSharedPreferences("published", 0)
    private val id = job.id
    private val pending = "pending:$id"
    private val validator = "validator:$id"
    @Volatile private var canceled = false
    @Volatile private var call: Call? = null

    private fun destination(): Uri {
        prefs.getString(pending, null)?.let {
            val uri = Uri.parse(it)
            files.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)?.use { c ->
                if (c.moveToFirst()) return uri
            }
        }
        val type = mediaType(job.uri.toString()) ?: "MP4"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName(job.data.decodeToString(), type))
            put(MediaStore.MediaColumns.MIME_TYPE, when (type) {
                "MKV" -> "video/x-matroska"
                "WebM" -> "video/webm"
                else -> "video/mp4"
            })
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Kadr/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = files.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("No storage")
        if (!prefs.edit().putString(pending, uri.toString()).remove(validator).commit()) {
            files.delete(uri, null, null)
            throw IOException("Could not save destination")
        }
        return uri
    }

    override fun cancel() {
        canceled = true
        call?.cancel()
    }

    override fun remove() {
        val uri = app.published(id) ?: prefs.getString(pending, null)?.let(Uri::parse)
        if (uri != null) runCatching { files.delete(uri, null, null) }
        prefs.edit().remove(pending).remove(id).remove(validator).commit()
    }

    override fun download(progressListener: Downloader.ProgressListener?) {
        try {
            transfer(progressListener)
        } catch (e: RuntimeException) {
            throw IOException("Could not write video", e)
        } finally { call = null }
    }

    private fun transfer(listener: Downloader.ProgressListener?) {
        if (app.published(id) != null) return
        val uri = destination()
        val handle = files.openFileDescriptor(uri, "rw") ?: throw IOException("Missing download")
        ParcelFileDescriptor.AutoCloseOutputStream(handle).use { output ->
            val saved = output.channel.size()
            val oldTag = prefs.getString(validator, null)
            val offset = if (oldTag != null) saved else 0L
            val request = Request.Builder().url(job.uri.toString()).header("Accept-Encoding", "identity")
            if (offset > 0) request.header("Range", "bytes=$offset-").header("If-Range", oldTag!!)
            val active = client.newCall(request.build())
            call = active
            if (canceled) throw InterruptedException()
            active.execute().use { response ->
                if (response.code == 416) prefs.edit().remove(validator).apply()
                if (response.code != 200 && response.code != 206) throw IOException("HTTP ${response.code}")
                val body = response.body ?: throw IOException("No response body")
                val mime = body.contentType()
                if (mime?.type == "text" || mime?.subtype?.contains("mpegurl", true) == true)
                    throw IOException("Not a video file")
                val tag = response.header("ETag")?.takeUnless { it.startsWith("W/") } ?: response.header("Last-Modified")
                val start = if (response.code == 206) offset else 0L
                val total = if (response.code == 206) {
                    val range = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(response.header("Content-Range").orEmpty())
                        ?.groupValues ?: throw IOException("Bad Content-Range")
                    if (range[1].toLong() != start || (start > 0 && tag != null && tag != oldTag)) {
                        prefs.edit().remove(validator).apply()
                        throw IOException("Changed source")
                    }
                    range[3].toLong()
                } else body.contentLength()
                if (start == 0L) output.channel.truncate(0)
                output.channel.position(start)
                prefs.edit().putString(validator, tag).commit()
                val buffer = ByteArray(128 * 1024)
                val input = body.byteStream()
                var size = start
                var last = 0L
                while (true) {
                    if (canceled || Thread.interrupted()) throw InterruptedException()
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    size += n
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - last >= 200) {
                        listener?.onProgress(total, size, if (total > 0) size * 100f / total else -1f)
                        last = now
                    }
                }
                if (size == 0L || (total >= 0 && size != total)) throw IOException("Incomplete file")
                output.channel.force(true)
                listener?.onProgress(size, size, 100f)
            }
        }
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        if (files.update(uri, values, null, null) != 1) throw IOException("Publish failed")
        prefs.edit().putString(id, uri.toString()).remove(pending).remove(validator).commit()
    }
}
