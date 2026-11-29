package dev.mobwriter.app.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as BitmapCanvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FitScreen
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.graphics.createBitmap
import androidx.core.view.WindowCompat
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.HexoPaths
import dev.mobwriter.app.core.model.Block
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import java.io.File
import java.io.OutputStream

internal data class DecodedEditorImage(val bitmap: Bitmap, val aspectRatio: Float, val mimeType: String)

internal data class EditorImageSelection(val block: Block.Image, val preview: DecodedEditorImage)

@Composable
internal fun EditorImageFigure(
    image: Block.Image,
    postPath: String?,
    blog: BlogService,
    body: TextStyle,
    onOpen: (EditorImageSelection) -> Unit,
    onCaptionChange: ((String) -> Unit)? = null,
) {
    var preview by remember(image.src, image.pendingFile, postPath, blog) { mutableStateOf<DecodedEditorImage?>(null) }
    var loading by remember(image.src, image.pendingFile, postPath, blog) { mutableStateOf(true) }
    LaunchedEffect(image.src, image.pendingFile, postPath, blog) {
        preview = withContext(Dispatchers.IO) {
            readImageBytes(image, postPath, blog)?.let { decodeImage(it, maxSide = 1600) }
        }
        loading = false
    }

    val captionStyle = body.copy(fontSize = body.fontSize * 0.82f, color = Muted, textAlign = TextAlign.Center)
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        val decoded = preview
        if (decoded == null) {
            Text(
                if (loading) "正在加载图片…" else "图片加载失败",
                style = captionStyle,
                modifier = Modifier.padding(vertical = 20.dp),
            )
        } else {
            Image(
                bitmap = remember(decoded) { decoded.bitmap.asImageBitmap() },
                contentDescription = image.alt.ifBlank { "图片" },
                modifier = Modifier.widthIn(max = 440.dp * decoded.aspectRatio)
                    .aspectRatio(decoded.aspectRatio)
                    .clickable(onClickLabel = "打开图片预览") {
                        focus.clearFocus()
                        onOpen(EditorImageSelection(image, decoded))
                    },
            )
        }

        val captionModifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        if (onCaptionChange != null) {
            BasicTextField(
                value = image.alt,
                onValueChange = { onCaptionChange(it.replace('\r', ' ').replace('\n', ' ')) },
                modifier = captionModifier.semantics { contentDescription = "图注" },
                textStyle = captionStyle,
                cursorBrush = SolidColor(Cinnabar),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                decorationBox = { inner ->
                    if (image.alt.isEmpty()) Text("添加图注", style = captionStyle, modifier = Modifier.fillMaxWidth())
                    inner()
                },
            )
        } else if (image.alt.isNotBlank()) {
            Text(image.alt, style = captionStyle, modifier = captionModifier)
        }
    }
}

private val ViewerBackground = Color(0xFF121212)
private const val ViewerMaxZoom = 8f

private data class ViewerDetail(val original: ByteArray, val decoded: DecodedEditorImage)

@Composable
internal fun EditorImageViewer(
    selection: EditorImageSelection,
    postPath: String?,
    blog: BlogService,
    onDismiss: () -> Unit,
) {
    var detail by remember(selection) { mutableStateOf<ViewerDetail?>(null) }
    LaunchedEffect(selection, postPath, blog) {
        detail = withContext(Dispatchers.IO) {
            val bytes = readImageBytes(selection.block, postPath, blog) ?: return@withContext null
            val decoded = decodeImage(bytes, maxSide = 4096) ?: return@withContext null
            ViewerDetail(bytes, decoded)
        }
    }

    val image = detail?.decoded ?: selection.preview
    val caption = selection.block.alt
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val fitted = remember(viewport, image.aspectRatio) {
        val width = minOf(viewport.width.toFloat(), viewport.height * image.aspectRatio)
        Size(width, width / image.aspectRatio)
    }
    val viewportCenter = Offset(viewport.width / 2f, viewport.height / 2f)
    var transform by remember(fitted, viewport) { mutableStateOf(ImageTransform()) }
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }

    fun save(fileName: String, mimeType: String, write: (OutputStream) -> Unit) {
        saving = true
        scope.launch {
            val success = withContext(Dispatchers.IO) {
                runCatching { saveToGallery(context, fileName, mimeType, write) }.isSuccess
            }
            saving = false
            Toast.makeText(context, if (success) "已保存到相册" else "保存失败，请重试", Toast.LENGTH_SHORT).show()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }
        Column(Modifier.fillMaxSize().background(ViewerBackground).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ViewerButton("关闭图片预览", onDismiss) { Icon(Icons.Outlined.Close, "关闭图片预览") }
                Row {
                    ViewerButton("恢复适屏", { transform = ImageTransform() }, transform.scale > 1f) {
                        Icon(Icons.Outlined.FitScreen, "恢复适屏")
                    }
                    ViewerButton("保存当前画面", enabled = !saving && viewport != IntSize.Zero, onClick = {
                        val size = viewport
                        val visible = transform
                        save("MobWriter-view-${System.currentTimeMillis()}.png", "image/png") { output ->
                            val capture = createBitmap(size.width, size.height)
                            try {
                                val canvas = BitmapCanvas(capture)
                                canvas.drawColor(ViewerBackground.toArgb())
                                canvas.drawViewerImage(image.bitmap, fitted, viewportCenter, visible)
                                check(capture.compress(Bitmap.CompressFormat.PNG, 100, output))
                            } finally {
                                capture.recycle()
                            }
                        }
                    }) { Icon(Icons.Outlined.Screenshot, "保存当前画面") }
                    val bytes = detail?.original
                    ViewerButton("保存原图", enabled = !saving && bytes != null, onClick = {
                        if (bytes != null) {
                            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(image.mimeType) ?: "img"
                            save("MobWriter-${System.currentTimeMillis()}.$extension", image.mimeType) { it.write(bytes) }
                        }
                    }) { Icon(Icons.Outlined.SaveAlt, "保存原图") }
                }
            }
            Canvas(
                Modifier.fillMaxWidth().weight(1f).clipToBounds().onSizeChanged { viewport = it }
                    .semantics { contentDescription = caption.ifBlank { "图片预览" } }
                    .pointerInput(fitted, viewport) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            transform = transform.zoomBy(zoom, centroid - viewportCenter, pan, fitted, viewportCenter)
                        }
                    }
                    .pointerInput(fitted, viewport) {
                        detectTapGestures(onDoubleTap = { position ->
                            transform = if (transform.scale > 1f) ImageTransform() else {
                                transform.zoomBy(2.5f, position - viewportCenter, Offset.Zero, fitted, viewportCenter)
                            }
                        })
                    },
            ) {
                drawIntoCanvas { it.nativeCanvas.drawViewerImage(image.bitmap, fitted, viewportCenter, transform) }
            }
        }
    }
}

@Composable
private fun ViewerButton(label: String, onClick: () -> Unit, enabled: Boolean = true, icon: @Composable () -> Unit) {
    AppIconButton(label, onClick, enabled = enabled, tint = Color.White, icon = icon)
}

private data class ImageTransform(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    fun zoomBy(zoom: Float, anchor: Offset, pan: Offset, fitted: Size, viewportCenter: Offset): ImageTransform {
        val next = (scale * zoom).coerceIn(1f, ViewerMaxZoom)
        val offset = anchor + (offset - anchor) * (next / scale) + pan
        val maxX = (fitted.width * next / 2f - viewportCenter.x).coerceAtLeast(0f)
        val maxY = (fitted.height * next / 2f - viewportCenter.y).coerceAtLeast(0f)
        return ImageTransform(next, Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY)))
    }
}

private val ViewerImagePaint = Paint(Paint.FILTER_BITMAP_FLAG)

private fun BitmapCanvas.drawViewerImage(bitmap: Bitmap, fitted: Size, center: Offset, transform: ImageTransform) {
    val position = center + transform.offset
    val halfWidth = fitted.width * transform.scale / 2f
    val halfHeight = fitted.height * transform.scale / 2f
    drawBitmap(bitmap, null, RectF(position.x - halfWidth, position.y - halfHeight, position.x + halfWidth, position.y + halfHeight), ViewerImagePaint)
}

private fun readImageBytes(image: Block.Image, postPath: String?, blog: BlogService): ByteArray? = runCatching {
    val pending = image.pendingFile
    if (!pending.isNullOrBlank()) File(pending).readBytes() else {
        postPath?.let { HexoPaths.repoPathForImage(blog.settings.postsPath, it, image.src) }?.let(blog::loadImage)
    }
}.getOrNull()

private fun decodeImage(bytes: ByteArray, maxSide: Int): DecodedEditorImage? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val mimeType = bounds.outMimeType ?: return null
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width <= 0 || height <= 0) return null
    var sample = 1
    while (maxOf(width, height) / sample > maxSide || (width / sample).toLong() * (height / sample) > 8_000_000L) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    return DecodedEditorImage(bitmap, width.toFloat() / height, mimeType)
}

private fun saveToGallery(context: Context, fileName: String, mimeType: String, write: (OutputStream) -> Unit) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
        put(MediaStore.Images.Media.MIME_TYPE, mimeType)
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MobWriter")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
    try {
        checkNotNull(resolver.openOutputStream(uri)).use(write)
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        check(resolver.update(uri, values, null, null) == 1)
    } catch (error: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw error
    }
}
