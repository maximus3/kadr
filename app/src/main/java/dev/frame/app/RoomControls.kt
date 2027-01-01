@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.frame.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.net.toUri
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.Alignment
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.datasource.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.Download
import kotlinx.coroutines.*
import java.net.Inet4Address
import kotlin.math.abs

internal fun roomAddress(context: Context, online: Boolean): String {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    // An offline Wi-Fi LAN can coexist with a cellular default route.
    @Suppress("DEPRECATION")
    val networks = listOfNotNull(cm.activeNetwork) + cm.allNetworks
    for (network in networks.distinct()) {
        val caps = cm.getNetworkCapabilities(network) ?: continue
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != online) continue
        if (!online && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue
        val addresses = cm.getLinkProperties(network)?.linkAddresses ?: continue
        addresses.map { it.address }.firstOrNull {
            it is Inet4Address && if (online) RoomProtocol.onlineAddress(it.hostAddress.orEmpty())
                else it.isSiteLocalAddress || it.isLinkLocalAddress
        }?.hostAddress?.let { return it }
    }
    error("No LAN")
}

@Composable
internal fun RoomDialog(host: RoomHost?, initial: String, setHost: (RoomHost?) -> Unit,
                        join: (String) -> Unit, dismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var link by remember(initial) { mutableStateOf(initial) }
    var problem by remember { mutableStateOf("") }
    var online by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var count by remember(host) { mutableIntStateOf(0) }
    LaunchedEffect(host) {
        if (host != null) while (isActive) {
            count = host.viewers()
            delay(1000)
        }
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 610.dp).fillMaxWidth(.94f).padding(vertical=8.dp),
            shape = Shape, color = Panel) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Смотреть вместе",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    TextButton(dismiss,Modifier.remoteFocus()) { Text("Готово") }
                }
                if (host == null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FilterChip(!online,{ online = false; problem = "" },{ Text("В одной сети") },
                            Modifier.remoteFocus(),enabled = !creating)
                        FilterChip(online,{ online = true; problem = "" },{ Text("Через интернет") },
                            Modifier.remoteFocus(),enabled = !creating)
                    }
                    if (online) Text("Включите Tailscale на обоих устройствах. Дайте гостю доступ к устройству ведущего, затем отправьте ссылку комнаты.")
                    OutlinedTextField(link, { link = it.trim().take(256) }, Modifier.fillMaxWidth(),
                        label = { Text("Ссылка от ведущего") }, maxLines = 3)
                    if (link.isNotEmpty() && !isInvite(link)) Text("Нужна полная ссылка с IP-адресом и кодом после #.")
                    Button({ join(link) }, Modifier.fillMaxWidth().remoteFocus(), enabled = !creating && isInvite(link)) {
                        Text("Подключиться")
                    }
                    OutlinedButton({
                        creating = true
                        scope.launch {
                            var pending: RoomHost? = null
                            try {
                                withContext(Dispatchers.IO) {
                                    val html = context.assets.open("Guest.html").use { it.readBytes() }
                                    pending = RoomHost(roomAddress(context,online),html)
                                }
                                setHost(pending)
                                pending = null
                                problem = ""
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { problem = if (online) "Проверьте, что Tailscale подключён и разрешены входящие соединения." else "Не удалось создать комнату. Проверьте Wi-Fi или Ethernet." }
                            finally { pending?.close(); creating = false }
                        }
                    }, Modifier.fillMaxWidth().remoteFocus(), enabled = !creating) { Text("Создать комнату") }
                    if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
                } else {
                    Text((if (host.online) "Онлайн" else "Локально") + "  ·  Вы ведущий  ·  Гостей $count", color = Lime)
                    Text(host.link)
                    Button({
                        clipboard.setText(AnnotatedString(host.link))
                        Toast.makeText(context,"Ссылка скопирована", Toast.LENGTH_SHORT).show()
                    }, Modifier.fillMaxWidth().remoteFocus()) { Text("Скопировать ссылку") }
                    Text("Отправьте ссылку гостям и включите видео. Комната останется открытой при смене фильма.")
                    OutlinedButton({ setHost(null); dismiss() }, Modifier.fillMaxWidth().remoteFocus()) { Text("Закрыть комнату") }
                }
                Text(if (host?.online ?: online) "Гости могут сохранить видео. Передавайте только разрешённые материалы." else "В доверенной сети гости получают файл или адрес видео по HTTP без шифрования.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun Frame.broadcast(video: Video, saved: Download?): Broadcast {
    val uri = if (video.local) video.url.toUri() else saved?.let { published(it.request.id) }
    val actual = saved?.let { resolved(it.request) }
    val url = actual?.uri?.toString() ?: video.url
    val file = when {
        uri != null -> {
            val length = contentResolver.openAssetFileDescriptor(uri,"r")?.use { it.length }
            require(length != null && length > 0)
            val mime = contentResolver.getType(uri)?.takeIf { it.matches(Regex("video/[A-Za-z0-9.+-]+")) } ?: "video/mp4"
            RoomFile(length,mime) { offset ->
                DataSourceInputStream(ContentDataSource(this),DataSpec.Builder().setUri(uri).setPosition(offset).build())
            }
        }
        saved != null && actual != null && mediaType(url) != "HLS" &&
            actual.mimeType != "application/x-mpegURL" && !actual.publicFile -> {
            require(saved.bytesDownloaded > 0)
            val mime = when (mediaType(url)) { "MKV" -> "video/x-matroska"; "WebM" -> "video/webm"; else -> "video/mp4" }
            RoomFile(saved.bytesDownloaded,mime) { offset -> cachedStream(actual.uri,offset) }
        }
        else -> null
    }
    require(file != null || secure(url) != null)
    return Broadcast(title=video.title, remote=if (file == null) url else "", file=file)
}

@Composable
internal fun BindRoom(host: RoomHost, player: ExoPlayer, app: Frame, video: Video, saved: Download?, resumed: Boolean) {
    val foreground by rememberUpdatedState(resumed)
    var preparing by remember(host) { mutableStateOf(false) }
    if (preparing) {
        androidx.compose.ui.window.Popup(alignment = Alignment.Center) {
            Surface(shape=Shape, color=Panel) {
                Text("Готовим совместный старт…",Modifier.padding(12.dp))
            }
        }
    }
    DisposableEffect(host,player) { onDispose { host.video = Broadcast(revision=host.video.revision + 1) } }
    LaunchedEffect(host,player) {
        var state = try { withContext(Dispatchers.IO) { app.broadcast(video,saved) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            Toast.makeText(app,"Это видео нельзя передать в комнату. Откройте локальный MP4.",Toast.LENGTH_LONG).show()
            return@LaunchedEffect
        }
        var wasPlaying = false
        var revision = host.video.revision
        while (isActive) {
            val now = monotonic()
            val position = player.currentPosition.coerceAtLeast(0) / 1000.0
            val speed = player.playbackParameters.speed.toDouble()
            val playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            val seek = abs(position - state.position - state.rate * (now-state.anchor)) > 0.45
            val changed = playing != wasPlaying || seek || speed != state.speed
            if (changed) revision++
            wasPlaying = playing
            state = state.copy(position=position,anchor=now,speed=speed,revision=revision,
                rate=if (player.isPlaying) speed else 0.0,preparing=false)
            // Synchronize explicit starts and seeks only. A guest reconnect or a
            // short buffering event must never interrupt the host.
            if (changed && playing && foreground && host.hasNativeViewer()) {
                preparing = true
                player.pause()
                host.video = state.copy(rate=0.0,preparing=true)
                val limit = now + 5
                fun stillWaiting() = foreground && !player.playWhenReady && player.playerError == null &&
                    abs(player.currentPosition / 1000.0 - position) < 0.45
                while (stillWaiting() && (host.waiting(revision) || player.playbackState != Player.STATE_READY) && monotonic() < limit) delay(25)
                if (stillWaiting()) {
                    state = state.copy(rate=speed,anchor=monotonic() + (if (host.online) 1.2 else 0.55))
                    host.video = state
                    while (stillWaiting() && monotonic() < state.anchor) delay(10)
                    if (stillWaiting()) player.play()
                }
                preparing = false
            } else host.video = state
            delay(60)
        }
    }
}
