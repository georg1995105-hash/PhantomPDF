package pro.veor.phantompdf

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val OFFICE_HOST = "pdf-pro-office.invalid"
private const val OFFICE_ROOT = "https://$OFFICE_HOST/office/"
// Response headers apply the same policy to dedicated module workers, not just the document.
private const val OFFICE_CSP = "default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; worker-src 'self' blob:; connect-src 'self'; img-src 'self' blob: data:; font-src 'self' blob: data:; style-src 'self' 'unsafe-inline'; media-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-src 'none'"

/** Exact host and path allow-list; never serve user-supplied paths or file URLs. */
internal fun officeAssetPath(uri: Uri): String? {
    if (uri.scheme != "https" || uri.host != OFFICE_HOST || uri.port != -1 || uri.userInfo != null) return null
    val path = uri.path ?: return null
    if (!path.startsWith("/office/")) return null
    val parts = path.removePrefix("/office/").split('/')
    if (parts.any { it.isEmpty() || it == "." || it == ".." || !it.matches(Regex("[A-Za-z0-9._-]+")) }) return null
    return when {
        parts.size == 1 && parts[0] in setOf("index.html", "viewer.js", "viewer.css", "fallback.js", "document.bin") -> path.removePrefix("/")
        parts.first() == "vendor" && parts.size in 2..3 -> path.removePrefix("/")
        else -> null
    }
}
private fun forbidden() = WebResourceResponse(
    "text/plain", "UTF-8", 403, "Forbidden", mapOf("Cache-Control" to "no-store"),
    ByteArrayInputStream(ByteArray(0))
)

private class LocalOfficeClient(private val context: Context, private val file: File) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
    @Deprecated("Prevent navigation on API 23")
    override fun shouldOverrideUrlLoading(view: WebView, url: String) = true

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        if (request.method != "GET") return forbidden()
        val path = officeAssetPath(request.url) ?: return forbidden()
        val headers = mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff", "Content-Security-Policy" to OFFICE_CSP)
        return try {
            if (path == "office/document.bin") {
                val size = file.length()
                if (!file.isFile || size !in 1..OFFICE_FILE_LIMIT) return forbidden()
                WebResourceResponse("application/octet-stream", null, 200, "OK",
                    headers + ("Content-Length" to size.toString()), file.inputStream())
            } else {
                val mime = when (path.substringAfterLast('.')) {
                    "html" -> "text/html"
                    "css" -> "text/css"
                    "js", "mjs" -> "text/javascript"
                    "wasm" -> "application/wasm"
                    "json" -> "application/json"
                    "svg" -> "image/svg+xml"
                    "png" -> "image/png"
                    "woff", "woff2" -> "font/" + path.substringAfterLast('.')
                    "ttf" -> "font/ttf"
                    else -> "application/octet-stream"
                }
                val encoding = if (mime.startsWith("text/") || mime == "application/json") "UTF-8" else null
                WebResourceResponse(mime, encoding, 200, "OK", headers, context.assets.open(path))
            }
        } catch (_: Exception) {
            forbidden()
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun OfficeDocumentScreen(file: File, name: String, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val format = officeExtension(name)
    val valid by produceState<Boolean?>(null, file, format) {
        value = withContext(Dispatchers.IO) {
            format != null && runCatching { validateOfficeArchive(file, format) }.isSuccess
        }
    }
    val web = remember(context, file, name, valid) {
        if (format == null || valid != true) null else WebView(context).apply {
            settings.javaScriptEnabled = true // Trusted, bundled renderer only. No native JS interface.
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            @Suppress("DEPRECATION")
            settings.allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            settings.allowUniversalAccessFromFileURLs = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            settings.domStorageEnabled = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            settings.blockNetworkLoads = true
            webViewClient = LocalOfficeClient(context, file)
            loadUrl(OFFICE_ROOT + "index.html?format=" + format)
        }
    }
    DisposableEffect(web) {
        onDispose { web?.stopLoading(); web?.destroy() }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Назад") }
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        }
        if (web != null) {
            AndroidView(factory = { web }, modifier = Modifier.fillMaxSize())
        } else {
            Text(if (valid == null) "Проверяем документ…" else "Документ повреждён, защищён паролем или превышает допустимые ограничения.", Modifier.padding(16.dp))
        }
    }
}
