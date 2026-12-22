@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.frame.app

import androidx.compose.foundation.lazy.LazyColumn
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
fun Recent(v: Video, play: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(Shape).background(Panel).remoteFocus(Shape).clickable(onClick = play).padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(46.dp).background(Lime, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PlayArrow, "Смотреть", tint = Ink)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(v.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(if (v.local) "На устройстве" else mediaType(v.url),
                if (v.position > 0) time(v.position) else null, if (v.duration > 0) time(v.duration) else null)
                .joinToString("  ·  "), color = Muted, fontSize = 13.sp)
            if (v.duration > 0 && v.position > 0) LinearProgressIndicator(
                progress = { v.position.toFloat()/v.duration }, modifier = Modifier.fillMaxWidth(), trackColor = Color(0xff3d4651))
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
        items(app.history, key = { it.historyId }) { v -> Recent(v) { play(v) } }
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

@Composable
fun Library(app: Frame, downloads: List<Download>, files: List<Copy>, scan: Boolean,
            play: (Video) -> Unit, external: (android.net.Uri) -> Unit, add: () -> Unit,
            pick: () -> Unit, toggleScan: () -> Unit, unlink: (android.net.Uri) -> Unit, export: (Download) -> Unit) {
    var filter by remember { mutableIntStateOf(0) }
    var removing by remember { mutableStateOf<Download?>(null) }
    var query by remember { mutableStateOf("") }
    val search = titleKey(query)
    val local = files.filter { filter != 1 && titleKey(it.video.title).contains(search) }
    val shown = downloads.filter {
        titleKey(it.video.title).contains(search) && when (filter) {
            1 -> it.state != Download.STATE_COMPLETED
            2 -> it.state == Download.STATE_COMPLETED
            else -> true
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Heading("Загрузки") }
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
        if (shown.isEmpty() && local.isEmpty()) item {
            Empty(Icons.Rounded.Downloading, if (search.isNotEmpty()) "Ничего не найдено" else if (filter == 0) "Пока нет загрузок" else "Здесь пока пусто",
                "В карточке сериала выберите серии или добавьте прямую ссылку.",
                "Добавить ссылку", add)
        }
        items(shown, key = { it.request.id }) { d ->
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
                    IconButton({ removing = d }, Modifier.remoteFocus()) { Icon(Icons.Rounded.DeleteOutline, "Удалить", tint = Muted) }
                }
            }
        }
        if (local.isNotEmpty()) item { Heading("На устройстве · ${local.size}") }
        items(local, key = { "local:" + it.video.url }) { file -> FileRow(file, play, external, unlink) }
    }
    removing?.let { d -> Confirm("Удалить загрузку?", d.video.title + if (app.resolved(d.request)?.publicFile == true) "\nФайл в Download/Kadr будет удалён." else "", { removing = null }) {
        app.remove(d)
        removing = null
    } }
}

@Composable
fun FileRow(file: Copy, play: (Video) -> Unit, external: (android.net.Uri) -> Unit,
            unlink: ((android.net.Uri) -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().clip(Shape).background(Panel).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(file.video.title, fontWeight = FontWeight.Bold, maxLines = 4, overflow = TextOverflow.Ellipsis)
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
