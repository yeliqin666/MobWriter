package dev.mobwriter.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.coroutines.resume

private const val MermaidOrigin = "https://appassets.androidplatform.net"
private const val MermaidDocument = "$MermaidOrigin/mermaid/index.html"
private const val DiagramLimit = 12_000

internal data class MermaidRequest(val source: String, val dark: Boolean, val width: Int, val density: Float)

internal data class MermaidResult(val bitmap: Bitmap? = null, val error: String? = null)

/** A single offscreen renderer per article, with a bounded cache of finished diagrams. */
internal class MermaidRenderer(private val context: Context) {
    private val results = object : LruCache<MermaidRequest, MermaidResult>(16 * 1024 * 1024) {
        override fun sizeOf(key: MermaidRequest, value: MermaidResult): Int =
            (value.bitmap?.allocationByteCount ?: 0) + key.source.length * 2 + 256
    }
    private val mutex = Mutex()
    private var browser: WebView? = null

    fun cached(request: MermaidRequest): MermaidResult? = results.get(request)

    suspend fun render(request: MermaidRequest): MermaidResult = mutex.withLock {
        results.get(request)?.let { return@withLock it }
        if (request.source.isBlank()) return@withLock MermaidResult(error = "图表代码为空")
        if (request.source.length > DiagramLimit) return@withLock MermaidResult(error = "图表代码过长")

        val rendered = withTimeoutOrNull(12_000) {
            val view = browser ?: createBrowser()?.also { browser = it }
                ?: return@withTimeoutOrNull MermaidResult(error = "系统 WebView 不可用")
            while (view.evaluate("typeof window.mobwriterRender === 'function'") != "true") delay(60)
            val source = JSONObject.quote(request.source)
            view.evaluate("window.mobwriterRender($source, ${request.dark}, ${request.width}, ${request.density})")
            var json = view.evaluate("window.mobwriterResult")
            while (json == null || json == "null") {
                delay(60)
                json = view.evaluate("window.mobwriterResult")
            }
            withContext(Dispatchers.Default) { decodeResult(json) }
        }
        if (rendered == null) {
            resetBrowser()
            MermaidResult(error = "图表渲染超时")
        } else {
            results.put(request, rendered)
            rendered
        }
    }

    fun close() {
        results.evictAll()
        resetBrowser()
    }

    private fun resetBrowser() {
        val view = browser
        browser = null
        view?.destroy()
    }

    // Only the packaged renderer scripts run. Diagram source is passed as a JSON string.
    @SuppressLint("SetJavaScriptEnabled")
    private fun createBrowser(): WebView? = runCatching {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.allowContentAccess = false
            settings.allowFileAccess = false
            settings.blockNetworkLoads = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                    localResource(request)

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (browser === view) resetBrowser()
                    return true
                }
            }
            loadUrl(MermaidDocument)
        }
    }.getOrNull()

    private fun localResource(request: WebResourceRequest): WebResourceResponse {
        val uri = request.url
        if (request.method == "GET" && uri.toString() == "$MermaidOrigin${uri.path}") {
            try {
                when (uri.path) {
                    "/mermaid/index.html" ->
                        return WebResourceResponse("text/html", "UTF-8", context.assets.open("mermaid/index.html"))
                    "/mermaid/preview.js" ->
                        return WebResourceResponse("text/javascript", "UTF-8", context.assets.open("mermaid/preview.js"))
                    "/mermaid/mermaid.min.js" ->
                        return WebResourceResponse("text/javascript", "UTF-8", context.assets.open("mermaid/mermaid.min.js"))
                }
            } catch (_: IOException) {
                // Missing or unreadable assets are reported by the renderer timeout.
            }
        }
        return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(byteArrayOf()))
    }

    private suspend fun WebView.evaluate(script: String): String? {
        if (browser !== this) return null
        return suspendCancellableCoroutine { continuation ->
            evaluateJavascript(script) { if (continuation.isActive) continuation.resume(it) }
        }
    }

    private fun decodeResult(value: String): MermaidResult = runCatching {
        val result = JSONObject(value)
        if (result.has("error")) return MermaidResult(error = result.getString("error"))
        val bytes = Base64.decode(result.getString("png"), Base64.DEFAULT)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("PNG decode failed")
        MermaidResult(bitmap = bitmap)
    }.getOrElse { MermaidResult(error = "图表图像载入失败") }
}

@Composable
internal fun rememberMermaidRenderer(): MermaidRenderer {
    val context = LocalContext.current
    val renderer = remember(context) { MermaidRenderer(context) }
    DisposableEffect(renderer) { onDispose { renderer.close() } }
    return renderer
}

@Composable
internal fun MermaidPreview(source: String, renderer: MermaidRenderer, onEdit: (() -> Unit)? = null) {
    val shape = RoundedCornerShape(12.dp)
    val density = LocalDensity.current
    val dark = isSystemInDarkTheme()
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().clip(shape)
            .then(if (onEdit == null) Modifier else Modifier.clickable(onClickLabel = "编辑 Mermaid 代码", onClick = onEdit))
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val available = with(density) { maxWidth.roundToPx() }.coerceIn(1, 1600)
        val request = remember(source, dark, available, density.density) {
            MermaidRequest(source, dark, available, density.density)
        }
        var result by remember(renderer, request) { mutableStateOf(renderer.cached(request)) }
        LaunchedEffect(renderer, request) { if (result == null) result = renderer.render(request) }

        val rendered = result
        val bitmap = rendered?.bitmap
        if (bitmap != null) {
            Image(
                bitmap = remember(bitmap) { bitmap.asImageBitmap() },
                contentDescription = "Mermaid 图表",
                modifier = Modifier.width(with(density) { bitmap.width.toDp() }.coerceAtMost(maxWidth)),
            )
        } else {
            Box(Modifier.fillMaxWidth().background(MiuixTheme.colorScheme.secondaryContainer, shape).padding(12.dp)) {
                Column {
                    Text(if (rendered == null) "正在渲染 Mermaid…" else "Mermaid 图表无法渲染", color = Muted)
                    rendered?.error?.let {
                        Text(it, color = Muted, style = MiuixTheme.textStyles.footnote1, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
    }
}
