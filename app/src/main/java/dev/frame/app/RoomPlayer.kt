@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.frame.app

import android.app.Activity
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.ui.input.key.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.*
import androidx.media3.datasource.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.*
import java.io.IOException
import java.io.InputStream

private class GuestSource(val client: RoomClient, val path: String) : BaseDataSource(true) {
    private var stream: InputStream? = null
    private var current: Uri? = null
    override fun getUri() = current
    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val (input, size) = client.file(dataSpec.uri.path ?: path, dataSpec.position, dataSpec.length)
        stream = input
        current = dataSpec.uri
        transferStarted(dataSpec)
        return size
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = checkNotNull(stream).read(buffer,offset,length)
        if (n > 0) bytesTransferred(n)
        return n
    }
    override fun close() {
        val opened = stream ?: return
        stream = null
        current = null
        try { opened.close() } finally { transferEnded() }
    }
}

private class Offset {
    private val samples = ArrayDeque<Pair<Double,Double>>()
    fun add(t1: Double, t2: Double, t3: Double, t4: Double): Double? {
        val rtt = (t4-t1)-(t3-t2)
        if (rtt in -0.001..1.0 && t3 >= t2) {
            samples.addLast(rtt to ((t2-t1)+(t3-t4))/2)
            if (samples.size > 40) samples.removeFirst()
        }
        if (samples.size < 5) return null
        return samples.sortedBy { it.first }.take(5).map { it.second }.sorted()[2]
    }
}

// ExoPlayer is driven exclusively from the main dispatcher. Network IO and
// local range reads run independently of player and UI callbacks.
@Composable
fun GuestPlayer(link: String, exit: () -> Unit) {
    val context = LocalContext.current
    // Guest URLs must not inherit the viewer's site credentials or load local files.
    val streams = remember {
        val client = OkHttpClient.Builder().followSslRedirects(false).addInterceptor { chain ->
            if (!chain.request().url.isHttps) throw IOException("HTTPS required")
            chain.proceed(chain.request())
        }.build()
        DefaultMediaSourceFactory(OkHttpDataSource.Factory(client))
    }
    val activity = context as Activity
    DisposableEffect(activity) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) }
    }
    var controls by remember { mutableStateOf(true) }
    var trim by remember { mutableIntStateOf(0) }
    val screen = remember { FocusRequester() }
    LaunchedEffect(controls,trim) {
        if (controls) delay(3500)
        controls = false
        screen.requestFocus()
    }
    var notice by remember { mutableStateOf("Сверяем часы…") }
    val player = remember(link) {
        ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
        }
    }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(player) {
        resumed = true
        onPauseOrDispose { resumed = false; player.pause() }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    BackHandler(onBack = exit)
    LaunchedEffect(player,resumed) {
        if (!resumed) return@LaunchedEffect
        val client = RoomClient(link)
        val drift = RoomDrift(client.online)
        var clock = Offset()
        var lastOk = monotonic()
        var lastNetworkCheck = Double.NEGATIVE_INFINITY
        var revision = -1
        var source = ""
        var ready = -1
        var scheduled: Job? = null
        var lastSeek = 0.0
        while (isActive) {
            val t1 = monotonic()
            try {
                val state = withContext(Dispatchers.IO) {
                    if (client.online && t1 - lastNetworkCheck > 1) {
                        roomAddress(context,true)
                        lastNetworkCheck = t1
                    }
                    client.state(ready)
                }
                val now = monotonic()
                val offset = clock.add(t1,state.getDouble("received"),state.getDouble("sent"),now)
                lastOk = now
                if (offset == null) { delay(35); continue }
                val src = state.getString("src")
                val rev = state.getInt("revision")
                val rate = state.getDouble("rate")
                val anchor = state.getDouble("anchor") - offset + trim / 1000.0
                val position = state.getDouble("position")
                if (rate !in 0.0..3.0 || position !in 0.0..1e8 || (src.isNotEmpty() && kotlin.math.abs(now-anchor)>86400)) throw IOException()
                val target = ((position + maxOf(0.0, now-anchor)*rate)*1000).toLong()
                if (src.isEmpty()) {
                    drift.reset()
                    if (source.isNotEmpty()) { scheduled?.cancel(); player.stop(); player.clearMediaItems() }
                    notice = "Ведущий выбирает видео"
                    source = ""
                    ready = -1
                } else if (src != source || rev != revision) {
                    drift.reset()
                    scheduled?.cancel()
                    player.pause()
                    if (src != source) {
                        val media = when {
                            client.isFile(src) -> {
                                val item = MediaItem.fromUri("kadr-room://local$src")
                                val factory = DataSource.Factory { GuestSource(client,src) }
                                if (src.endsWith(".m3u8")) HlsMediaSource.Factory(factory).createMediaSource(item)
                                else ProgressiveMediaSource.Factory(factory).createMediaSource(item)
                            }
                            !client.online && secure(src) != null -> streams.createMediaSource(MediaItem.fromUri(src))
                            else -> throw IOException("Unsupported room source")
                        }
                        player.setMediaSource(media,target)
                        player.prepare()
                    } else player.seekTo(target)
                    notice = "Подготовка видео…"
                    source = src
                    revision = rev
                    ready = -1
                    lastSeek = now
                } else if (player.playerError != null) {
                    notice = "Источник недоступен. Попросите ведущего открыть локальный MP4."
                } else if (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED) {
                    ready = rev
                    if (rate == 0.0 || state.getBoolean("preparing")) {
                        drift.reset()
                        scheduled?.cancel()
                        player.pause()
                        if (kotlin.math.abs(player.currentPosition-target)>80 && now-lastSeek>0.5) {
                            player.seekTo(target)
                            lastSeek = now
                        }
                        notice = if (state.getBoolean("preparing")) "Ожидаем ведущего" else "Пауза"
                    } else {
                        notice = ""
                        val delta = target-player.currentPosition
                        val confirmed = drift.confirmed(delta/1000.0, rate)
                        val step = if (client.online) 0.02 else 0.04
                        val correction = when {
                            !confirmed -> 0.0
                            kotlin.math.abs(delta) > (if (client.online) 550 else 180) * rate && now-lastSeek>1 -> {
                                player.seekTo(target)
                                lastSeek = now
                                drift.reset()
                                0.0
                            }
                            else -> (delta / (1000.0 * rate)).coerceIn(-step, step)
                        }
                        val speed = (rate * (1 + correction)).toFloat().coerceIn(0.1f,3f)
                        if (player.playbackParameters.speed != speed) player.setPlaybackSpeed(speed)
                        if (!player.playWhenReady && scheduled?.isActive != true) {
                            scheduled = launch {
                                delay(((anchor-monotonic())*1000).toLong().coerceIn(0,2000))
                                player.play()
                            }
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                drift.reset()
                if (monotonic()-lastOk>5) {
                    scheduled?.cancel()
                    player.pause()
                    if (source.isNotEmpty()) { player.clearMediaItems(); source = ""; clock = Offset() }
                    ready = -1
                    notice = if (client.online) "Проверьте подключение к Tailscale и доступ к ведущему." else "Нет связи. Проверьте Wi-Fi, адрес и доступ к локальной сети."
                }
                delay(400)
            }
            delay(100)
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()
        .focusRequester(screen).onPreviewKeyEvent {
            if (!controls && it.type == KeyEventType.KeyDown &&
                it.key in listOf(Key.DirectionCenter,Key.Enter,Key.DirectionUp,Key.DirectionLeft,Key.DirectionRight,Key.DirectionDown)) {
                controls = true
                true
            } else false
        }.clickable { controls = !controls }) {
        AndroidView(factory = {
            PlayerView(it).apply {
                useController = false
                isFocusable = false
                isClickable = false
                this.player = player
                keepScreenOn = true
                setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
            }
        },modifier=Modifier.fillMaxSize())
        if (notice.isNotEmpty()) Text(notice,Modifier.align(Alignment.Center).background(Color.Black.copy(.7f)).padding(12.dp))
        if (controls) Row(Modifier.align(Alignment.TopCenter).fillMaxWidth()
            .background(Color.Black.copy(.74f)).padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
            TextButton(exit, Modifier.remoteFocus()) { Text("Выйти") }
            Spacer(Modifier.weight(1f))
            TextButton({ trim = (trim-10).coerceAtLeast(-500) }, Modifier.remoteFocus()) { Text("−10") }
            Text("Сдвиг $trim мс",style=MaterialTheme.typography.bodySmall)
            TextButton({ trim = (trim+10).coerceAtMost(500) }, Modifier.remoteFocus()) { Text("+10") }
        }
    }
}
