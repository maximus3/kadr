package dev.frame.app

import androidx.activity.compose.BackHandler
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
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


private fun Throwable.forUser(): SiteMessage {
    if (this is CancellationException) throw this
    return this as? SiteMessage ?: SiteMessage("Не удалось загрузить данные. Проверьте сеть и повторите.")
}

@Composable
fun FilmScreen(app: Frame, url: String, copies: List<Copy>, close: () -> Unit, login: () -> Unit,
               play: (Video) -> Unit, external: (android.net.Uri) -> Unit, queue: (Video) -> Unit,
               known: Set<String>, queueSeries: (List<EpisodePlan>) -> Unit) {
    var path by rememberSaveable(url) { mutableStateOf(arrayListOf(url)) }
    val current = path.last()
    key(current) {
        FilmPage(app, current, copies, {
            if (path.size == 1) close() else path = ArrayList(path.dropLast(1))
        }, login, play, external, queue, known, queueSeries) { target ->
            val previous = path.indexOf(target)
            path = ArrayList(if (previous >= 0) path.take(previous+1) else path + target)
        }
    }
}

@Composable
private fun FilmPage(app: Frame, url: String, copies: List<Copy>, close: () -> Unit, login: () -> Unit,
                     play: (Video) -> Unit, external: (android.net.Uri) -> Unit, queue: (Video) -> Unit,
                     known: Set<String>, queueSeries: (List<EpisodePlan>) -> Unit, openPart: (String) -> Unit) {
    var details by remember(url) { mutableStateOf<Details?>(null) }
    var error by remember(url) { mutableStateOf<SiteMessage?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(url, attempt) {
        error = null
        try { details = app.details(url) }
        catch (e: Exception) { error = e.forUser() }
    }
    BackHandler(onBack = close)
    val tv = LocalTv.current
    val back = remember { FocusRequester() }
    LaunchedEffect(tv) { if (tv) back.requestFocus() }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close, Modifier.focusRequester(back).remoteFocus()) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад") }
            Text("Кадр", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(app.site.removePrefix("https://"), color = Muted, fontSize = 13.sp)
        }
        val d = details
        val body = Modifier.verticalScroll(rememberScrollState()).padding(18.dp)
        if (d == null) {
            Column(body) {
                val issue = error
                if (issue != null) Problem(issue, login) { attempt++ }
                else LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = Panel)
            }
        } else {
            val info: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (d.cover != null) AsyncImage(d.cover, null,
                        Modifier.width(110.dp).height(160.dp).clip(RoundedCornerShape(15.dp)).background(Panel),
                        contentScale = ContentScale.Crop)
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(if (d.serial) "СЕРИАЛ" else "ФИЛЬМ", color = Lime, letterSpacing = 2.sp, fontSize = 11.sp)
                        Text(d.title, fontWeight = FontWeight.ExtraBold, fontSize = 25.sp, lineHeight = 29.sp)
                        if (d.meta.isNotBlank()) Text(d.meta, color = Muted, fontSize = 14.sp)
                    }
                }
            }
            val actions: @Composable () -> Unit = {
                val matches = remember(copies, d.title) { copies.matches(d.title) }
                if (matches.isNotEmpty()) {
                    var expanded by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().clip(Shape).background(Panel).remoteFocus(Shape).clickable { expanded = !expanded }
                        .padding(15.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.OfflinePin, null, tint = Lime)
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text("На устройстве · ${matches.size}", color = Lime, fontWeight = FontWeight.Bold)
                            Text(matches.first().video.title, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, "Показать версии")
                    }
                    if (expanded) matches.forEach { FileRow(it, play, external) }
                }
                Variants(app, d, login, play, queue, known, queueSeries)
            }
            val gap = Arrangement.spacedBy(14.dp)
            if (tv) Row(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
                Column(Modifier.weight(1f).then(body), verticalArrangement = gap) {
                    info()
                    FilmRatings(d.ratings)
                    FilmInformation(d, openPart)
                }
                Column(Modifier.weight(1.12f).verticalScroll(rememberScrollState()).padding(18.dp),
                    verticalArrangement = gap) { actions() }
            } else Column(body, verticalArrangement = gap) {
                info()
                FilmRatings(d.ratings)
                actions()
                FilmInformation(d, openPart)
            }
        }
    }
}

@Composable
private fun FilmRatings(ratings: List<FilmRating>) {
    if (ratings.isEmpty()) return
    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ratings.forEach { rating ->
            Column(Modifier.weight(1f).background(Panel,RoundedCornerShape(14.dp)).padding(9.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(rating.label, color = Muted, fontSize = 12.sp)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Rounded.Star, null, Modifier.size(16.dp), tint = Lime)
                    Text(rating.score, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                }
                if (rating.votes.isNotEmpty()) Text("(${rating.votes})", color = Muted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun FilmInformation(d: Details, openPart: (String) -> Unit) {
    val tv = LocalTv.current
    val shape = RoundedCornerShape(14.dp)
    if (d.parts.isNotEmpty()) {
        Heading("Все части")
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            d.parts.forEach { part ->
                val base = Modifier.fillMaxWidth().clip(shape)
                    .background(if (part.current) Lime.copy(alpha = 0.12f) else Panel)
                val enabled = if (part.current) base else base.remoteFocus(shape).clickable { openPart(part.url) }
                Row(enabled.heightIn(min = 54.dp).padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),verticalAlignment = Alignment.CenterVertically) {
                    if (part.current) Icon(Icons.Rounded.PlayArrow, "Текущая часть", Modifier.size(20.dp), tint = Lime)
                    else Text(part.number, Modifier.width(20.dp), color = Muted, fontSize = 13.sp)
                    Column(Modifier.weight(1f)) {
                        Text(part.title, fontWeight = FontWeight.SemiBold, color = if (part.current) Lime else Color.White)
                        if (part.year.isNotEmpty()) Text(part.year, color = Muted, fontSize = 13.sp)
                    }
                    if (part.score.isNotEmpty()) Text(part.score, fontWeight = FontWeight.Bold)
                    if (!part.current) Icon(Icons.Rounded.ChevronRight,null,Modifier.size(18.dp),tint = Muted)
                }
            }
        }
    }
    val readable = if (tv) Modifier.fillMaxWidth().remoteFocus(shape).focusable().padding(12.dp) else Modifier
    if (d.summary.isNotEmpty()) {
        Heading("Описание")
        Text(d.summary,readable,color = Color.White.copy(alpha = .86f),lineHeight = 23.sp)
    }
    if (d.facts.isNotEmpty()) {
        Heading(if (d.serial) "О сериале" else "О фильме")
        d.facts.forEach { fact ->
            Column(readable,verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(fact.label,color = Muted,fontSize = 13.sp)
                Text(fact.value,lineHeight = 21.sp)
            }
        }
    }
}

@Composable
private fun Problem(problem: SiteMessage, login: () -> Unit, retry: () -> Unit) {
    Text(problem.reason, color = Muted)
    OutlinedButton(if (problem.login) login else retry, Modifier.remoteFocus()) { Text(if (problem.login) "Войти" else "Повторить") }
}

@Composable
private fun Options(title: String, names: List<String>, index: Int, choose: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(16.dp)).background(Panel)
            .remoteFocus(RoundedCornerShape(16.dp)).clickable(enabled = names.size > 1) { expanded = true }.padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 12.sp, color = Muted)
                Text(names.getOrNull(index) ?: "—", fontWeight = FontWeight.Bold)
            }
            if (names.size > 1) Icon(Icons.Rounded.KeyboardArrowDown, "Выбрать")
        }
        DropdownMenu(expanded, { expanded = false }, Modifier.heightIn(max = 340.dp)) {
            names.forEachIndexed { i, label ->
                DropdownMenuItem(modifier = Modifier.remoteFocus(Shape), text = { Text(label, color = if (index == i) Lime else Color.White) },
                    onClick = { expanded = false; choose(i) })
            }
        }
    }
}

@Composable
private fun Variants(app: Frame, d: Details, login: () -> Unit, play: (Video) -> Unit, queue: (Video) -> Unit,
               known: Set<String>, queueSeries: (List<EpisodePlan>) -> Unit) {
    var selectedVoice by rememberSaveable(d.url) { mutableStateOf(d.voice) }
    val voice = d.voices.find { it.id == selectedVoice } ?: d.voices.first()
    var retry by remember { mutableIntStateOf(0) }
    Options("Озвучка", d.voices.map { it.name }, d.voices.indexOf(voice)) { selectedVoice = d.voices[it].id }
    key(voice.id, retry) {
        var problem by remember { mutableStateOf<SiteMessage?>(null) }
        var episodes by remember { mutableStateOf<List<Episode>>(emptyList()) }
        var season by rememberSaveable { mutableStateOf("") }
        var number by rememberSaveable { mutableStateOf("") }
        LaunchedEffect(Unit) {
            if (d.serial) try {
                val list = app.episodeList(d, voice).sortedWith(
                    compareBy({ it.season.toIntOrNull() }, { it.number.toIntOrNull() }))
                if (list.isEmpty()) throw SiteMessage("Нет серий с этой озвучкой.")
                val first = list.find { it.season == season && it.number == number }
                    ?: list.find { it == d.active } ?: list.first()
                season = first.season
                number = first.number
                episodes = list
            } catch (e: Exception) { problem = e.forUser() }
        }
        val choices = episodes.filter { it.season == season }
        val episode = choices.find { it.number == number }
        if (d.serial && episode != null) {
            val seasons = episodes.map { it.season }.distinct()
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) {
                    Options("Сезон", seasons, seasons.indexOf(season)) { idx ->
                        season = seasons[idx]
                        number = episodes.first { it.season == season }.number
                    }
                }
                Box(Modifier.weight(1f)) {
                    Options("Серия", choices.map { it.number }, choices.indexOf(episode)) { number = choices[it].number }
                }
            }
        }
        if (problem != null) Problem(problem!!, login) { retry++ }
        else if (d.serial && episode == null) LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = Panel)
        else key(episode) {
            var links by remember { mutableStateOf<List<Source>>(emptyList()) }
            var issue by remember { mutableStateOf<SiteMessage?>(null) }
            var quality by rememberSaveable { mutableStateOf("") }
            var reload by remember { mutableIntStateOf(0) }
            LaunchedEffect(reload) {
                issue = null
                delay(120)
                try {
                    val options = app.sources(d, voice, episode)
                    if (options.isEmpty()) throw SiteMessage("Сайт не передал доступных источников для этого варианта.")
                    links = options
                } catch (e: Exception) { issue = e.forUser() }
            }
            val sources = links.distinctBy { it.quality }
            val source = sources.find { it.quality == quality } ?: sources.firstOrNull()
            if (issue != null) Problem(issue!!, login) { reload++ }
            else if (source == null) LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = Panel)
            else {
                Options("Качество", sources.map { it.quality + "  ·  " + (mediaType(it.url) ?: "Видео") },
                    sources.indexOf(source)) { quality = sources[it].quality }
                val episodeName = episode?.code()
                val name = listOfNotNull(d.title, episodeName, source.quality, voice.name).joinToString(" · ")
                val series = episode?.let { EpisodePlan(d.url, d.title, voice.id, voice.name, source.quality, it) }
                val ref = SiteMedia(d.url, d.id, voice.id, episode, episode?.following(episodes), source.quality)
                val video = Video(source.url, name, series = series, lineup = episodes, media = ref, streams = sources)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button({ play(video) }, Modifier.weight(1f).heightIn(min = 52.dp).remoteFocus(), contentPadding = PaddingValues(8.dp)) {
                        Icon(Icons.Rounded.PlayArrow, null)
                        Text("Смотреть", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton({
                        if (episode == null) queue(video)
                        else queueSeries(seasonPlan(d, voice, source.quality, season, episodes, setOf(number)))
                    }, Modifier.weight(1f).heightIn(min = 52.dp).remoteFocus(), contentPadding = PaddingValues(8.dp)) {
                        Icon(Icons.Rounded.FileDownload, null)
                        Text("Скачать", fontWeight = FontWeight.Bold)
                    }
                }
                if (episode != null) {
                    var choosing by remember { mutableStateOf(false) }
                    OutlinedButton({ choosing = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp).remoteFocus()) {
                        Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Скачать сезон или выбрать серии")
                    }
                    if (choosing) SeasonPicker(d, voice, source.quality, season, episodes, known,
                        { choosing = false }, { plans -> choosing = false; queueSeries(plans) })
                }
                Text(if (android.os.Build.VERSION.SDK_INT >= 29 && mediaType(source.url) in listOf("MP4","MKV","WebM"))
                    "Папка загрузки  ·  Download/Kadr" else "Офлайн-просмотр в Кадре", color = Muted, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun SeasonPicker(
    details: Details, voice: Voice, quality: String, season: String, episodes: List<Episode>,
    known: Set<String>, close: () -> Unit, confirm: (List<EpisodePlan>) -> Unit
) {
    val all = remember(episodes, voice, quality) {
        seasonPlan(details, voice, quality, season, episodes, episodes.map { it.number }.toSet())
    }
    val available = all.filterNot { it.name in known }.map { it.episode.number }.toSet()
    var selected by remember { mutableStateOf(available) }
    val pending = all.filter { it.episode.number in selected && it.name !in known }
    val tv = LocalTv.current
    val height = LocalConfiguration.current.screenHeightDp.dp
    val compact = height < 420.dp
    AlertDialog(
        modifier = if (tv) Modifier.widthIn(max = 556.dp).fillMaxWidth(.9f).heightIn(max = height - 68.dp) else Modifier,
        properties = DialogProperties(usePlatformDefaultWidth = !tv),
        onDismissRequest = close,
        title = if (compact) null else { { Text(details.title, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 10.dp)) {
                Text("Сезон $season  ·  ${voice.name}  ·  $quality", color = Lime, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Выбрано ${pending.size} из ${all.size}", Modifier.weight(1f))
                    val full = pending.size == available.size
                    TextButton({ selected = if (full) emptySet() else available }, Modifier.remoteFocus(), enabled = available.isNotEmpty()) {
                        Text(if (full) "Снять все" else "Весь сезон")
                    }
                }
                LazyVerticalGrid(GridCells.Adaptive(54.dp), Modifier.heightIn(max = 230.dp).weight(1f, fill = false),
                    horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    items(all, key = { it.episode.number }) { item ->
                        val n = item.episode.number
                        val added = n !in available
                        val checked = !added && n in selected
                        Box(Modifier.clip(RoundedCornerShape(14.dp))
                            .background(if (checked) Lime else Ink)
                            .remoteFocus(RoundedCornerShape(14.dp)).toggleable(checked, enabled = !added, role = Role.Checkbox) {
                                selected = if (it) selected + n else selected - n
                            }.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                            Text(if (added) "✓ $n" else n, color = if (checked) Ink else if (added) Muted else Color.White,
                                fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (available.size != all.size) Text("✓ Уже в загрузках", color = Muted, fontSize = 13.sp)
                if (!tv && !compact) Text("Если качество недоступно, серия останется в очереди с ошибкой. Остальные загрузятся.",
                    color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
            }
        },
        confirmButton = {
            Button({ confirm(pending) }, Modifier.remoteFocus(), enabled = pending.isNotEmpty()) { Text("В очередь · ${pending.size}") }
        },
        dismissButton = { TextButton(close, Modifier.remoteFocus()) { Text("Отмена") } }
    )
}
