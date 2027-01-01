package dev.frame.app

import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import coil.compose.AsyncImage
import kotlin.random.Random
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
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
fun Heading(text: String) {
    Text(text, fontSize = 23.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp,
        modifier = Modifier.padding(top = 8.dp, bottom = 3.dp))
}

@Composable
fun ActionTile(label: String, icon: ImageVector, modifier: Modifier, click: () -> Unit) {
    Row(modifier.clip(Shape).background(Panel).remoteFocus(Shape).clickable(onClick = click).padding(17.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, tint = Lime)
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Home(app: Frame, revision: Int, copies: List<Copy>, connect: () -> Unit, open: (String) -> Unit, detail: (String) -> Unit, local: () -> Unit,
         link: () -> Unit, room: (String) -> Unit, hosting: Boolean, play: (Video) -> Unit) {
    val site = app.site
    var term by rememberSaveable(site) { mutableStateOf("") }
    var query by rememberSaveable(site) { mutableStateOf("") }
    var section by rememberSaveable(site) { mutableIntStateOf(0) }
    var folder by rememberSaveable(site) { mutableStateOf("") }
    var more by rememberSaveable(site) { mutableStateOf("") }
    var suggestion by remember(site) { mutableStateOf<InputKind?>(null) }
    fun submit(input: String) {
        term = input.trim()
        val kind = classifyInput(term, site)
        if (kind == InputKind.TITLE) {
            more = ""
            query = term
            suggestion = null
        } else suggestion = kind
    }
    suggestion?.let { kind ->
        val action = when (kind) {
            InputKind.ROOM -> "Перейти в комнату"
            InputKind.PAGE -> "Открыть карточку"
            InputKind.MEDIA -> "Смотреть"
            else -> null
        }
        AlertDialog(onDismissRequest = { suggestion = null },
            title = { Text("В поиске введена ссылка") },
            text = { Text(when (kind) {
                InputKind.ROOM -> "Это приглашение в комнату. Подключитесь к сети ведущего."
                InputKind.INCOMPLETE_ROOM -> "Скопируйте полную ссылку комнаты вместе с кодом после #."
                else -> "Для поиска введите название фильма или сериала."
            }) },
            dismissButton = { TextButton({ suggestion = null }, Modifier.remoteFocus()) { Text("Закрыть") } },
            confirmButton = {
                if (action != null) TextButton({
                    suggestion = null
                    when (kind) {
                        InputKind.ROOM -> room(term)
                        InputKind.PAGE -> detail(term)
                        InputKind.MEDIA -> play(Video(term, "Видео"))
                        else -> Unit
                    }
                }, Modifier.remoteFocus()) { Text(action) }
            })
    }
    val sections = listOf("Каталог", "Закладки", "Досмотреть")
    val pageUrl = when {
        more.isNotBlank() -> more
        query.isNotBlank() -> searchUrl(site, query)
        section == 1 -> folder.ifEmpty { "$site/favorites/" }
        section == 2 -> "$site/continue/"
        else -> "$site/"
    }
    var folders by remember(site) { mutableStateOf<List<Folder>>(emptyList()) }
    var next by remember { mutableStateOf<String?>(null) }
    var films by remember(site) { mutableStateOf<List<Film>?>(null) }
    var login by remember(site) { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val tv = LocalTv.current
    val focus = LocalFocusManager.current
    LaunchedEffect(site, pageUrl, revision, retry) {
        if (site.isBlank()) return@LaunchedEffect
        films = null
        next = null
        failed = false
        try {
            val page = app.catalog(site, pageUrl)
            login = page.login
            films = page.films
            next = page.next
            if (section == 1 && (folder.isBlank() || page.folders.isNotEmpty())) folders = page.folders
        }
        catch (e: java.io.IOException) { failed = true }
    }
    val resume = remember(app.history, copies) { continueWatching(app.history, copies.map { it.video }) }
    val full: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
    LazyVerticalGrid(GridCells.Adaptive(if (tv) 168.dp else 144.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (site.isEmpty() || login) {
            item(span = full) {
                Box(Modifier.fillMaxWidth().heightIn(min = 292.dp).clip(RoundedCornerShape(28.dp))) {
                    Landscape(Modifier.matchParentSize())
                    Column(Modifier.align(Alignment.BottomStart).padding(22.dp)) {
                        Text(if (login) site.removePrefix("https://").uppercase() else "КИНОТЕАТР", fontSize = 11.sp, letterSpacing = 2.sp, color = Lime, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text("Ваш каталог\nHDRezka", fontSize = 33.sp, lineHeight = 35.sp,
                            letterSpacing = (-1).sp, fontWeight = FontWeight.ExtraBold)
                        Spacer(Modifier.height(17.dp))
                        Button({ if (login) open("$site/") else connect() }, Modifier.remoteFocus(), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 13.dp)) {
                            Text(if (login) "Войти на сайт" else "Подключить сайт", fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(10.dp))
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(19.dp))
                        }
                    }
                }
            }
        } else {
            item(span = full) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (tv) TvSearch(query, "Фильмы и сериалы", Modifier.weight(1f)) {
                        submit(it)
                    } else OutlinedTextField(term, { term = it }, Modifier.weight(1f), singleLine = true,
                        shape = CircleShape, placeholder = { Text("Фильмы и сериалы") },
                        leadingIcon = { IconButton({ submit(term); focus.clearFocus() }, Modifier.remoteFocus()) { Icon(Icons.Rounded.Search, "Найти") } },
                        trailingIcon = { if (term.isNotEmpty()) IconButton({ term = ""; query = ""; more = "" }, Modifier.remoteFocus()) { Icon(Icons.Rounded.Close, "Сбросить") } },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submit(term); focus.clearFocus() }))
                    IconButton({ open("$site/") }, Modifier.remoteFocus()) { Icon(Icons.Rounded.AccountCircle, "Сайт и вход", tint = Lime) }
                }
            }
        }
        if (site.isNotEmpty() && !login) {
            item(span = full) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    sections.forEachIndexed { index, text ->
                        FilterChip(section == index && query.isBlank(), {
                            section = index
                            term = ""; query = ""; folder = ""; more = ""; if (!tv) focus.clearFocus()
                        }, { Text(text) }, modifier = Modifier.remoteFocus(), shape = CircleShape)
                    }
                }
            }
            if (section == 1 && query.isBlank() && folders.isNotEmpty()) item(span = full) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    folders.forEach { f ->
                        FilterChip(folder == f.url, { folder = f.url; more = "" }, { Text(f.name) },
                            modifier = Modifier.remoteFocus(), leadingIcon = { Icon(Icons.Rounded.Folder, null, Modifier.size(16.dp)) })
                    }
                }
            }
        }
        item(span = full) {
            ActionTile(if (hosting) "Моя комната · В эфире" else "Смотреть вместе",
                Icons.Rounded.Groups, Modifier.fillMaxWidth()) { room("") }
        }
        if ((section == 0 && query.isBlank() && more.isBlank()) || login || site.isEmpty()) {
            if (resume.isNotEmpty()) {
                item(span = full) {
                    Heading(if (resume.size > 1) "Продолжить просмотр · ${resume.size}" else "Продолжить просмотр")
                }
                item(span = full) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(resume.size) { i ->
                            val video = resume[i]
                            Box(Modifier.fillParentMaxWidth(if (resume.size == 1) 1f else if (tv) .47f else .88f)) {
                                Recent(video) { play(video) }
                            }
                        }
                    }
                }
            }
            if (site.isEmpty() || login) item(span = full) { Heading("Смотреть сейчас") }
            item(span = full) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ActionTile("С устройства", Icons.Rounded.FolderOpen, Modifier.weight(1f), local)
                    ActionTile("По ссылке", Icons.Rounded.Link, Modifier.weight(1f), link)
                }
            }
        }
        if (site.isNotEmpty() && !login) {
            item(span = full) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Heading(if (query.isBlank()) sections[section] else "Результаты") }
                    TextButton({ open(pageUrl) }, Modifier.remoteFocus()) { Text("На сайте ↗") }
                }
            }
            when {
                failed || films?.isEmpty() == true -> item(span = full) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(if (failed) "Не удалось загрузить каталог. Проверьте сеть и адрес сайта."
                            else if (section == 1 && folders.isNotEmpty()) "Выберите папку закладок выше."
                            else "Карточки не найдены. Проверьте запрос или откройте страницу на сайте.", color = Muted)
                        OutlinedButton({ retry++ }, Modifier.remoteFocus()) { Text("Повторить") }
                    }
                }
                films == null -> item(span = full) { LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = Color(0xff3d4651)) }
                else -> items(films.orEmpty(), key = { it.url }) { film ->
                    Column(Modifier.remoteFocus(RoundedCornerShape(15.dp)).clip(RoundedCornerShape(15.dp)).clickable { detail(film.url) }.padding(if (tv) 7.dp else 0.dp)) {
                        val present = remember(copies, film.title) { copies.matches(film.title).size }
                        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(Panel)) {
                            if (film.cover != null) AsyncImage(film.cover, null, Modifier.fillMaxWidth().aspectRatio(.70f),
                                contentScale = ContentScale.Crop)
                            else Icon(Icons.Rounded.PlayCircle, null, Modifier.align(Alignment.Center).padding(20.dp).size(38.dp), tint = Muted)
                            if (present > 0) Text("На устройстве · $present", Modifier.padding(6.dp)
                                .background(Lime, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
                                color = Ink, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(film.title, Modifier.padding(top = 8.dp), fontWeight = FontWeight.Bold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(film.info, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, color = Muted)
                    }
                }
            }
            if (next != null || more.isNotBlank()) item(span = full) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    if (more.isNotBlank()) TextButton({ more = "" }, Modifier.remoteFocus()) { Text("В начало") }
                    next?.let { url -> OutlinedButton({ more = url }, Modifier.remoteFocus()) { Text("Дальше") } }
                }
            }
        } else if (app.history.isEmpty()) {
            item(span = full) {
                Row(Modifier.fillMaxWidth().padding(5.dp, 9.dp), horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    Icon(Icons.Rounded.OfflinePin, null, tint = Muted)
                    Text("Скачанные видео можно смотреть без интернета во вкладке «Загрузки».",
                        fontSize = 14.sp, lineHeight = 20.sp, color = Muted)
                }
            }
        }
    }
}

// Layered alpine panorama, drawn at the actual card resolution.
@Composable
fun Landscape(modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(Brush.verticalGradient(listOf(Color(0xff143d51), Color(0xff5eb49d), Color(0xfface18c), Ink)))
        val random = Random(31)
        repeat(64) {
            drawCircle(Color.White.copy(alpha = random.nextFloat() * .65f), random.nextFloat() * 2.2f,
                Offset(random.nextFloat()*w, random.nextFloat()*h*.38f))
        }
        val sun = Offset(.755f*w, .30f*h)
        drawCircle(Brush.radialGradient(listOf(Lime.copy(.45f), Color.Transparent), sun, .37f*h), .37f*h, sun)
        drawCircle(Color(0xffe6ff99), .145f*h, sun)
        fun ridge(color: Long, vararg points: Float) {
            val path = Path().apply {
                moveTo(0f,h)
                for (i in points.indices step 2) lineTo(points[i]*w,points[i+1]*h)
                lineTo(w,h)
                close()
            }
            drawPath(path, Color(color))
        }
        ridge(0xff498d83,0f,.35f,.2f,.21f,.31f,.33f,.4f,.30f,.57f,.44f,.67f,.36f,.72f,.41f,.84f,.30f,.91f,.38f,1f,.26f)
        ridge(0xff215961,0f,.27f,.12f,.33f,.29f,.42f,.39f,.39f,.61f,.54f,.8f,.44f,.94f,.33f,1f,.32f)
        ridge(0xff123440,0f,.47f,.18f,.41f,.64f,.68f,.83f,.55f,1f,.41f)
        repeat(68) {
            val x = random.nextFloat()*w
            val base = h*(.92f-.40f*x/w)
            val height = (.025f + .14f*random.nextFloat())*h
            drawPath(Path().apply {
                moveTo(x,base-height)
                lineTo(x-height*.19f,base)
                lineTo(x+height*.19f,base)
                close()
            }, Color(0xff0a232c))
        }
        ridge(0xff0a232c,0f,.90f,1f,.50f)
        drawRect(Brush.horizontalGradient(listOf(Color(0xba07151e), Color.Transparent), endX = w*.82f))
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color(0xff081820)), startY = h*.43f))
    }
}
