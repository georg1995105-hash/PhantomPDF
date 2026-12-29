package pro.veor.phantompdf

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val BASE = "https://raw.githubusercontent.com/georg1995105-hash/PhantomPDF/main/"


data class UpdateInfo(val code: Long, val name: String, val url: String, val sha: String, val bytes: Long, val notes: String)

class UpdateFileProvider : FileProvider()

class Updates(private val context: Context) {
    private val pm = context.packageManager
    private val installed = packageInfo(context.packageName)
    val installedName = installed.versionName ?: "1.0"
    val installedCode = installed.versionCodeCompat()

    @Suppress("DEPRECATION")
    private fun packageInfo(packageName: String): android.content.pm.PackageInfo = when {
        Build.VERSION.SDK_INT >= 33 -> pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        Build.VERSION.SDK_INT >= 28 -> pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        else -> pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
    }
    @Suppress("DEPRECATION")
    private fun archiveInfo(path: String): android.content.pm.PackageInfo? = when {
        Build.VERSION.SDK_INT >= 33 -> pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        Build.VERSION.SDK_INT >= 28 -> pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES)
        else -> pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNATURES)
    }
    @Suppress("DEPRECATION")
    private fun android.content.pm.PackageInfo.versionCodeCompat(): Long =
        if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

    private fun connection(url: String): HttpURLConnection {
        require(url.startsWith(BASE)) { "Недопустимый адрес обновления" }
        return openAllowed(url)
    }
    private fun openAllowed(url:String):HttpURLConnection {
        val c=URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects=false
        c.connectTimeout=10000
        c.readTimeout=20000
        c.useCaches=false
        c.setRequestProperty("User-Agent","PhantomPDF/$installedName")
        c.setRequestProperty("Cache-Control","no-cache")
        return c
    }
    private fun manifestConnection():HttpURLConnection {
        val query="?check="+System.currentTimeMillis()/60000L
        val v2=connection(BASE+"ota-v2.json"+query)
        try {
            if(v2.responseCode!=HttpURLConnection.HTTP_NOT_FOUND) return v2
        } catch(e:Exception) { v2.disconnect();throw e }
        v2.disconnect()
        return connection(BASE+"ota.json"+query)
    }
    private fun apkConnection(info:UpdateInfo):HttpURLConnection {
        require(PdfApkRoute.accepts(info.name,info.url,info.bytes))
        if(info.url==PdfApkRoute.raw(info.name)) return connection(info.url)
        val origin=openAllowed(info.url)
        try {
            if(origin.responseCode !in setOf(301,302,303,307,308)) return origin
            val location=origin.getHeaderField("Location") ?: error("Нет адреса APK")
            require(PdfApkRoute.acceptsAssetRedirect(location)) { "Недопустимый адрес файла обновления" }
            origin.disconnect()
            return openAllowed(location) // no forwarded authorization, no automatic redirects
        } catch(e:Exception) { origin.disconnect();throw e }
    }
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        val c=manifestConnection()
        try {
            check(c.responseCode==200) { "Сервер обновлений недоступен" }
            val raw=c.inputStream.use { input ->
                val output=java.io.ByteArrayOutputStream()
                val buffer=ByteArray(4096)
                while(output.size()<=65536) {
                    val n=input.read(buffer)
                    if(n<0) break
                    output.write(buffer,0,n)
                }
                output.toByteArray()
            }
            require(raw.size<=65536)
            val o=JSONObject(raw.toString(Charsets.UTF_8))
            val code=o.getLong("versionCode")
            if(code<=installedCode) return@withContext null
            val name=o.getString("versionName")
            require(name.matches(Regex("[0-9]+[.][0-9]+[.][0-9]+")))
            val url=o.getString("apkUrl")
            val sha=o.getString("sha256").lowercase()
            val size=o.getLong("size")
            require(PdfApkRoute.accepts(name,url,size))
            require(sha.matches(Regex("[a-f0-9]{64}")))
            UpdateInfo(code,name,url,sha,size,o.optString("notes","").take(4000))
        } finally { c.disconnect() }
    }
    @Suppress("DEPRECATION")
    private fun signatures(info: android.content.pm.PackageInfo): Set<String> =
        (if(Build.VERSION.SDK_INT>=28) info.signingInfo?.apkContentsSigners?.toList() else info.signatures?.toList()).orEmpty().map { sign ->
            MessageDigest.getInstance("SHA-256").digest(sign.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()

    suspend fun download(info: UpdateInfo, progress: (Float)->Unit): File = withContext(Dispatchers.IO) {
        require(info.code>installedCode)
        val dir=File(context.cacheDir,"updates").apply { mkdirs() }
        require(PdfApkRoute.accepts(info.name,info.url,info.bytes))
        require(PdfApkRoute.canStage(dir.usableSpace,info.bytes,2)) { "Недостаточно места для загрузки и установки" }
        val temp=File.createTempFile("download-", ".apk",dir)
        val final=File(dir,"Phantom-PDF-${info.name}.apk")
        val digest=MessageDigest.getInstance("SHA-256")
        val c=try { apkConnection(info) } catch(e:Exception) { temp.delete();throw e }
        try {
            check(c.responseCode==200) { "Не удалось скачать обновление" }
            val length=c.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
            require(length<0 || length==info.bytes) { "Неверный размер APK" }
            var received=0L
            var lastReported=0L
            c.inputStream.use { input ->
                temp.outputStream().use { output ->
                    val buffer=ByteArray(65536)
                    while(true) {
                        ensureActive()
                        val n=input.read(buffer)
                        if(n<0)break
                        received+=n
                        require(received<=info.bytes) { "Неверный размер APK" }
                        output.write(buffer,0,n);digest.update(buffer,0,n)
                        if (received == info.bytes || received - lastReported >= (info.bytes / 100).coerceAtLeast(65536L)) {
                            lastReported=received
                            withContext(Dispatchers.Main) { progress(received.toFloat()/info.bytes) }
                        }
                    }
                }
            }
            require(received==info.bytes && digest.digest().joinToString(""){"%02x".format(it)}==info.sha) { "Контрольная сумма не совпала" }
            val packageInfo=archiveInfo(temp.absolutePath) ?: error("Неверный APK")
            require(packageInfo.packageName==context.packageName && packageInfo.versionCodeCompat()==info.code) { "Неверный пакет обновления" }
            val expected=signatures(installed)
            require(expected.isNotEmpty() && signatures(packageInfo)==expected) { "Подпись обновления не совпала" }
            if(final.exists())check(final.delete())
            check(temp.renameTo(final))
            dir.listFiles()?.filter { it!=final && it.extension=="apk" }?.forEach{it.delete()}
            final
        } finally { temp.delete();c.disconnect() }
    }
    fun canInstall(): Boolean = Build.VERSION.SDK_INT < 26 || pm.canRequestPackageInstalls()
    fun permissionIntent() = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+context.packageName))
    fun install(file: File): Boolean {
        if(!canInstall()) return false
        val uri=FileProvider.getUriForFile(context,context.packageName+".updates",file)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }
}

// Settings sends a request to the single app-level update dialog, avoiding competing dialogs.
internal class UpdateRequests {
    var generation by mutableIntStateOf(0)
        private set
    fun request() { generation++ }
}
internal val LocalUpdateRequests = staticCompositionLocalOf<UpdateRequests?> { null }

@Composable
fun UpdateControls(showTrigger: Boolean = true, automaticPromptAllowed: Boolean = true) {
    val requests = LocalUpdateRequests.current
    if (showTrigger && requests != null) {
        OutlinedButton(onClick = requests::request) { Text("Проверить обновления") }
        return
    }
    val context=LocalContext.current
    val updater=remember { Updates(context) }
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val policy=remember { AutoUpdatePolicy() }
    var available by remember { mutableStateOf<UpdateInfo?>(null) }
    var status by remember { mutableStateOf("") }
    var dialog by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(-1f) }
    var downloaded by remember { mutableStateOf<File?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val apk = downloaded
        if (apk != null && apk.isFile && updater.canInstall()) {
            try { updater.install(apk); status = "Подтвердите установку в Android" }
            catch (_: Exception) { status = "Не удалось запустить установку" }
        } else status = "Для обновления разрешите установку из PDF Pro"
    }
    fun beginInstall(file: File) {
        try {
            if (updater.canInstall()) {
                updater.install(file)
                status = "Подтвердите установку в Android"
            } else {
                status = "Разрешите установку из PDF Pro"
                permission.launch(updater.permissionIntent())
            }
        } catch (_: Exception) {
            status = "Не удалось запустить установку"
        }
    }

    fun checkNow(automatic: Boolean = false) {
        if(busy)return
        policy.recordAttempt(SystemClock.elapsedRealtime())
        busy=true;progress=-1f;status="Проверяем обновления…"
        scope.launch {
            try {
                val result=updater.check()
                if (available?.code != result?.code) downloaded=null
                available=result
                status=if(result==null) "У вас последняя версия" else "Доступна версия ${result.name}"
                if (!automatic) policy.recordOffer(result?.code)
            } catch(e: CancellationException){throw e}
            catch(e:Exception){status="Не удалось проверить обновления. Повторите позже."}
            finally {busy=false}
        }
    }

    if (!showTrigger) {
        // A cold start always checks; a foreground session is checked periodically.
        // Monotonic, in-memory throttling avoids stale 12-hour suppression after dismissal,
        // rotation, a failed network request, or an app restart.
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (policy.shouldCheck(SystemClock.elapsedRealtime())) checkNow(automatic = true)
                while (isActive) {
                    delay(AutoUpdatePolicy.POLL_INTERVAL_MS)
                    if (policy.shouldCheck(SystemClock.elapsedRealtime())) checkNow(automatic = true)
                }
            }
        }
        // Do not interrupt a document, scanner or note draft. The pending version remains
        // available and is announced when the user returns to the library.
        LaunchedEffect(automaticPromptAllowed, available?.code) {
            if (automaticPromptAllowed && policy.recordOffer(available?.code)) dialog=true
        }
        LaunchedEffect(requests?.generation) {
            if ((requests?.generation ?: 0)>0) {
                dialog=true
                checkNow()
            }
        }
    } else {
        if(available!=null) Button(onClick={dialog=true}) { Text("Обновить") }
        else OutlinedButton(onClick={dialog=true;checkNow()}) { Text("Обновления",style=MaterialTheme.typography.labelMedium) }
    }

    if(dialog) AlertDialog(
        onDismissRequest={if(!busy)dialog=false},
        title={Text("Обновления PDF Pro")},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text("Установлено: ${updater.installedName}",style=MaterialTheme.typography.bodyMedium)
                Text(status.ifBlank { "Проверить наличие новой версии" })
                available?.notes?.takeIf{it.isNotBlank()}?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
                if(busy) {
                    if(progress>=0f) {
                        LinearProgressIndicator(progress={progress.coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
                        Text("${(progress*100).toInt()}%")
                    } else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton={
            TextButton(enabled=!busy,onClick={
                val file=downloaded
                val info=available
                if(file!=null && file.isFile) {
                    beginInstall(file)
                } else if(info!=null){
                    downloaded=null
                    busy=true;progress=0f;status="Скачиваем обновление…"
                    scope.launch {
                        try {
                            val verified=updater.download(info){progress=it}
                            downloaded=verified
                            beginInstall(verified)
                        } catch(e:CancellationException){throw e}
                        catch(e:Exception){status="Не удалось скачать или проверить APK. Повторите позже."}
                        finally{busy=false;progress=-1f}
                    }
                } else checkNow()
            }){Text(if(downloaded!=null)"Установить" else if(available!=null)"Обновить" else "Проверить")}
        },
        dismissButton={TextButton(enabled=!busy,onClick={dialog=false}){Text("Закрыть")}}
    )
}
