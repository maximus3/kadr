@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.frame.app

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadService
import kotlinx.coroutines.*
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

val Lime = Color(0xffcbf962)
val Ink = Color(0xff0d1014)
val Panel = Color(0xff191e25)
val Muted = Color(0xffa4adbb)
val Shape = RoundedCornerShape(22.dp)
private val frameColors = darkColorScheme(primary = Lime, onPrimary = Ink, background = Ink,
    surface = Panel, surfaceContainer = Panel, surfaceContainerHigh = Color(0xff212731),
    primaryContainer = Lime, onPrimaryContainer = Ink, secondaryContainer = Lime,
    onSecondaryContainer = Ink, onSurfaceVariant = Muted, outline = Color(0xff464e59),
    onSurface = Color.White, onBackground = Color.White)

class MainActivity : ComponentActivity() {
    private var incoming by mutableStateOf<Intent?>(null)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        incoming = intent
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        if (savedInstanceState == null) incoming = intent
        val app = application as Frame
        setContent {
            MaterialTheme(colorScheme = frameColors) {
                val mode = app.mode
                if (mode == null) Welcome(app::chooseMode)
                else {
                    val tv = mode == DisplayMode.TV
                    LaunchedEffect(tv) {
                        requestedOrientation = if (tv) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    }
                    CompositionLocalProvider(LocalTv provides tv) { Shell(app) }
                }
            }
        }
    }

    @Composable private fun Shell(app: Frame) {
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var website by rememberSaveable { mutableStateOf<String?>(null) }
        var film by rememberSaveable { mutableStateOf<String?>(null) }
        var opening by remember { mutableStateOf<Job?>(null) }
        var resolving by remember { mutableStateOf(false) }
        var playing by remember { mutableStateOf<Video?>(null) }
        var offline by remember { mutableStateOf<Download?>(null) }
        var mirrorDialog by rememberSaveable { mutableStateOf(false) }
        var host by remember { mutableStateOf<RoomHost?>(null) }
        var guest by remember { mutableStateOf<String?>(null) }
        var roomDialog by remember { mutableStateOf<String?>(null) }
        DisposableEffect(host) {
            val current = host
            onDispose { current?.close() }
        }
        var draft by remember { mutableStateOf<Video?>(null) }
        var refresh by remember { mutableIntStateOf(0) }
        var downloads by remember { mutableStateOf<List<Download>>(emptyList()) }
        val pages = rememberSaveableStateHolder()
        var files by remember { mutableStateOf<List<Copy>>(emptyList()) }
        var scan by remember { mutableStateOf(false) }
        val extras = remember(files, downloads) { app.untracked(files, downloads) }
        val copies = remember(extras, downloads) {
            downloads.filter { it.state == Download.STATE_COMPLETED }.map { app.copyOf(it) } + extras
        }
        var foreground by remember { mutableStateOf(false) }
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        val scope = rememberCoroutineScope()
        fun notice(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        fun fileDialog(open: () -> Unit) {
            try { open() }
            catch (_: android.content.ActivityNotFoundException) {
                notice("Устройство не поддерживает выбор файлов. Попробуйте «Найти все» в загрузках.")
            }
        }
        fun enqueue(video: Video) {
            if (downloads.any { it.request.id == video.id }) {
                notice("Видео уже в загрузках")
            } else {
                if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                app.queue(video) { message -> if (message != null) notice(message) else refresh++ }
            }
            tab = 1
            website = null
            draft = null
            film = null
            pages.removeState("detail")
        }
        fun enqueueSeries(plans: List<EpisodePlan>) {
            scope.launch {
                try {
                    val count = app.queueEpisodes(plans)
                    if (count > 0 && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                    val skipped = plans.size - count
                    notice("Добавлено серий: $count" + if (skipped > 0) ". Уже в загрузках: $skipped" else "")
                    refresh++
                    film = null
                    pages.removeState("detail")
                    tab = 1
                } catch (_: java.io.IOException) { notice("Не удалось прочитать очередь. Повторите попытку.") }
            }
        }
        val scanPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            app.enableScan(it.values.any { allowed -> allowed })
            if (!app.scanning()) notice("Доступ не выдан. Можно выбрать видео вручную.")
            refresh++
        }
        val link = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) scope.launch {
                val count = app.linkFiles(uris)
                notice("Добавлено файлов: $count из ${uris.size}")
                refresh++
            }
        }
        var exporting by remember { mutableStateOf<Download?>(null) }
        var writing by remember { mutableStateOf(false) }
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/*")) { target ->
            val job = exporting
            exporting = null
            if (job != null && target != null) scope.launch {
                writing = true
                try {
                    app.export(job, target)
                    app.linkFiles(listOf(target))
                    refresh++
                    external(target)
                } catch (_: Exception) {
                    notice("Копия не сохранена полностью. Проверьте свободное место.")
                } finally { writing = false }
            }
        }
        fun play(video: Video) {
            if (opening?.isActive == true) return
            opening = scope.launch {
                try {
                    resolving = video.url.isEmpty()
                    val candidate = if (resolving) app.resolveStream(video) else video
                    var saved = downloads.find { it.request.id == candidate.id && it.state == Download.STATE_COMPLETED }
                    if (saved == null && (candidate.downloaded || candidate.url.startsWith("kadr:"))) {
                        downloads = app.downloads()
                        saved = downloads.find { it.request.id == candidate.id && it.state == Download.STATE_COMPLETED }
                        if (saved == null) {
                            notice("Файл больше не доступен в загрузках.")
                            return@launch
                        }
                    }
                    val item = if (saved != null) app.store.enrich(saved.video) else candidate
                    val previous = app.history.find { it.samePlayback(item) }
                    offline = saved
                    ensureActive()
                    val position = if (candidate.position > 0) candidate else previous ?: candidate
                    playing = item.withProgress(position).let {
                        if (it.watched) it.copy(position = 0, watched = false) else it
                    }
                    draft = null
                } catch (e: java.io.IOException) {
                    notice((e as? SiteMessage)?.reason ?: "Не удалось открыть видео. Проверьте подключение.")
                } finally {
                    resolving = false
                }
            }
        }
        val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null && uri.scheme == "content") {
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                scope.launch {
                    val name = withContext(Dispatchers.IO) {
                        runCatching {
                            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                        }.getOrNull()
                    }
                    play(Video(uri.toString(), name ?: "Видео с устройства"))
                }
            }
        }

        LifecycleResumeEffect(Unit) {
            foreground = true
            onPauseOrDispose {
                opening?.cancel()
                foreground = false
            }
        }
        LaunchedEffect(foreground, tab, refresh, website, film) {
            if (foreground) {
                scan = app.scanning()
                files = app.deviceFiles()
            }
        }
        LaunchedEffect(foreground, tab, refresh, website, film) {
            if (!foreground) return@LaunchedEffect
            do {
                downloads = app.downloads()
                delay(800)
            } while (tab == 1 || downloads.any { it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_QUEUED })
        }
        LaunchedEffect(foreground) {
            if (!foreground) return@LaunchedEffect
            // Let the service resume queued entries after a process restart. Individual stop reasons persist.
            delay(600)
            if (app.manager.downloadsPaused && (app.manager.currentDownloads.isNotEmpty() || !app.manager.isInitialized)) {
                DownloadService.start(app, Transfers::class.java)
            }
        }
        LaunchedEffect(incoming) {
            val item = incoming ?: return@LaunchedEffect
            incoming = null
            guest = null
            roomDialog = null
            opening?.cancel()
            playing = null
            website = null
            film = null
            pages.removeState("detail")
            draft = null
            when (item.action) {
                "dev.frame.DOWNLOADS" -> tab = 1
                Intent.ACTION_SEND -> {
                    val url = item.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()
                    if (isInvite(url)) roomDialog = url
                    else if (belongs(url, app.site) && mediaType(url) == null) film = url
                    else draft = Video(url.take(8192), "")
                }
            }
        }

        Surface(Modifier.fillMaxSize(), color = Ink) {
            when {
                guest != null -> GuestPlayer(guest!!) { guest = null }
                playing != null -> Watch(playing!!, offline, ::play, host, { roomDialog = "" }) { playing = null }
                website != null -> Site(app, website!!, copies, ::play, ::external,
                    { url -> website = null; pages.removeState("detail"); film = url },
                    { website = null; refresh++ },
                    { video -> draft = video })
                film != null -> pages.SaveableStateProvider("detail") {
                    FilmScreen(app, film!!, copies, { film = null; pages.removeState("detail") },
                        { website = app.site + "/" }, ::play, ::external, ::enqueue,
                        downloads.map { it.video.title }.toSet(), ::enqueueSeries)
                }
                else -> {
                    BackHandler(tab != 0) { tab = 0 }
                    val content: @Composable () -> Unit = {
                        pages.SaveableStateProvider(tab) {
                            when (tab) {
                                0 -> Home(app, refresh, copies, { mirrorDialog = true }, { website = it }, { film = it },
                                    { fileDialog { pickFile.launch(arrayOf("video/*")) } }, { draft = Video("", "") }, { roomDialog = it }, host != null, ::play)
                                1 -> Library(app, downloads, extras, scan, ::play, ::external,
                                    add = { draft = Video("", "") },
                                    pick = { fileDialog { link.launch(arrayOf("video/*")) } },
                                    toggleScan = {
                                        if (scan) { app.enableScan(false); refresh++ }
                                        else scanPermission.launch(readPermissions())
                                    },
                                    unlink = { app.unlink(it); refresh++ },
                                    export = { job ->
                                        exporting = job
                                        fileDialog { save.launch(fileName(job.video.title, mediaType(app.resolved(job.request)?.uri.toString()).orEmpty())) }
                                    })
                                else -> History(app, ::play) { fileDialog { pickFile.launch(arrayOf("video/*")) } }
                            }
                        }
                    }
                    if (LocalTv.current) {
                        Row(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
                            TvMenu(tab, { tab = it }, { draft = Video("", "") }, { mirrorDialog = true })
                            Box(Modifier.weight(1f)) { content() }
                        }
                    } else Column(Modifier.safeDrawingPadding()) {
                        Row(Modifier.fillMaxWidth().padding(start = 21.dp, end = 12.dp).height(72.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Image(androidx.compose.ui.res.painterResource(R.drawable.mark), null, Modifier.size(34.dp))
                            Text("Кадр", fontSize = 27.sp, fontWeight = FontWeight.Black,
                                letterSpacing = (-1).sp, modifier = Modifier.padding(start = 9.dp).weight(1f))
                            IconButton({ draft = Video("", "") }, Modifier.remoteFocus()) { Icon(Icons.Rounded.AddLink, "Открыть ссылку") }
                            IconButton({ mirrorDialog = true }, Modifier.remoteFocus()) { Icon(Icons.Rounded.Tune, "Настройки") }
                        }
                        Box(Modifier.weight(1f)) { content() }
                        NavigationBar(containerColor = Ink, tonalElevation = 0.dp) {
                            tabs.forEachIndexed { index, (text, icon) ->
                                NavigationBarItem(tab == index, { tab = index }, modifier = Modifier.remoteFocus(Shape),
                                    icon = { Icon(icon, null) }, label = { Text(text) },
                                    colors = NavigationBarItemDefaults.colors(unselectedIconColor = Muted,
                                        unselectedTextColor = Muted, selectedTextColor = Lime))
                            }
                        }
                    }
                }
            }
        }
        if (resolving) AlertDialog(onDismissRequest = { opening?.cancel() },
            title = { Text("Открываем видео…") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = Panel) },
            confirmButton = { TextButton({ opening?.cancel() }, Modifier.remoteFocus()) { Text("Отмена") } })
        if (writing) AlertDialog(onDismissRequest = {}, title = { Text("Сохраняем копию") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = Panel) }, confirmButton = {})
        var checkUpdate by rememberSaveable { mutableStateOf(false) }
        UpdatePrompt(checkUpdate, foreground && playing == null && guest == null && host == null &&
            !mirrorDialog && !resolving && !writing && roomDialog == null && draft == null &&
            film == null && website == null) { checkUpdate = false }
        if (mirrorDialog) Settings(app, { mirrorDialog = false }, {
            if (host != null) notice("Для обновления сначала закройте комнату")
            else { mirrorDialog = false; checkUpdate = true }
        }) {
            mirrorDialog = false
            website = app.site + "/"
        }
        roomDialog?.let { initial ->
            RoomDialog(host, initial, { host = it }, { invitation ->
                playing = null
                guest = invitation
                roomDialog = null
            }) { roomDialog = null }
        }
        draft?.let { initial ->
            SourceDialog(initial, copies, { draft = null }, { draft = null; roomDialog = it }, ::play) { video ->
                enqueue(video)
            }
        }
    }
}

@Composable
fun Settings(app: Frame, dismiss: () -> Unit, update: () -> Unit, login: () -> Unit) {
    var address by remember { mutableStateOf(app.site) }
    var clear by remember { mutableStateOf(false) }
    val valid = origin(address)
    if (clear) {
        Confirm("Очистить данные входа?", "Сессии всех сайтов в Кадре будут удалены. Загрузки останутся.", { clear = false }) {
            app.sync.clear()
            CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush() }
            WebStorage.getInstance().deleteAllData()
            clear = false
            dismiss()
        }
        return
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Настройки") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                ModeSetting(requireNotNull(app.mode)) { mode ->
                    app.chooseMode(mode)
                    dismiss()
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Автопереход к следующей серии", Modifier.weight(1f).padding(end = 12.dp))
                    Switch(app.autoplay, app::enableAutoplay, Modifier.remoteFocus())
                }
                RewindSetting(app)
                OutlinedButton(update, Modifier.remoteFocus()) { Text("Проверить обновления · ${installedVersion(app)}") }
                SyncSetting(app)
                HorizontalDivider()
                Text("Сайт HDRezka", fontWeight = FontWeight.Bold)
                Text("Введите домен, которым пользуетесь в браузере. Вход проходит на самом сайте. Проверьте адрес перед вводом пароля.")
                OutlinedTextField(address, { address = it }, singleLine = true,
                    label = { Text("Домен или HTTPS-адрес") }, isError = valid == null && address.isNotBlank())
                if (address.isNotBlank() && valid == null) Text("Нужен адрес без пути, например https://example.org")
                if (app.site.isNotEmpty()) {
                    TextButton({ clear = true }, Modifier.remoteFocus()) { Text("Очистить данные входа") }
                    TextButton({ app.setMirror(""); dismiss() }, Modifier.remoteFocus()) { Text("Отключить сайт") }
                }
            }
        }, confirmButton = {
            Button({ app.setMirror(valid!!); login() }, Modifier.remoteFocus(), enabled = valid != null) { Text("Открыть сайт") }
        }, dismissButton = { TextButton(dismiss, Modifier.remoteFocus()) { Text("Закрыть") } })
}

@Composable
private fun RewindSetting(app: Frame) {
    var open by remember { mutableStateOf(false) }
    val size = app.rewindMiB
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth().remoteFocus()) {
            Text("Кеш перемотки", Modifier.weight(1f))
            Text(RewindLimits.option(size).label)
            Icon(Icons.Rounded.ArrowDropDown, null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            RewindLimits.choices.forEach { choice ->
                DropdownMenuItem(text = { Text(choice.label) }, modifier = Modifier.remoteFocus(Shape),
                    trailingIcon = { if (size == choice.mib) Icon(Icons.Rounded.Check, "Выбрано", tint = Lime) },
                    onClick = { app.chooseRewind(choice.mib); open = false })
            }
        }
        Text(RewindLimits.hint(size), color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun SourceDialog(initial: Video, copies: List<Copy>, dismiss: () -> Unit, room: (String) -> Unit, play: (Video) -> Unit, queue: (Video) -> Unit) {
    var link by remember { mutableStateOf(initial.url) }
    var title by remember { mutableStateOf(initial.title) }
    val uri = secure(link)
    val fallback = uri?.pathSegments?.lastOrNull()?.ifBlank { uri.host } ?: "Видео"
    val video = Video(uri?.toString().orEmpty(), title.trim().ifBlank { fallback }.take(200))
    AlertDialog(onDismissRequest = dismiss, title = { Text("Открыть видео") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Прямая HTTPS-ссылка на видео или плейлист HLS. Сохраняйте только то, что разрешено скачивать.")
                OutlinedTextField(link, { link = it }, label = { Text("Ссылка на видео") },
                    maxLines = 3, isError = link.isNotBlank() && uri == null && !isInvite(link))
                if (isInvite(link)) {
                    Button({ room(link.trim()) }, Modifier.fillMaxWidth().remoteFocus()) { Text("Перейти в комнату") }
                    return@Column
                }
                OutlinedTextField(title, { title = it }, label = { Text("Название или серия") },
                    placeholder = { Text(fallback, maxLines = 1) }, singleLine = true)
                if (uri != null) Text(listOfNotNull(mediaType(link), uri.host).joinToString("  ·  "), color = Lime)
                val matches = remember(copies, video.title) { copies.matches(video.title) }
                if (matches.isNotEmpty()) {
                    Text("Уже на устройстве · ${matches.size}", color = Lime)
                    matches.take(3).forEach { file ->
                        TextButton({ play(file.video) }, Modifier.remoteFocus()) { Text("▶  ${file.video.title}", maxLines = 2) }
                    }
                }
                Button({ play(video) }, Modifier.fillMaxWidth().remoteFocus(), enabled = uri != null) { Text("Смотреть") }
                OutlinedButton({ queue(video) }, Modifier.fillMaxWidth().remoteFocus(), enabled = uri != null) { Text("Скачать") }
            }
        }, confirmButton = { TextButton(dismiss, Modifier.remoteFocus()) { Text("Закрыть") } })
}

@Composable
fun Confirm(title: String, description: String, dismiss: () -> Unit, accept: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(description) },
        confirmButton = { TextButton(accept, Modifier.remoteFocus()) { Text("Удалить", color = Color(0xffff9a97)) } },
        dismissButton = { TextButton(dismiss, Modifier.remoteFocus()) { Text("Отмена") } })
}
