@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.frame.app

import android.app.Application
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebSettings
import androidx.compose.runtime.*
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.offline.*
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Scheduler
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.*
import kotlin.coroutines.resumeWithException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

data class Video(val url: String, val title: String, val position: Long = 0, val duration: Long = 0,
                 val series: EpisodePlan? = null, val lineup: List<Episode> = emptyList(),
                 val watched: Boolean = false, val downloaded: Boolean = false, val media: SiteMedia? = null) {
    val id by lazy(LazyThreadSafetyMode.PUBLICATION) { UUID.nameUUIDFromBytes(url.toByteArray()).toString() }
    val local get() = url.startsWith("content://")
    val historyId by lazy(LazyThreadSafetyMode.PUBLICATION) {
        series?.descriptor() ?: if (!downloaded && media != null)
            "movie:${media.identity}:${media.voice}:${media.quality}" else id
    }
    fun samePlayback(other: Video) = historyId == other.historyId ||
        (url == other.url && title == other.title && (series == null || other.series == null))
}

val Download.video get() = Video(request.uri.toString(), request.data.decodeToString(), downloaded = true)

class Frame : Application() {
    private val prefs by lazy { getSharedPreferences("library", MODE_PRIVATE) }
    val store by lazy { PlaybackStore(this) }
    val sync by lazy { ProgressSync(this) }

    var mode by mutableStateOf<DisplayMode?>(null)
        private set

    fun chooseMode(value: DisplayMode) {
        prefs.edit { putString("displayMode", value.name) }
        mode = value
    }

    var autoplay by mutableStateOf(true)
        private set

    fun enableAutoplay(enabled: Boolean) {
        prefs.edit { putBoolean("autoplay", enabled) }
        autoplay = enabled
    }

    var site by mutableStateOf("")
        private set
    var history by mutableStateOf(listOf<Video>())
        private set
    var onlyUnmetered by mutableStateOf(false)
        private set
    private val agent by lazy { WebSettings.getDefaultUserAgent(this) }
    private val network by lazy {
        OkHttpClient.Builder().followSslRedirects(false)
            .addNetworkInterceptor { chain ->
                // Re-evaluate the exact origin on every hop. Never forward a Cookie header to a CDN.
                val url = chain.request().url.toString()
                if (!chain.request().url.isHttps) throw IOException("HTTPS required")
                val sameSite = belongs(url, site)
                val request = chain.request().newBuilder().removeHeader("Cookie")
                if (sameSite) CookieManager.getInstance().getCookie(url)?.let { request.header("Cookie", it) }
                val result = chain.proceed(request.build())
                if (sameSite) result.headers("Set-Cookie").forEach { CookieManager.getInstance().setCookie(url, it) }
                result
            }.build()
    }
    private val mediaClient by lazy {
        network.newBuilder().addInterceptor { chain ->
            val response = chain.proceed(chain.request().newBuilder().header("User-Agent", agent).build())
            val type = response.body?.contentType()
            if (type?.subtype in listOf("html", "json", "xhtml+xml")) {
                response.close()
                throw IOException("Expected media")
            }
            response
        }.build()
    }
    private val media by lazy {
        OkHttpDataSource.Factory(mediaClient).setUserAgent("Frame/0.3 (Android)")
    }
    private val db by lazy { StandaloneDatabaseProvider(this) }
    private val cache by lazy { SimpleCache(filesDir.resolve("offline"), NoOpCacheEvictor(), db) }
    var rewindMiB by mutableIntStateOf(RewindLimits.defaultMiB)
        private set
    fun chooseRewind(mib: Int) {
        rewindMiB = RewindLimits.option(mib).mib
        prefs.edit { putInt("rewindMiB", rewindMiB) }
    }

    // Each player owns a separate disposable cache. A new cap never changes
    // an open player or the offline DownloadManager's cache.
    private val rewindRoot by lazy { cacheDir.resolve("rewind") }
    private val rewindRun = UUID.randomUUID().toString()
    internal class RewindSession(val cache: Cache, private val dispose: () -> Unit) : AutoCloseable {
        override fun close() = dispose()
    }
    internal fun newRewind(): RewindSession? {
        if (rewindMiB == 0) return null
        val folder = rewindRoot.resolve(rewindRun).resolve(UUID.randomUUID().toString())
        val buffer = SimpleCache(folder, LeastRecentlyUsedCacheEvictor(rewindMiB * 1024L * 1024), db)
        return RewindSession(buffer) {
            cacheCleanup.execute {
                buffer.release()
                SimpleCache.delete(folder,db)
            }
        }
    }
    private val cacheCleanup = Executors.newSingleThreadExecutor()
    val manager by lazy {
        val normal = DefaultDownloaderFactory(
            CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(media),
            Executors.newFixedThreadPool(4)
        )
        fun transfer(request: DownloadRequest): Downloader =
            if (Build.VERSION.SDK_INT >= 29 && request.publicFile) PublicVideo(this, request, mediaClient)
            else normal.createDownloader(request)
        DownloadManager(this, DefaultDownloadIndex(db)) { request ->
            if (request.isEpisode) EpisodeDownloader(this, request, ::transfer) else transfer(request)
        }.apply {
            maxParallelDownloads = 2
            requirements = conditions()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val savedMode = prefs.getString("displayMode", null)
        mode = DisplayMode.entries.find { it.name == savedMode }
        autoplay = prefs.getBoolean("autoplay", true)
        rewindMiB = RewindLimits.option(prefs.getInt("rewindMiB",RewindLimits.defaultMiB)).mib
        cacheCleanup.execute {
            // Stale sessions after process death. Never touch the current run.
            rewindRoot.listFiles()?.filter { it.isDirectory && it.name != rewindRun }?.forEach { run ->
                run.listFiles()?.filter { it.isDirectory }?.forEach { SimpleCache.delete(it,db) }
                run.delete()
            }
        }
        site = prefs.getString("site", "https://rezka.fi").orEmpty()
        onlyUnmetered = prefs.getBoolean("unmetered", false)
        history = store.load(prefs.getString("recent", "[]") ?: "[]")
        sync.schedule()
    }

    fun setMirror(value: String) {
        if (value != site) sync.clear()
        site = value
        prefs.edit().putString("site", value).apply()
    }

    fun record(video: Video?, flush: Boolean = false) {
        if (video == null) {
            store.clear()
            sync.clear()
            prefs.edit { remove("recent") }
            history = emptyList()
            return
        }
        if (!flush && history.firstOrNull() == video) return
        val previous = history.firstOrNull { it.samePlayback(video) }
        if (history.firstOrNull() != video) {
            store.save(video, previous)
            history = listOf(video) + history.filterNot { it === previous }
        }
        if (flush || video.watched && previous?.watched != true || video.position / 30000 != (previous?.position ?: 0L) / 30000)
            sync.enqueue(video)
    }

    suspend fun catalog(base: String, url: String): Catalog {
        if (!belongs(url, base)) throw IOException()
        return withContext(Dispatchers.IO) {
            val ua = agent
            val request = Request.Builder().url(url).header("User-Agent", ua).build()
            network.newCall(request).execute().use {
                if (!it.isSuccessful || !belongs(it.request.url.toString(), base)) throw IOException()
                val html = it.peekBody(4_000_000).string()
                catalogPage(html, base, it.request.url.toString())
            }
        }
    }

    suspend fun details(url: String): Details = withContext(Dispatchers.IO) {
        if (!belongs(url, site)) throw SiteMessage("Неверный адрес фильма.")
        val req = Request.Builder().url(url).header("User-Agent", agent).build()
        network.newCall(req).execute().use {
            if (!it.isSuccessful || !belongs(it.request.url.toString(), site)) throw IOException()
            detailsOf(it.peekBody(4_000_000).string(), url)
        }
    }

    private suspend fun choices(d: Details, v: Voice, ep: Episode?): JSONObject = withContext(Dispatchers.IO) {
        val base = site
        if (!belongs(d.url, base) || d.id.isEmpty() || v.id.isEmpty()) throw SiteMessage("Сайт не передал данные плеера.")
        val form = okhttp3.FormBody.Builder()
        selection(d, v, ep).forEach { (key, value) -> form.add(key, value) }
        val req = Request.Builder().url("$base/ajax/get_cdn_series/?t=${System.currentTimeMillis()}")
            .header("User-Agent", agent).header("Referer", d.url).header("Origin", base)
            .header("X-Requested-With", "XMLHttpRequest").post(form.build()).build()
        network.newBuilder().followRedirects(false).build().newCall(req).execute().use {
            if (it.code == 401) throw SiteMessage("Для просмотра нужен вход.", true)
            if (!it.isSuccessful) throw SiteMessage("Сайт не вернул варианты просмотра (HTTP ${it.code}).")
            val body = it.peekBody(2_000_000).string()
            if ("id=\"loginForm\"" in body) throw SiteMessage("Для просмотра нужен вход.", true)
            val json = runCatching { JSONObject(body) }.getOrNull() ?: throw SiteMessage("Сайт вернул незнакомый формат.")
            if (!json.optBoolean("success")) throw SiteMessage("Для этого варианта нет доступного видео.")
            json
        }
    }

    suspend fun episodeList(d: Details, v: Voice): List<Episode> {
        if (v.id == d.voice && d.episodes.isNotEmpty()) return d.episodes
        val html = choices(d, v, null).optString("episodes")
        return withContext(Dispatchers.Default) { episodesOf(html) }
    }

    suspend fun sources(d: Details, v: Voice, ep: Episode?): List<Source> {
        if (v.id == d.voice && ep == d.active && d.initial.isNotEmpty()) return d.initial
        val response = choices(d, v, ep)
        val raw = response.optString("url").ifBlank { response.optString("streams") }
        return withContext(Dispatchers.Default) { parseSources(raw) }
    }

    private fun conditions() = Requirements(if (onlyUnmetered) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)

    fun unmetered(value: Boolean) {
        onlyUnmetered = value
        prefs.edit().putBoolean("unmetered", value).apply()
        manager.requirements = conditions()
    }

    suspend fun downloads(): List<Download> {
        val index = manager.downloadIndex
        val items = withContext(Dispatchers.IO) {
            index.getDownloads().use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.download) }
            }
        }
        // In-flight byte counts change more frequently than the persistent index.
        val newest = (manager.currentDownloads + items).distinctBy { it.request.id }
            .sortedByDescending { it.startTimeMs }
        return newest.inViewingOrder { it.video }
    }

    suspend fun queueEpisodes(plans: List<EpisodePlan>): Int {
        val known = downloads()
        val fresh = plans.excludingKnown(known.map { it.request.uri.toString() }.toSet(),
            known.map { it.video.title }.toSet())
        if (fresh.isNotEmpty()) {
            DownloadService.startForeground(this, Transfers::class.java)
            fresh.forEach { plan ->
                val video = Video(plan.descriptor(), plan.name)
                store.associate(video.id, plan.siteRef())
                manager.addDownload(DownloadRequest.Builder(video.id, Uri.parse(video.url))
                    .setData(video.title.toByteArray()).build())
            }
        }
        return fresh.size
    }

    suspend fun prepareAdaptive(job: DownloadRequest, url: String): DownloadRequest =
        withContext(Dispatchers.Main) {
            val helper = DownloadHelper.forMediaItem(this@Frame, MediaItem.fromUri(url),
                DefaultRenderersFactory(this@Frame), media)
            try {
                withTimeout(45000) {
                    suspendCancellableCoroutine<DownloadRequest> { continuation ->
                        helper.prepare(object : DownloadHelper.Callback {
                            override fun onPrepared(helper: DownloadHelper) {
                                continuation.resumeWith(runCatching { helper.getDownloadRequest(job.id, job.data) })
                            }
                            override fun onPrepareError(helper: DownloadHelper, e: IOException) {
                                continuation.resumeWithException(e)
                            }
                        })
                    }
                }
            } finally { helper.release() }
        }

    fun queue(video: Video, result: (String?) -> Unit) {
        require(secure(video.url) != null)
        val helper = try {
            DownloadHelper.forMediaItem(this, MediaItem.fromUri(video.url), DefaultRenderersFactory(this), media)
        } catch (_: IllegalStateException) {
            result("Формат ссылки не поддерживается")
            return
        }
        helper.prepare(object : DownloadHelper.Callback {
            override fun onPrepared(helper: DownloadHelper) {
                try {
                    val request = if (Build.VERSION.SDK_INT >= 29 && mediaType(video.url) in listOf("MP4", "WebM", "MKV")) {
                        DownloadRequest.Builder(video.id, Uri.parse(video.url))
                            .setData(video.title.toByteArray()).setCustomCacheKey(PUBLIC_KEY + video.id).build()
                    } else helper.getDownloadRequest(video.id, video.title.toByteArray())
                    store.associate(video.id, video.media)
                    DownloadService.sendAddDownload(this@Frame, Transfers::class.java, request, true)
                    result(null)
                } catch (_: Exception) {
                    result("Не удалось добавить загрузку")
                } finally { helper.release() }
            }
            override fun onPrepareError(helper: DownloadHelper, e: IOException) {
                helper.release()
                result("Не удалось прочитать видео. Проверьте ссылку или выберите другое качество.")
            }
        })
    }

    fun toggle(d: Download) {
        if (d.state == Download.STATE_FAILED) {
            DownloadService.sendAddDownload(this, Transfers::class.java, d.request, true)
        } else {
            val reason = if (d.state == Download.STATE_STOPPED) 0 else 1
            DownloadService.sendSetStopReason(this, Transfers::class.java, d.request.id, reason, true)
        }
    }

    fun remove(d: Download) {
        DownloadService.sendRemoveDownload(this, Transfers::class.java, d.request.id, true)
        store.associate(d.request.id, null)
    }

    internal fun cachedStream(uri: Uri, offset: Long): java.io.InputStream {
        val source = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(null).createDataSource()
        val spec = androidx.media3.datasource.DataSpec.Builder().setUri(uri).setPosition(offset).build()
        return androidx.media3.datasource.DataSourceInputStream(source,spec)
    }

    suspend fun export(d: Download, target: Uri) = withContext(Dispatchers.IO) {
        require(target.scheme == "content" && d.state == Download.STATE_COMPLETED && !d.request.publicFile)
        cachedStream(checkNotNull(resolved(d.request)).uri,0).use { input ->
            val output = contentResolver.openOutputStream(target, "wt") ?: throw IOException("No file")
            val count = output.use { input.copyTo(it, 128 * 1024) }
            if (count != d.bytesDownloaded) throw IOException("Incomplete file")
        }
    }

    fun source(v: Video, saved: Download?, rewind: Cache?) = when {
        v.local -> DefaultMediaSourceFactory(this).createMediaSource(MediaItem.fromUri(Uri.parse(v.url)))
        saved != null && published(saved.request.id) != null -> DefaultMediaSourceFactory(this).createMediaSource(
            MediaItem.fromUri(checkNotNull(published(saved.request.id)))
        )
        saved != null -> {
            // Completed downloads must work with airplane mode enabled.
            val offline = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(null)
            DefaultMediaSourceFactory(offline).createMediaSource(checkNotNull(resolved(saved.request)).toMediaItem())
        }
        v.url.startsWith("kadr:") -> error("Offline episode missing")
        else -> bufferedSource(rewind, media, v.url)
    }
}

class Transfers : DownloadService(101, 1000L, "transfers", R.string.channel, 0) {
    private val helper by lazy { DownloadNotificationHelper(this, "transfers") }
    override fun getDownloadManager() = (application as Frame).manager
    override fun getScheduler(): Scheduler = PlatformScheduler(this, 103)
    override fun getForegroundNotification(downloads: List<Download>, notMetRequirements: Int): Notification {
        val open = Intent(this, MainActivity::class.java).setAction("dev.frame.DOWNLOADS")
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val tap = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return helper.buildProgressNotification(this, R.drawable.ic_transfer, tap,
            downloads.firstOrNull()?.video?.title, downloads, notMetRequirements)
    }
}
