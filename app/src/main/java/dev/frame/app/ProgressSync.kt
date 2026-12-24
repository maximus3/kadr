package dev.frame.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.webkit.CookieManager
import android.webkit.WebSettings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private const val PROGRESS_JOB = 306

// The queue contains catalogue IDs and timestamps only, never cookies, filenames or CDN URLs.
fun playbackFields(ref: SiteMedia, position: Long, duration: Long): Map<String, String>? {
    if (duration <= 0 || position <= 0) return null
    val episode = ref.episode
    fun valid(value: String) = (value.toLongOrNull() ?: 0) > 0
    if (!valid(ref.post) || !valid(ref.voice)) return null
    if (episode != null && (!valid(episode.season) || !valid(episode.number))) return null
    return mapOf("post_id" to ref.post, "translator_id" to ref.voice,
        "season" to (episode?.season ?: "0"), "episode" to (episode?.number ?: "0"),
        "current_time" to (position.coerceAtMost(duration) / 1000.0).toString(),
        "duration" to (duration / 1000.0).toString())
}

fun accountId(cookies: String): String? = cookies.split(';').map { it.trim() }
    .firstOrNull { it.startsWith("dle_user_id=") }?.substringAfter('=')
    ?.takeIf { (it.toLongOrNull() ?: 0L) > 0 }

class ProgressSync(private val app: Frame) {
    private val queue = app.getSharedPreferences("pending_progress", 0)
    private val prefs = app.getSharedPreferences("library", 0)
    private val scheduler = app.getSystemService(JobScheduler::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(15, TimeUnit.SECONDS).build()
    }
    var enabled by mutableStateOf(prefs.getBoolean("sync", true))
        private set
    var pending by mutableIntStateOf(queue.all.size)
        private set
    var status by mutableStateOf("")
        private set
    private var last: String? = null

    fun enable(value: Boolean) {
        enabled = value
        prefs.edit { putBoolean("sync", value) }
        if (!value) clear()
    }

    @Synchronized fun clear() {
        queue.edit { clear() }
        last = null
        pending = 0
        status = ""
        scheduler.cancel(PROGRESS_JOB)
    }

    fun schedule() {
        if (!enabled || pending == 0 || scheduler.getPendingJob(PROGRESS_JOB) != null) return
        val job = JobInfo.Builder(PROGRESS_JOB, ComponentName(app, ProgressJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
            .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()
        runCatching { scheduler.schedule(job) }
    }

    private fun cookies(site: String) = CookieManager.getInstance().getCookie("$site/").orEmpty()

    @Synchronized fun enqueue(video: Video) {
        val site = app.site
        if (!enabled || site.isEmpty()) return
        val ref = video.siteMedia() ?: return
        if (!belongs(ref.page, site)) return
        val fields = playbackFields(ref, if (video.watched) video.duration else video.position, video.duration) ?: return
        val user = accountId(cookies(site))
        if (user == null) {
            status = "Для синхронизации войдите на сайт"
            return
        }
        val key = listOf(site, user, ref.post, ref.episode?.season, ref.episode?.number).joinToString("|")
        val item = JSONObject().put("site", site).put("user", user)
            .put("fields", JSONObject(fields)).put("at", System.currentTimeMillis())
        val stamp = key + fields.toString()
        if (stamp == last) return
        last = stamp
        queue.edit { putString(key, item.toString()) }
        pending = queue.all.size
        status = ""
        schedule()
        if (!mutex.isLocked) scope.launch { flush() }
    }

    private fun send(item: JSONObject): Boolean {
        val site = item.getString("site")
        if (!enabled || site != app.site || origin(site) != site) return false
        // Bind the exact cookie snapshot to the owner of the queued event.
        val header = cookies(site)
        if (accountId(header) != item.getString("user")) return false
        val fields = item.getJSONObject("fields")
        val body = FormBody.Builder().apply {
            for (key in fields.keys()) add(key, fields.getString(key))
        }.build()
        val request = Request.Builder().url("$site/ajax/send_save/?t=${System.currentTimeMillis()}")
            .header("Cookie", header).header("User-Agent", WebSettings.getDefaultUserAgent(app))
            .header("Origin", site).header("Referer", "$site/").header("X-Requested-With", "XMLHttpRequest")
            .post(body).build()
        return client.newCall(request).execute().use { response ->
            response.isSuccessful && JSONObject(response.peekBody(65536).string()).optString("success") in setOf("1", "true")
        }
    }

    suspend fun flush(): Boolean = mutex.withLock {
        val items = queue.all.mapNotNull { (key, value) ->
            val raw = value as? String ?: return@mapNotNull null
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@mapNotNull null
            Triple(key, raw, obj)
        }.sortedBy { it.third.optLong("at") }
        for ((key, raw, obj) in items) {
            currentCoroutineContext().ensureActive()
            if (queue.getString(key, null) != raw) continue
            if (!enabled || app.site.isBlank()) break
            if (obj.optString("site") != app.site || obj.optString("user") != accountId(cookies(app.site))) {
                status = "Нужен вход в исходный аккаунт"
                continue
            }
            if (!runCatching { send(obj) }.getOrDefault(false)) {
                status = "Ожидаем сеть или подтверждение сайта"
                break
            }
            synchronized(this) {
                if (queue.getString(key, null) == raw) queue.edit { remove(key) }
                pending = queue.all.size
                if (pending == 0) status = "Сайт подтвердил сохранение"
            }
        }
        pending > 0 && enabled
    }
}

class ProgressJob : JobService() {
    private var work: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        work = CoroutineScope(Dispatchers.IO).launch {
            val retry = (application as Frame).sync.flush()
            withContext(Dispatchers.Main) { jobFinished(params, retry) }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return (application as Frame).sync.pending > 0
    }
}

@Composable
fun SyncSetting(app: Frame) {
    val sync = app.sync
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("Сохранять прогресс на HDRezka")
            Text(when {
                !sync.enabled -> "Только на устройстве"
                sync.pending > 0 -> "В очереди: ${sync.pending}. " + sync.status
                else -> sync.status.ifBlank { "Для видео из каталога после входа" }
            }, fontSize = 12.sp, color = Muted)
        }
        Switch(sync.enabled, sync::enable, Modifier.remoteFocus())
    }
}
