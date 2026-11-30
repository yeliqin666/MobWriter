package dev.mobwriter.app.ui

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpResponse
import dev.mobwriter.app.core.model.BlogSettings
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditorImageCacheTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun revisitingAndOpeningTheViewerReuseOneDownload() = runBlocking {
        val bytes = png()
        val requests = AtomicInteger()
        val cache = EditorImageCache(temporary.root, blog(bytes, requests))
        try {
            val source = EditorImageSource("source/images/sample.png", local = false)
            val first = async { cache.loadPreview(source) }
            val second = async { cache.loadPreview(source) }
            val preview = requireNotNull(first.await())
            assertSame(preview, second.await())
            assertSame(preview, cache.preview(source))
            assertArrayEquals(bytes, requireNotNull(cache.loadViewer(source)).original)
            assertEquals(1, requests.get())
        } finally {
            cache.close()
        }
        assertEquals(0, temporary.root.listFiles()?.size)
    }

    @Test
    fun diskReusesEvictedPreviewsAndEnforcesItsOwnBudget() = runBlocking {
        val bytes = png()
        val requests = AtomicInteger()
        val cache = EditorImageCache(temporary.root, blog(bytes, requests), previewBudget = 1, diskBudget = bytes.size)
        try {
            val first = EditorImageSource("source/images/first.png", local = false)
            val second = EditorImageSource("source/images/second.png", local = false)
            requireNotNull(cache.loadPreview(first))
            assertNull(cache.preview(first))
            requireNotNull(cache.loadPreview(first))
            assertEquals(1, requests.get())

            requireNotNull(cache.loadPreview(second))
            assertEquals(1, temporary.root.listFiles()?.size)
            requireNotNull(cache.loadPreview(first))
            assertEquals(3, requests.get())
        } finally {
            cache.close()
        }
    }

    private fun blog(bytes: ByteArray, requests: AtomicInteger): BlogService {
        val encoded = Base64.getEncoder().encodeToString(bytes)
        return BlogService(
            GitHubClient({
                requests.incrementAndGet()
                HttpResponse(200, """{"content":"$encoded"}""".toByteArray())
            }, "token"),
            BlogSettings(owner = "example-owner", repo = "example-app", token = "token"),
        )
    }

    private fun png(): ByteArray = ByteArrayOutputStream().use { output ->
        val bitmap = createBitmap(16, 12)
        try {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            output.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
