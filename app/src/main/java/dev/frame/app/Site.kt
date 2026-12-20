package dev.frame.app

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.View
import android.webkit.*
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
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

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun Site(app: Frame, address: String, copies: List<Copy>, play: (Video) -> Unit,
         external: (android.net.Uri) -> Unit, detail: (String) -> Unit, exit: () -> Unit, choose: (Video) -> Unit) {
    val context = LocalContext.current
    val streams = remember { mutableStateListOf<String>() }
    var chooser by remember { mutableStateOf(false) }
    var pageTitle by remember { mutableStateOf("") }
    var sawLogin by remember { mutableStateOf(false) }
    var exited by remember { mutableStateOf(false) }
    var showFiles by remember { mutableStateOf(false) }
    val matches = remember(copies, pageTitle) { copies.matches(pageTitle) }
    var error by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf<View?>(null) }
    var callback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
    val site = app.site
    val view = remember(address) {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    if (!r.isForMainFrame) return r.url.scheme !in listOf("https", "about", "blob")
                    if (belongs(r.url.toString(), site)) {
                        if (r.hasGesture() && filmUrl(r.url.toString())) {
                            v.post { if (!exited) detail(r.url.toString()) }
                            return true
                        }
                        return false
                    }
                    Toast.makeText(context, "Переход за пределы сайта заблокирован", Toast.LENGTH_SHORT).show()
                    return true
                }
                override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) {
                    if (!belongs(url, site)) { v.stopLoading(); error = true; return }
                    pageTitle = ""
                    streams.clear()
                    loading = true
                    error = false
                }
                override fun onPageFinished(v: WebView, url: String) {
                    loading = false
                    CookieManager.getInstance().flush()
                }
                override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                    if (r.isForMainFrame) { error = true; loading = false }
                }
                override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse? {
                    // Only offer directly visible video requests. No JavaScript bridge or access to input values.
                    val url = request.url.toString()
                    if (request.method == "GET" && mediaType(url) != null) v.post {
                        if (belongs(v.url.orEmpty(), site) && url !in streams && streams.size < 20) streams.add(url)
                    }
                    return null
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowCustomView(v: View, cb: CustomViewCallback) { custom = v; callback = cb }
                override fun onHideCustomView() { custom = null; callback = null }
            }
            setDownloadListener { url, _, _, mime, _ ->
                if (secure(url) != null && (mediaType(url) != null || mime?.startsWith("video/") == true))
                    choose(Video(url, pageTitle.ifBlank { title.orEmpty() }))
                else Toast.makeText(context, "Нужна прямая ссылка на видео", Toast.LENGTH_SHORT).show()
            }
            if (belongs(address, site)) loadUrl(address) else error = true
        }
    }
    // Inspect only page structure and public film headings, never input values.
    LaunchedEffect(view) {
        while (true) {
            val current = view.url.orEmpty()
            if (!error && !loading && belongs(current, site)) {
                view.evaluateJavascript("""
                    (() => {
                      const login = document.querySelector('form#loginForm input[name=login_password], form[action*="/login"] input[type=password]');
                      const account = document.querySelector('.b-content__inline_item, .b-videosaves__list_item, .b-favorites_content, a[href*="logout"], .b-tophead__userprofile');
                      const title = document.querySelector('.b-post__title h1, .b-post__title, h1[itemprop=name], h1');
                      return [!!login && !!login.getClientRects().length, !!account,
                        title ? title.textContent.trim().slice(0,200) : document.title.slice(0,200)];
                    })()
                """.trimIndent()) { data ->
                    if (view.url != current || error || loading) return@evaluateJavascript
                    val info = runCatching { org.json.JSONArray(data) }.getOrNull() ?: return@evaluateJavascript
                    val form = info.optBoolean(0)
                    if (form) sawLogin = true
                    if (!exited && returnToApp(sawLogin, form, info.optBoolean(1), belongs(current, site))) {
                        exited = true
                        CookieManager.getInstance().flush()
                        exit()
                    }
                    pageTitle = if (form) "" else heading(info.optString(2))
                }
            }
            kotlinx.coroutines.delay(if (sawLogin || pageTitle.isEmpty()) 600L else 2200L)
        }
    }
    DisposableEffect(view) {
        onDispose {
            exited = true
            callback?.onCustomViewHidden()
            view.stopLoading()
            view.destroy()
        }
    }
    LifecycleResumeEffect(view) {
        view.onResume()
        onPauseOrDispose { view.onPause() }
    }
    BackHandler {
        if (custom != null) callback?.onCustomViewHidden()
        else if (view.canGoBack()) view.goBack() else exit()
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(exit, Modifier.remoteFocus()) { Icon(Icons.Rounded.Close, "К каталогу") }
            Text(site.removePrefix("https://"), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton({ view.reload() }, Modifier.remoteFocus()) { Icon(Icons.Rounded.Refresh, "Обновить") }
            if (streams.isEmpty()) TextButton({ chooser = true }, Modifier.remoteFocus()) { Text("Видео") }
            else Button({ chooser = true }, Modifier.remoteFocus()) { Text("Видео · ${streams.size}") }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = Color(0xff3d4651))
        if (error) Text("Страница недоступна. Проверьте сеть и адрес.", Modifier.padding(16.dp))
        if (matches.isNotEmpty()) Row(Modifier.fillMaxWidth().background(Panel).remoteFocus(Shape).clickable { showFiles = true }
            .padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.OfflinePin, null, tint = Lime)
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text("На устройстве · ${matches.size}", color = Lime, fontWeight = FontWeight.Bold)
                Text(matches.first().video.title, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Rounded.ChevronRight, "Открыть версии")
        }
        AndroidView({ view }, Modifier.weight(1f).fillMaxWidth())
    }
    custom?.let { full -> AndroidView({ full }, Modifier.fillMaxSize().background(Color.Black)) }
    if (showFiles) AlertDialog(onDismissRequest = { showFiles = false }, title = { Text("Совпадения по названию") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                matches.forEach { file -> FileRow(file, { showFiles = false; play(it) }, external) }
            }
        }, confirmButton = { TextButton({ showFiles = false }, Modifier.remoteFocus()) { Text("Закрыть") } })
    if (chooser) AlertDialog(onDismissRequest = { chooser = false }, title = { Text("Видео на странице") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (streams.isEmpty()) Text("Запустите видео на странице и откройте это меню ещё раз. Если сайт не отдаёт прямую ссылку, смотрите в его плеере.")
                else Text("Выберите источник. На странице могут быть трейлеры или реклама. Перед скачиванием проверьте видео.")
                streams.forEach { url ->
                    val uri = secure(url)!!
                    Column(Modifier.fillMaxWidth().remoteFocus(Shape).clickable {
                        view.evaluateJavascript("document.querySelectorAll('video').forEach(v=>v.pause())", null)
                        chooser = false
                        choose(Video(url, pageTitle.ifBlank { view.title.orEmpty() }))
                    }.padding(vertical = 14.dp)) {
                        Text("${mediaType(url)}   ·   ${uri.host}", color = Lime)
                        Text(uri.pathSegments.takeLast(2).joinToString("/"), maxLines = 2,
                            overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
                    }
                }
            }
        }, confirmButton = { TextButton({ chooser = false }, Modifier.remoteFocus()) { Text("Закрыть") } })
}
