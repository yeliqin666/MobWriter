package dev.mobwriter.app.ui

import android.util.LruCache
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.HexoPaths
import dev.mobwriter.app.core.model.Block
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

internal data class EditorImageSource(val path: String, val local: Boolean)

internal data class ViewerDetail(val original: ByteArray, val decoded: DecodedEditorImage)

private val imageWorker = Dispatchers.IO.limitedParallelism(2)

/** One article session. Keep decoded previews hot and retain original downloads on disk for revisits. */
internal class EditorImageCache(
    private val cacheDir: File,
    private val blog: BlogService,
    previewBudget: Int = 32 * 1024 * 1024,
    private val diskBudget: Int = 96 * 1024 * 1024,
) {
    private data class Download(val file: File, val bytes: Int)

    private val locks = Array(32) { Mutex() }
    private val previews = object : LruCache<EditorImageSource, DecodedEditorImage>(previewBudget) {
        override fun sizeOf(key: EditorImageSource, value: DecodedEditorImage) = value.bitmap.allocationByteCount
    }
    private val downloads = object : LruCache<EditorImageSource, Download>(diskBudget) {
        override fun sizeOf(key: EditorImageSource, value: Download) = value.bytes

        override fun entryRemoved(evicted: Boolean, key: EditorImageSource, oldValue: Download, newValue: Download?) {
            oldValue.file.delete()
        }
    }
    private var closed = false

    fun source(image: Block.Image, postPath: String?): EditorImageSource? {
        val pending = image.pendingFile?.takeIf { it.isNotBlank() }
        if (pending != null) return EditorImageSource(pending, local = true)
        if (image.src.startsWith("https://") || image.src.startsWith("http://")) return EditorImageSource(image.src, local = false)
        return postPath?.let { HexoPaths.repoPathForImage(blog.settings.postsPath, it, image.src) }
            ?.let { EditorImageSource(it, local = false) }
    }

    fun preview(source: EditorImageSource?): DecodedEditorImage? = source?.let(previews::get)

    suspend fun loadPreview(source: EditorImageSource): DecodedEditorImage? = load(source) {
        previews.get(source) ?: loadDecoded(source, 1600)?.decoded?.also { decoded ->
            synchronized(downloads) { if (!closed) previews.put(source, decoded) }
        }
    }

    suspend fun loadViewer(source: EditorImageSource): ViewerDetail? = load(source) {
        loadDecoded(source, 4096)
    }

    fun close() = synchronized(downloads) {
        closed = true
        previews.evictAll()
        downloads.evictAll()
    }

    private suspend fun <T> load(source: EditorImageSource, action: () -> T): T = withContext(imageWorker) {
        // A second card or the viewer for the same image reuses an in-flight download.
        locks[(source.hashCode() and Int.MAX_VALUE) % locks.size].withLock { action() }
    }

    private fun loadDecoded(source: EditorImageSource, maxSide: Int): ViewerDetail? {
        if (source.local) {
            val bytes = runCatching { File(source.path).readBytes() }.getOrNull() ?: return null
            return decodeImage(bytes, maxSide)?.let { ViewerDetail(bytes, it) }
        }

        val cached = synchronized(downloads) {
            if (closed) return null
            downloads.get(source)?.let { download ->
                runCatching { download.file.readBytes() }.getOrElse {
                    downloads.remove(source)
                    null
                }
            }
        }
        if (cached != null) return decodeImage(cached, maxSide)?.let { ViewerDetail(cached, it) }

        val bytes = runCatching { blog.loadImage(source.path) }.getOrNull() ?: return null
        val decoded = decodeImage(bytes, maxSide) ?: return null
        if (bytes.size <= diskBudget) storeDownload(source, bytes)
        return ViewerDetail(bytes, decoded)
    }

    private fun storeDownload(source: EditorImageSource, bytes: ByteArray) {
        val temporary = runCatching { File.createTempFile("editor-image-", ".cache", cacheDir) }.getOrNull() ?: return
        val written = runCatching { temporary.writeBytes(bytes) }.isSuccess
        synchronized(downloads) {
            if (written && !closed) downloads.put(source, Download(temporary, bytes.size))
            else temporary.delete()
        }
    }
}
