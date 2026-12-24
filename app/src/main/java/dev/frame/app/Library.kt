@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.frame.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.foundation.lazy.items
import androidx.media3.exoplayer.offline.Download
import java.util.Locale
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun sizeText(n: Long) = when {
    n >= 1L.shl(30) -> String.format(Locale.getDefault(), "%.2f ГБ", n / 1073741824.0)
    n >= 1048576 -> String.format(Locale.getDefault(), "%.1f МБ", n / 1048576.0)
    else -> "${n.coerceAtLeast(0) / 1024} КБ"
}
private fun time(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)

@Composable
private fun WatchStatus(progress: Video?) {
    val done = progress?.watched == true
    val current = progress?.position ?: 0L
    val length = progress?.duration ?: 0L
    val value = when {
        done -> "✓  Просмотрено"
        current > 0 && length > 0 -> "${time(current)} из ${time(length)}  ·  Осталось ${time(length - current)}"
        else -> "Не просмотрено"
    }
    Text(value, fontSize = 13.sp, color = if (done) Lime else Muted, lineHeight = 18.sp)
    if (current > 0 && !done && length > 0) LinearProgressIndicator(
        progress = { (current.toFloat() / length).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth(), trackColor = Color(0xff3d4651))
}

@Composable
fun Recent(v: Video, play: () -> Unit) {
    val info = remember(v) { v.titleInfo() }
    Row(Modifier.fillMaxWidth().clip(Shape).background(Panel).remoteFocus(Shape).clickable(onClick = play).padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).background(Lime, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PlayArrow, "Смотреть", tint = Ink)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(info.name, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(info.label + if (v.local || v.downloaded) "  ·  Офлайн" else "", color = Lime, fontSize = 13.sp)
            if (v.duration > 0) WatchStatus(v)
            else Text("Следующая серия", fontSize = 13.sp, color = Muted)
        }
    }
}

@Composable
fun History(app: Frame, play: (Video) -> Unit, pick: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Heading("История")
                if (app.history.isNotEmpty()) TextButton({ confirm = true }, Modifier.remoteFocus()) { Text("Очистить") }
            }
        }
        if (app.history.isEmpty()) item {
            Empty(Icons.Rounded.History, "Здесь появятся видео", "Кадр запомнит, где вы остановились в его плеере.", "Открыть файл", pick)
        }
        items(app.history, key = { it.historyId }) { v -> Recent(v) { play(v.reopen()) } }
    }
    if (confirm) Confirm("Очистить историю?", "Позиции просмотра будут удалены. Скачанные видео останутся.", { confirm = false }) {
        app.record(null)
        confirm = false
    }
}

@Composable
fun Empty(icon: ImageVector, title: String, hint: String, action: String, click: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(Shape).background(Panel).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(42.dp), tint = Lime)
        Text(title, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text(hint, color = Muted)
        Button(click, Modifier.remoteFocus()) { Text(action) }
    }
}

private data class Entry(val video: Video, val job: Download? = null, val file: Copy? = null) {
    val ready get() = file != null || job?.state == Download.STATE_COMPLETED
    val bytes get() = file?.bytes ?: job?.bytesDownloaded ?: 0
}

@Composable
private fun TitleRow(entries: List<Entry>, index: TitleIndex, history: Map<String,Video>, modifier: Modifier, open: () -> Unit) {
    val info = index.get(entries.first().video)
    val ready = entries.filter { it.ready }
    val count = if (info.serial) ready.distinctBy { index.get(it.video).part }.size else ready.size
    val watched = ready.filter { history[it.video.historyId]?.watched == true }
    val seen = if (info.serial) watched.distinctBy { index.get(it.video).part }.size else watched.size
    val pending = entries.size - ready.size
    val errors = entries.count { it.job?.state == Download.STATE_FAILED }
    Row(modifier.fillMaxWidth().clip(Shape).background(Panel).remoteFocus(Shape)
        .clickable(onClick = open).padding(16.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(48.dp).background(if (info.serial) Color(0xff263935) else Color(0xff2b3146),
            RoundedCornerShape(15.dp)), contentAlignment = Alignment.Center) {
            Icon(if (info.serial) Icons.Rounded.VideoLibrary else Icons.Rounded.Movie, null,
                tint = if (info.serial) Lime else Color(0xffafc6ff))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(info.name, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val label = if (info.serial) "Сериал  ·  Серий: $count" else "Фильм" + if (count > 1) "  ·  Версий: $count" else ""
            Text("$label  ·  ${sizeText(entries.sumOf { it.bytes })}", color = Muted, fontSize = 13.sp)
            if (errors > 0) Text("Ошибок загрузки: $errors", color = Color(0xffff9a97), fontSize = 13.sp)
            if (pending > errors) Text("В очереди: ${pending - errors}", color = Lime, fontSize = 13.sp)
            if (info.serial && count > 0) {
                Text("Просмотрено $seen из $count", color = if (seen > 0) Lime else Muted, fontSize = 13.sp)
                LinearProgressIndicator(progress = { seen.toFloat()/count }, modifier = Modifier.fillMaxWidth(),
                    trackColor = Color(0xff3d4651))
            } else if (ready.size == 1) WatchStatus(history[ready.first().video.historyId])
        }
        Icon(Icons.Rounded.ChevronRight, "Открыть", tint = Muted)
    }
}

@Composable
fun Library(app: Frame, downloads: List<Download>, files: List<Copy>, scan: Boolean,
            play: (Video) -> Unit, external: (android.net.Uri) -> Unit, add: () -> Unit,
            pick: () -> Unit, toggleScan: () -> Unit, unlink: (android.net.Uri) -> Unit, export: (Download) -> Unit) {
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var removing by remember { mutableStateOf<Download?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var controls by rememberSaveable { mutableStateOf(false) }
    val all = remember(downloads, files) {
        downloads.map { Entry(app.store.enrich(it.video), job = it) } + files.map { Entry(it.video, file = it) }
    }
    val index = remember(all) { TitleIndex(all.map { it.video }) }
    val groups = remember(all) { all.groupBy { index.group(it.video) }.mapValues { (_, rows) ->
        rows.sortedWith(compareBy({ index.get(it.video).season }, { index.get(it.video).number }))
    } }
    val history = remember(app.history) { app.history.associateBy { it.historyId } }
    val search = titleKey(query)
    val visible = groups.filterValues { rows ->
        rows.any { titleKey(it.video.title).contains(search) &&
            (filter == 0 || (filter == 2) == it.ready) }
    }
    val detail = groups[opened]
    val tv = LocalTv.current
    var returning by remember { mutableStateOf<String?>(null) }
    fun closeTitle() {
        if (tv) returning = opened
        opened = null
    }
    BackHandler(opened != null) { closeTitle() }
    val mainList = rememberLazyListState()
    if (detail == null) LazyColumn(Modifier.fillMaxSize(), state = mainList,
        contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Heading("Загрузки") }
                TextButton({ controls = !controls }, Modifier.remoteFocus()) {
                    Text("Файлы и сеть")
                    Icon(if (controls) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                }
            }
        }
        if (controls || all.isEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().clip(Shape).background(Panel).padding(15.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Файлы на устройстве", fontWeight = FontWeight.Bold)
                    Text(if (scan) "Поиск доступных видео в Downloads включён."
                        else "Подключите старые загрузки HDRezka. Файлы останутся на месте.",
                        fontSize = 14.sp, color = Muted, lineHeight = 19.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(pick, Modifier.remoteFocus()) { Text("Выбрать файлы") }
                        Spacer(Modifier.weight(1f))
                        TextButton(toggleScan, Modifier.remoteFocus()) { Text(if (scan) "Отключить" else "Найти все") }
                    }
                    if (android.os.Build.VERSION.SDK_INT >= 29) Text("Новые файлы  ·  Download/Kadr", fontSize = 12.sp, color = Muted)
                }
            }
            item { Text("В Кадре ${sizeText(downloads.sumOf { it.bytesDownloaded })}   ·   Свободно ${sizeText(app.filesDir.usableSpace)}", color = Muted) }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Только безлимитные сети", Modifier.weight(1f))
                    Switch(app.onlyUnmetered, app::unmetered, Modifier.remoteFocus())
                }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Все", "В очереди", "Готовые").forEachIndexed { i, label ->
                    FilterChip(filter == i, { filter = i }, label = { Text(label) }, modifier = Modifier.remoteFocus(), shape = CircleShape)
                }
            }
        }
        if (files.size + downloads.size > 2 || query.isNotEmpty()) item {
            if (LocalTv.current) Row(verticalAlignment = Alignment.CenterVertically) {
                TvSearch(query, "Найти загрузку", Modifier.weight(1f)) { query = it }
            } else OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null) }, placeholder = { Text("Найти загрузку") },
                trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }, Modifier.remoteFocus()) { Icon(Icons.Rounded.Close, "Сбросить") } })
        }
        if (visible.isEmpty()) item {
            Empty(Icons.Rounded.Downloading, if (search.isNotEmpty()) "Ничего не найдено" else if (filter == 0) "Пока нет загрузок" else "Здесь пока пусто",
                "В карточке сериала выберите серии или добавьте прямую ссылку.",
                "Добавить ссылку", add)
        }
        items(visible.keys.toList(), key = { it }) { id ->
            val rowFocus = remember { FocusRequester() }
            TitleRow(visible.getValue(id), index, history, Modifier.focusRequester(rowFocus)) { opened = id }
            if (returning == id) LaunchedEffect(id) {
                rowFocus.requestFocus()
                returning = null
            }
        }
    } else key(opened) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val back = remember { FocusRequester() }
                IconButton(::closeTitle, Modifier.focusRequester(back).remoteFocus()) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "К загрузкам")
                }
                LaunchedEffect(tv) { if (tv) back.requestFocus() }
                Text(index.get(detail.first().video).name, fontWeight = FontWeight.Bold, fontSize = 20.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                detail.groupBy { index.get(it.video).season }.forEach { (season, entries) ->
                    item { Heading(if (season == null) "Версии фильма" else "Сезон $season") }
                    items(entries, key = { if (it.job == null) "local:" + it.video.url else it.job.request.id }) { row ->
                        val progress = history[row.video.historyId]
                        if (row.file != null) FileRow(row.file, play, external, unlink, progress, true)
                        else DownloadRow(app, requireNotNull(row.job), progress, play, external, export) { removing = it }
                    }
                }
            }
        }
    }
    removing?.let { d -> Confirm("Удалить загрузку?", d.video.title + if (app.resolved(d.request)?.publicFile == true) "\nФайл в Download/Kadr будет удалён." else "", { removing = null }) {
        app.remove(d)
        removing = null
    } }
}

@Composable
private fun DownloadRow(app: Frame, d: Download, progress: Video?, play: (Video) -> Unit,
                        external: (android.net.Uri) -> Unit, export: (Download) -> Unit, remove: (Download) -> Unit) {
    val actual = app.resolved(d.request)
    val public = actual?.publicFile == true
    val hls = mediaType(actual?.uri.toString()) == "HLS"
    val done = d.state == Download.STATE_COMPLETED
    val stopped = d.state == Download.STATE_STOPPED
    val failed = d.state == Download.STATE_FAILED
    val percent = d.percentDownloaded
    val status = when (d.state) {
        Download.STATE_COMPLETED -> "Скачано"
        Download.STATE_DOWNLOADING -> if (percent >= 0) "Загрузка ${percent.toInt()}%" else "Загрузка"
        Download.STATE_FAILED -> "Ошибка загрузки"
        Download.STATE_STOPPED -> "На паузе"
        Download.STATE_REMOVING -> "Удаление"
        else -> if (app.manager.notMetRequirements != 0) "Ожидание сети" else "В очереди"
    }
    Column(Modifier.fillMaxWidth().clip(Shape).background(Panel).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(d.video.title, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
        val total = if (!done && d.contentLength > 0) " из ${sizeText(d.contentLength)}" else ""
        val destination = if (!done) "" else if (public) "  ·  Download/Kadr" else "  ·  В Кадре"
        Text("$status  ·  ${sizeText(d.bytesDownloaded)}$total$destination", color = if (done) Lime else Muted, fontSize = 14.sp)
        if (done) WatchStatus(progress)
        if (done && !public) {
            Text(if (hls) "Плейлист HLS доступен в Кадре."
                else "Чтобы открыть в другом плеере, сохраните копию кнопкой со стрелкой вниз.", color = Muted, fontSize = 13.sp)
        }
        if (failed) Text(app.failureFor(d.request) ?: "Проверьте сеть и свободное место. Если ссылка устарела, добавьте видео заново.", color = Muted)
        if (!done && percent >= 0) LinearProgressIndicator(progress = { percent / 100 }, modifier = Modifier.fillMaxWidth(), trackColor = Color(0xff3d4651))
        else if (d.state == Download.STATE_DOWNLOADING) LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = Color(0xff3d4651))
        if (d.state != Download.STATE_REMOVING) Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton({ if (done) play(d.video) else app.toggle(d) }, Modifier.remoteFocus()) {
                val label = when {
                    done -> "Смотреть"
                    stopped -> "Продолжить"
                    failed -> "Повторить"
                    else -> "Пауза"
                }
                Text(label)
            }
            Spacer(Modifier.weight(1f))
            if (done) {
                val uri = app.published(d.request.id)
                if (uri != null) IconButton({ external(uri) }, Modifier.remoteFocus()) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Открыть в другом плеере") }
                else if (!hls) {
                    IconButton({ export(d) }, Modifier.remoteFocus()) { Icon(Icons.Rounded.SaveAlt, "Сохранить копию и открыть в другом плеере") }
                }
            }
            IconButton({ remove(d) }, Modifier.remoteFocus()) { Icon(Icons.Rounded.DeleteOutline, "Удалить", tint = Muted) }
        }
    }
}

@Composable
fun FileRow(file: Copy, play: (Video) -> Unit, external: (android.net.Uri) -> Unit,
            unlink: ((android.net.Uri) -> Unit)? = null, progress: Video? = null, showStatus: Boolean = false) {
    Column(Modifier.fillMaxWidth().clip(Shape).background(Panel).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(file.video.title, fontWeight = FontWeight.Bold, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (showStatus) WatchStatus(progress)
        Text("${file.source}  ·  ${sizeText(file.bytes)}", fontSize = 14.sp, color = Muted)
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton({ play(file.video) }, Modifier.remoteFocus()) { Text("Смотреть") }
            Spacer(Modifier.weight(1f))
            file.uri?.let { uri ->
                IconButton({ external(uri) }, Modifier.remoteFocus()) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Открыть в другом плеере") }
                if (unlink != null && file.source == "Выбранный файл") {
                    IconButton({ unlink(uri) }, Modifier.remoteFocus()) { Icon(Icons.Rounded.LinkOff, "Убрать из списка без удаления файла") }
                }
            }
        }
    }
}
