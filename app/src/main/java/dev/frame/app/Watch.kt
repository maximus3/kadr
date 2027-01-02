@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.frame.app

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.KeyEvent
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.*
import androidx.media3.exoplayer.offline.Download
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun Watch(video: Video, saved: Download?, play: (Video) -> Unit, host: RoomHost?, room: () -> Unit, exit: () -> Unit) {
    val activity = LocalContext.current as Activity
    DisposableEffect(activity) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        val old = activity.requestedOrientation
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            activity.requestedOrientation = old
            bars.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    // Replace both the player and its AndroidView, keeping fullscreen and orientation across episodes.
    key(video) { Playback(video, saved, play, host, room, exit) }
}

@Composable
private fun Playback(initial: Video, saved: Download?, play: (Video) -> Unit, host: RoomHost?, room: () -> Unit, exit: () -> Unit) {
    val tv = LocalTv.current
    val activity = LocalContext.current as Activity
    val app = activity.application as Frame
    var error by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(true) }
    var choosingQuality by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    var video by remember { mutableStateOf(initial) }
    val rewind = remember { if (saved == null && !initial.local) app.newRewind() else null }
    val player = remember {
        playbackBuilder(activity).setSeekBackIncrementMs(10000).setSeekForwardIncrementMs(10000).build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            addListener(object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) { error = true }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) started = true
                    ended = state == Player.STATE_ENDED
                }
            })
            try {
                setMediaSource(app.source(video, saved, rewind?.cache), video.position)
                prepare()
                playWhenReady = true
            } catch (_: IllegalStateException) {
                error = true
            }
        }
    }
    fun save(flush: Boolean = false) {
        if (!started || player.duration < 1) return
        if (player.currentPosition < 1000 && !ended && player.duration > 5000) return
        app.record(video.checkpoint(player.currentPosition, player.duration, ended), flush)
    }
    fun changeQuality(source: Source) {
        if (saved != null || source.url == video.url || host?.video?.preparing == true) return
        val at = if (started) player.currentPosition.coerceAtLeast(0) else video.position
        val next = video.atQuality(source, at)
        save()
        try {
            val media = app.source(next, null, rewind?.cache)
            started = false
            ended = false
            error = false
            video = next
            // Reuse ExoPlayer so playWhenReady, speed and fullscreen survive the switch.
            player.setMediaSource(media, at)
            player.prepare()
        } catch (_: IllegalStateException) {
            error = true
        }
    }
    LaunchedEffect(player) { while (true) { delay(5000); save() } }
    LifecycleResumeEffect(player) {
        resumed = true
        onPauseOrDispose {
            resumed = false
            if (player.playbackState != Player.STATE_IDLE) { save(true); player.pause() }
        }
    }
    DisposableEffect(player) {
        val checkpoint = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) save(true)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) save(true)
            }
        }
        player.addListener(checkpoint)
        onDispose {
            player.removeListener(checkpoint)
            save(true)
            player.release()
            rewind?.close()
        }
    }
    if (host != null) key(video.url) { BindRoom(host,player,app,video,saved,resumed) }
    BackHandler(onBack = exit)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { context ->
            object : PlayerView(context) {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    // With controls visible Media3 handles directional navigation and media keys.
                    if (tv && !isControllerFullyVisible && event.action == KeyEvent.ACTION_DOWN) {
                        when (event.keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> player?.seekBack()
                            KeyEvent.KEYCODE_DPAD_RIGHT -> player?.seekForward()
                            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                                if (player?.playWhenReady == true) player?.pause() else player?.play()
                                showController()
                            }
                            else -> return super.dispatchKeyEvent(event)
                        }
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }
            }.apply {
                layoutParams = ViewGroup.LayoutParams(-1, -1)
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                setShowNextButton(false)
                setShowPreviousButton(false)
                setShowSubtitleButton(true)
                setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visible = it == 0 })
                if (!tv) setFullscreenButtonClickListener { landscape ->
                    activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
                this.player = player
                keepScreenOn = true
                if (tv) post {
                    findViewById<android.view.View>(androidx.media3.ui.R.id.exo_play_pause)?.requestFocus()
                }
            }
        }, modifier = Modifier.fillMaxSize())
        if (visible || error || choosingQuality) Row(Modifier.fillMaxWidth().background(Color.Black.copy(.52f)).safeDrawingPadding(),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(exit, Modifier.focusProperties { canFocus = !tv }.remoteFocus()) { Icon(Icons.Rounded.Close, "Закрыть плеер") }
            Text(video.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (saved == null && !ended && !error) {
                QualityMenu(video, choosingQuality, { choosingQuality = it }, ::changeQuality)
            }
            TextButton(room,Modifier.remoteFocus()) { Text(if (host == null) "Вместе" else "Моя комната") }
        }
        if (ended && started && !error && app.autoplay && (video.series != null || saved != null || video.local)) {
            NextPrompt(app, video, resumed, play)
        }
        if (error) AlertDialog(onDismissRequest = exit, title = { Text("Видео не открылось") },
            text = {
                Column {
                    Text(when {
                        saved != null -> "Скачанные данные неполные или формат не поддерживается. Попробуйте загрузить видео заново."
                        video.local -> "Проверьте доступ к файлу и его формат."
                        else -> "Проверьте сеть. Возможно, срок ссылки истёк или сайт разрешает просмотр только на своей странице."
                    })
                    if (saved == null) QualityMenu(video, choosingQuality, { choosingQuality = it }, ::changeQuality)
                }
            }, confirmButton = { Button({ if (player.mediaItemCount == 0) exit() else { error = false; player.prepare(); player.play() } }, Modifier.remoteFocus()) { Text("Повторить") } },
            dismissButton = { TextButton(exit, Modifier.remoteFocus()) { Text("Закрыть") } })
    }
}

@Composable
private fun QualityMenu(video: Video, open: Boolean, setOpen: (Boolean) -> Unit, choose: (Source) -> Unit) {
    if (video.streams.size < 2) return
    Box {
        TextButton({ setOpen(true) }, Modifier.remoteFocus()) {
            Text(video.media?.quality ?: "Качество")
            Icon(Icons.Rounded.ArrowDropDown, "Качество видео")
        }
        DropdownMenu(expanded = open, onDismissRequest = { setOpen(false) }) {
            for (source in video.streams) {
                DropdownMenuItem(text = { Text(source.quality) }, modifier = Modifier.remoteFocus(),
                    trailingIcon = { if (source.url == video.url) Icon(Icons.Rounded.Check, "Выбрано") },
                    onClick = { setOpen(false); choose(source) })
            }
        }
    }
}

private const val COUNTDOWN = 10

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun NextPrompt(app: Frame, video: Video, resumed: Boolean, play: (Video) -> Unit) {
    var target by remember { mutableStateOf<UpNext?>(null) }
    var seconds by remember { mutableIntStateOf(COUNTDOWN) }
    var canceled by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val start = remember { FocusRequester() }
    val latestPlay by rememberUpdatedState(play)

    if (canceled) return
    LaunchedEffect(Unit) {
        try {
            target = app.upNext(video)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failure = "Не удалось прочитать список серий."
        }
    }
    val next = target
    if (failure != null) {
        AlertDialog(onDismissRequest = { canceled = true }, title = { Text("Автопереход недоступен") },
            text = { Text(failure.orEmpty()) },
            confirmButton = { Button({ canceled = true }, Modifier.remoteFocus()) { Text("Закрыть") } })
        return
    }
    if (next == null) return

    // A background app must not launch playback or consume the remaining countdown.
    LaunchedEffect(resumed, seconds) {
        if (!resumed) return@LaunchedEffect
        if (seconds > 0) {
            delay(1000)
            if (seconds > 0) seconds--
        } else try {
            val following = next.open()
            ensureActive()
            if (!canceled) latestPlay(following)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = (e as? SiteMessage)?.reason ?: "Не удалось открыть серию. Проверьте сеть и вход на сайт."
        }
    }
    AlertDialog(onDismissRequest = { canceled = true },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (seconds == 0) "Открываем серию…" else "Следующая серия",
                    Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 20.sp)
                if (seconds > 0) Text("$seconds с", Modifier.background(Ink, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 5.dp), color = Lime, fontSize = 17.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(next.title, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (seconds > 0) LinearProgressIndicator(progress = { seconds.toFloat() / COUNTDOWN },
                    modifier = Modifier.fillMaxWidth(), trackColor = Ink)
                else LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = Ink)
            }
        },
        confirmButton = {
            Button({ seconds = 0 }, Modifier.focusRequester(start).remoteFocus(), enabled = seconds > 0) {
                Text("Смотреть сейчас")
            }
            val input = LocalInputModeManager.current
            val tv = LocalTv.current
            LaunchedEffect(Unit) {
                if (tv) input.requestInputMode(InputMode.Keyboard)
                start.requestFocus()
            }
        },
        dismissButton = { TextButton({ canceled = true }, Modifier.remoteFocus()) { Text("Отмена") } })
}
