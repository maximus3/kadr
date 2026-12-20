@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.frame.app

import android.net.Uri
import android.os.Build
import androidx.media3.common.StreamKey
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

val DownloadRequest.isEpisode get() = uri.scheme == "kadr" && uri.host == "episode"

private val Frame.resolutions get() = getSharedPreferences("episode_sources", 0)

fun Frame.failureFor(request: DownloadRequest) =
    resolutions.getString("error:${request.id}", null)

fun Frame.resolved(request: DownloadRequest): DownloadRequest? {
    if (!request.isEpisode) return request
    val raw = resolutions.getString(request.id, null) ?: return null
    val value = JSONObject(raw)
    val keys = value.getJSONArray("tracks")
    val builder = DownloadRequest.Builder(request.id, Uri.parse(value.getString("url")))
        .setData(request.data).setStreamKeys(List(keys.length()) { i ->
            val t = keys.getJSONArray(i)
            StreamKey(t.getInt(0), t.getInt(1), t.getInt(2))
        })
    if (value.getBoolean("public")) builder.setCustomCacheKey(PUBLIC_KEY + request.id)
    return builder.build()
}

private fun Frame.rememberSource(request: DownloadRequest) {
    val tracks = JSONArray()
    request.streamKeys.forEach { tracks.put(JSONArray(listOf(it.periodIndex, it.groupIndex, it.streamIndex))) }
    val data = JSONObject().put("url", request.uri.toString())
        .put("public", request.publicFile).put("tracks", tracks)
    if (!resolutions.edit().putString(request.id, data.toString()).commit()) throw IOException("Storage unavailable")
}

class EpisodeDownloader(
    private val app: Frame,
    private val job: DownloadRequest,
    private val factory: (DownloadRequest) -> Downloader
) : Downloader {
    @Volatile private var canceled = false
    @Volatile private var transfer: Downloader? = null

    private suspend fun resolve(): DownloadRequest {
        fun param(key: String) = job.uri.getQueryParameter(key) ?: throw IOException("Invalid episode")
        val page = app.details(param("page"))
        val voice = page.voices.firstOrNull { it.id == param("voice") }
            ?: throw SiteMessage("Выбранная озвучка недоступна.")
        val ep = Episode(param("season"), param("episode"))
        if (!page.serial || ep !in app.episodeList(page, voice))
            throw SiteMessage("Серия недоступна в этой озвучке.")
        val source = app.sources(page, voice, ep).exactQuality(param("quality"))
            ?: throw SiteMessage("Нет выбранного качества. Можно выбрать другое в карточке.")
        val media = mediaType(source.url)
        return if (media == "HLS") app.prepareAdaptive(job, source.url)
        else DownloadRequest.Builder(job.id, Uri.parse(source.url)).setData(job.data).apply {
            if (Build.VERSION.SDK_INT >= 29 && media in listOf("MP4", "WebM", "MKV"))
                setCustomCacheKey(PUBLIC_KEY + job.id)
        }.build()
    }

    override fun cancel() {
        canceled = true
        transfer?.cancel()
    }

    override fun download(progressListener: Downloader.ProgressListener?) {
        val errorKey = "error:${job.id}"
        app.resolutions.edit().remove(errorKey).apply()
        try {
            val previous = app.resolved(job)
            val actual = if (app.published(job.id) != null && previous != null) previous
                else runBlocking { resolve() }
            if (canceled) throw InterruptedException()
            // Stale HLS segments must not be mixed with a changed playlist.
            if (previous != null && (previous.publicFile != actual.publicFile ||
                    (!previous.publicFile && previous.uri != actual.uri))) {
                factory(previous).remove()
            }
            app.rememberSource(actual)
            val downloader = factory(actual)
            transfer = downloader
            if (canceled) throw InterruptedException()
            downloader.download(progressListener)
        } catch (e: SiteMessage) {
            app.resolutions.edit().putString(errorKey, e.reason).apply()
            throw e
        } catch (e: RuntimeException) {
            throw IOException("Episode unavailable", e)
        } finally { transfer = null }
    }

    override fun remove() {
        app.resolved(job)?.let { factory(it).remove() }
        app.resolutions.edit().remove(job.id).remove("error:${job.id}").commit()
    }
}
