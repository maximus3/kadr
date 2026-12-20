package dev.frame.app

import android.content.res.Configuration
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape as BorderShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class DisplayMode(val label: String, val icon: ImageVector) {
    PHONE("Телефон", Icons.Rounded.Smartphone),
    TV("Телевизор", Icons.Rounded.Tv)
}

val LocalTv = staticCompositionLocalOf { false }

// Place before clickable/selectable. A dark inner stroke keeps focus visible on lime controls.
fun Modifier.remoteFocus(shape: BorderShape = CircleShape) = composed {
    var focused by remember { mutableStateOf(false) }
    val show = LocalTv.current || LocalInputModeManager.current.inputMode == InputMode.Keyboard
    onFocusChanged { focused = it.isFocused }.then(
        if (show && focused) Modifier.border(3.dp, Color.White, shape).border(5.dp, Ink, shape)
        else Modifier
    )
}

@Composable
private fun Brand() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Image(painterResource(R.drawable.mark), null, Modifier.size(36.dp))
        Text("Кадр", fontWeight = FontWeight.Black, fontSize = 28.sp, letterSpacing = (-1).sp)
    }
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun Welcome(choose: (DisplayMode) -> Unit) {
    val tvDevice = LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    val input = LocalInputModeManager.current
    val preferred = if (tvDevice) DisplayMode.TV else DisplayMode.PHONE
    val initial = remember { FocusRequester() }
    Surface(Modifier.fillMaxSize(), color = Ink) {
        BoxWithConstraints(Modifier.safeDrawingPadding(), contentAlignment = Alignment.Center) {
            val wide = maxWidth >= 580.dp
            val short = maxHeight < 420.dp
            val spacing = if (short) 10.dp else 18.dp
            Column(Modifier.widthIn(max = 780.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = spacing), verticalArrangement = Arrangement.spacedBy(spacing)) {
                Box(Modifier.fillMaxWidth().height(if (short) 110.dp else if (wide) 208.dp else 248.dp).clip(Shape)) {
                    Landscape(Modifier.matchParentSize())
                    Column(Modifier.fillMaxSize().padding(if (short) 14.dp else 24.dp), verticalArrangement = Arrangement.SpaceBetween) {
                        Brand()
                        Text("Как будете смотреть?", fontWeight = FontWeight.ExtraBold,
                            fontSize = if (wide && !short) 36.sp else 28.sp, lineHeight = 32.sp)
                    }
                }
                val options: @Composable (Modifier) -> Unit = { size ->
                    DisplayMode.entries.forEach { mode ->
                        var focus by remember { mutableStateOf(false) }
                        val active = focus && (tvDevice || LocalInputModeManager.current.inputMode == InputMode.Keyboard)
                        val fg = if (active) Ink else Color.White
                        Row(size.then(if (mode == preferred) Modifier.focusRequester(initial) else Modifier)
                            .onFocusChanged { focus = it.isFocused }.clip(Shape).background(if (active) Lime else Panel)
                            .clickable { choose(mode) }.padding(if (short) 16.dp else 22.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Icon(mode.icon, null, Modifier.size(36.dp), tint = if (active) Ink else Lime)
                            Column(Modifier.weight(1f)) {
                                Text(mode.label, color = fg, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                                Text(if (mode == DisplayMode.TV) "Управление пультом" else "Сенсорный экран",
                                    color = if (active) Ink else Muted, fontSize = 14.sp)
                            }
                        }
                    }
                }
                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { options(Modifier.weight(1f)) }
                else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { options(Modifier.fillMaxWidth()) }
                Text("Режим можно изменить в настройках.", color = Muted, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
            LaunchedEffect(wide) {
                if (tvDevice) input.requestInputMode(InputMode.Keyboard)
                initial.requestFocus()
            }
        }
    }
}

@Composable
fun ModeSetting(current: DisplayMode, choose: (DisplayMode) -> Unit) {
    val initial = remember { FocusRequester() }
    Text("Режим интерфейса", fontWeight = FontWeight.Bold)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DisplayMode.entries.forEach { mode ->
            val selected = mode == current
            val fg = if (selected) Ink else Color.White
            Column(Modifier.weight(1f).then(if (selected) Modifier.focusRequester(initial) else Modifier)
                .clip(Shape).background(if (selected) Lime else Ink).remoteFocus(Shape)
                .selectable(selected, role = Role.RadioButton) { if (!selected) choose(mode) }.padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(mode.icon, null, tint = fg)
                Text(mode.label, color = fg, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
        }
    }
    LaunchedEffect(current) { initial.requestFocus() }
}

val tabs = listOf("Главная" to Icons.Rounded.Home, "Загрузки" to Icons.Rounded.FileDownload,
    "История" to Icons.Rounded.History)

@Composable
fun TvMenu(tab: Int, select: (Int) -> Unit, link: () -> Unit, settings: () -> Unit) {
    val start = remember { FocusRequester() }
    val compact = LocalConfiguration.current.screenHeightDp < 420
    Column(Modifier.width(194.dp).fillMaxHeight().verticalScroll(rememberScrollState())
        .padding(horizontal = 10.dp, vertical = if (compact) 6.dp else 20.dp).focusGroup(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 8.dp)) {
        Box(Modifier.padding(start = 16.dp, bottom = if (compact) 6.dp else 20.dp)) { Brand() }
        val items = tabs + listOf("Ссылка" to Icons.Rounded.AddLink, "Настройки" to Icons.Rounded.Tune)
        items.forEachIndexed { index, (text, icon) ->
            if (index == tabs.size) HorizontalDivider(color = Panel)
            val active = index == tab
            var focused by remember { mutableStateOf(false) }
            val fg = if (focused) Ink else if (active) Lime else Muted
            Row(Modifier.fillMaxWidth().height(if (compact) 46.dp else 56.dp)
                .then(if (active) Modifier.focusRequester(start) else Modifier)
                .onFocusChanged { focused = it.isFocused }.clip(RoundedCornerShape(16.dp))
                .background(if (focused) Lime else if (active) Panel else Color.Transparent)
                .selectable(active) {
                    when (index) {
                        tabs.size -> link()
                        tabs.size + 1 -> settings()
                        else -> select(index)
                    }
                }.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(icon, null, tint = fg)
                Text(text, color = fg, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    LaunchedEffect(tab) { start.requestFocus() }
}

// Keep the keyboard closed while the viewer moves through search with the remote.
@Composable
fun TvSearch(query: String, hint: String, modifier: Modifier, search: (String) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Row(modifier.heightIn(min = 56.dp).clip(CircleShape).background(Panel).remoteFocus()
        .clickable { editing = true }.padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Search, null, tint = Lime)
        Text(query.ifBlank { hint }, color = if (query.isBlank()) Muted else Color.White, maxLines = 1)
    }
    if (query.isNotBlank()) IconButton({ search("") }, Modifier.remoteFocus()) { Icon(Icons.Rounded.Close, "Сбросить") }
    if (editing) {
        var term by remember { mutableStateOf(query) }
        val field = remember { FocusRequester() }
        fun submit() {
            editing = false
            search(term.trim())
        }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text(hint) },
            text = {
                OutlinedTextField(term, { term = it }, Modifier.fillMaxWidth().focusRequester(field),
                    singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }))
                LaunchedEffect(Unit) { field.requestFocus() }
            }, confirmButton = { Button(::submit, Modifier.remoteFocus()) { Text("Найти") } },
            dismissButton = { TextButton({ editing = false }, Modifier.remoteFocus()) { Text("Отмена") } })
    }
}
