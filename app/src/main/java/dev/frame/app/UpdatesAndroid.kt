package dev.frame.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.util.Base64
import java.util.concurrent.TimeUnit

internal fun installedVersion(context: Context): String =
    context.packageManager.getPackageInfo(context.packageName,0).versionName.orEmpty()

internal fun verifiedRelease(text: String): KadrRelease {
    val release = requireNotNull(UpdateFeed.parse(text))
    val cert = CertificateFactory.getInstance("X.509").generateCertificate(
        Base64.getDecoder().decode(UpdateFeed.certificate).inputStream())
    val verifier = Signature.getInstance("SHA256withRSA")
    verifier.initVerify(cert)
    verifier.update(release.message.toByteArray())
    check(verifier.verify(Base64.getDecoder().decode(release.signature)))
    return release
}

private val updateClient = OkHttpClient.Builder().followSslRedirects(false)
    .callTimeout(60,TimeUnit.SECONDS).build()

private fun getUpdate(url: String, limit: Long): ByteArray {
    val request = Request.Builder().url(url).header("Cache-Control","no-cache").build()
    return updateClient.newCall(request).execute().use {
        check(it.isSuccessful)
        val body = checkNotNull(it.body)
        val source = body.source()
        check(body.contentLength() <= limit && !source.request(limit + 1))
        source.readByteArray().also { bytes -> check(bytes.isNotEmpty()) }
    }
}

@Suppress("DEPRECATION")
private fun downloadApk(context: Context, release: KadrRelease): File {
    val data = getUpdate(release.apkUrl, 64L * 1024 * 1024)
    check(okio.ByteString.of(*MessageDigest.getInstance("SHA-256").digest(data)).hex() == release.apkHash)
    val file = File(context.cacheDir,"updates/Kadr-${release.version}.apk")
    file.parentFile?.mkdirs()
    file.writeBytes(data)
    val pm = context.packageManager
    val current = pm.getPackageInfo(context.packageName,PackageManager.GET_SIGNATURES)
    val next = checkNotNull(pm.getPackageArchiveInfo(file.path,PackageManager.GET_SIGNATURES))
    check(next.packageName == current.packageName && next.versionName == release.version &&
        PackageInfoCompat.getLongVersionCode(next) == release.build.toLong() &&
        PackageInfoCompat.getLongVersionCode(next) > PackageInfoCompat.getLongVersionCode(current))
    check(!current.signatures.isNullOrEmpty() && current.signatures.contentEquals(next.signatures))
    return file
}

@Composable
internal fun UpdatePrompt(manual: Boolean, idle: Boolean, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var available by remember { mutableStateOf<KadrRelease?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }
    fun close() { available = null; message = ""; dismiss() }
    LaunchedEffect(manual) {
        if (checked && !manual) return@LaunchedEffect
        checked = true
        available = null
        busy = true
        message = if (manual) "Проверяем GitHub Releases…" else ""
        try {
            val result = withContext(Dispatchers.IO) {
                val release = verifiedRelease(getUpdate(UpdateFeed.latest,2048).decodeToString())
                val installed = context.packageManager.getPackageInfo(context.packageName,0)
                release.takeIf { it.newerThan(installed.versionName.orEmpty(),
                    PackageInfoCompat.getLongVersionCode(installed).toInt()) }
            }
            available = result
            message = when {
                result != null -> "Доступен Кадр ${result.version}. После скачивания Android попросит подтвердить установку."
                manual -> "Установлена последняя версия · ${installedVersion(context)}"
                else -> ""
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (manual) message = "Не удалось проверить обновления на GitHub. Повторите позже." }
        finally { busy = false }
    }

    fun install() {
        val release = available ?: return
        busy = true
        message = "Скачиваем и проверяем APK…"
        scope.launch {
            try {
                val apk = withContext(Dispatchers.IO) { downloadApk(context,release) }
                val uri = FileProvider.getUriForFile(context,context.packageName+".updates",apk)
                context.startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri,"application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                close()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "Не удалось скачать, проверить или открыть APK. Можно повторить попытку." }
            finally { busy = false }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) install()
        else message = "Чтобы продолжить, разрешите установку обновлений из Кадра в настройках устройства."
    }
    if (!idle || message.isEmpty()) return
    AlertDialog(onDismissRequest = { if (!busy) close() },
        title = { Text("Обновление Кадра") }, text = { Text(message) },
        confirmButton = {
            if (!busy && available != null) Button({
                try {
                    if (context.packageManager.canRequestPackageInstalls()) install()
                    else permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:"+context.packageName)))
                } catch (_: Exception) {
                    message = "Откройте настройки безопасности устройства и разрешите установку из Кадра."
                }
            },Modifier.remoteFocus()) { Text("Скачать и установить") }
        },
        dismissButton = {
            if (!busy) TextButton(::close,Modifier.remoteFocus()) { Text(if (available == null) "Закрыть" else "Позже") }
        })
}
