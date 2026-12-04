package dev.mobwriter.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import dev.mobwriter.app.core.model.ImageCompressTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageIntakeTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun summaryReportsBeforeAndAfterSizes() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("1023 B", formatBytes(1023))
        assertEquals("1.0 KiB", formatBytes(1024))
        assertEquals("1.5 KiB", formatBytes(1536))
        assertEquals("1.0 MiB", formatBytes(1024L * 1024))
        assertEquals("2.0 MiB", formatBytes(2L * 1024 * 1024))
        val saved = ImageIntake.SavedImage(
            path = "img.webp",
            originalBytes = 2 * 1024 * 1024,
            savedBytes = 180L * 1024,
            tier = ImageCompressTier.Standard,
        )
        assertEquals("标准 · 2.0 MiB → 180.0 KiB", saved.summary())
        assertEquals("清晰", ImageCompressTier.Clear.label())
        assertEquals("省空间", ImageCompressTier.Compact.label())
        assertEquals("最长边 1920，WebP 质量 80", ImageCompressTier.Standard.detail())
    }

    @Test
    fun undecodableBytesAreRejectedAndNeverWritten() {
        val marker = "GPS-SECRET-MARKER".toByteArray()
        val bytes = marker + byteArrayOf(1, 2, 3, 4)
        val result = ImageIntake.write(temporary.root, bytes)
        assertTrue(result is ImageIntake.SaveResult.Rejected)
        assertEquals(ImageIntake.UNDECODABLE_MESSAGE, (result as ImageIntake.SaveResult.Rejected).message)
        assertEquals(0, temporary.root.list()?.size ?: 0)
        assertFalse(directoryContains(temporary.root, marker))
    }

    @Test
    fun tiersLimitTheLongEdgeAndTheDefaultMatchesTheShippedPreset() {
        val between = png(1500, 400)
        val standard = stored(between)
        val clear = stored(between, ImageCompressTier.Clear)
        val compact = stored(between, ImageCompressTier.Compact)
        assertEquals(ImageCompressTier.Standard, standard.tier)
        assertTrue(standard.path.endsWith(".webp"))
        assertEquals(between.size, standard.originalBytes)
        assertTrue(standard.savedBytes > 0)
        assertTrue(standard.summary().startsWith("标准 · "))
        assertTrue(standard.summary().contains("→"))
        assertEquals(1500, longEdge(standard.path))
        assertEquals(1500, longEdge(clear.path))
        assertEquals(750, longEdge(compact.path))

        val wide = png(4000, 200)
        assertEquals(2000, longEdge(stored(wide, ImageCompressTier.Clear).path))
        assertEquals(1000, longEdge(stored(wide).path))
        assertEquals(1000, longEdge(stored(wide, ImageCompressTier.Compact).path))
    }

    @Test
    fun lowerQualityTierWritesASmallerFileWhenTheEdgeDoesNotChange() {
        val bytes = png(640, 480)
        val clear = stored(bytes, ImageCompressTier.Clear)
        val compact = stored(bytes, ImageCompressTier.Compact)
        assertEquals(640, longEdge(clear.path))
        assertEquals(640, longEdge(compact.path))
        assertTrue(compact.savedBytes < clear.savedBytes)
    }

    @Test
    fun reencodeDropsLocationAndDeviceInfoAndKeepsRotation() {
        val file = File(temporary.root, "shot.jpg")
        createBitmap(40, 16).use { bitmap ->
            FileOutputStream(file).use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_MODEL, "Camera")
            setLatLong(10.0, 20.0)
            saveAttributes()
        }
        val source = ExifInterface(file)
        assertEquals("Camera", source.getAttribute(ExifInterface.TAG_MODEL))
        assertNotNull(source.latLong)
        assertEquals(
            ExifInterface.ORIENTATION_ROTATE_90,
            source.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL),
        )

        val saved = stored(file.readBytes())
        checkNotNull(BitmapFactory.decodeFile(saved.path)).use { bitmap ->
            assertEquals(16, bitmap.width)
            assertEquals(40, bitmap.height)
        }
        val output = ExifInterface(saved.path)
        assertNull(output.latLong)
        assertNull(output.getAttribute(ExifInterface.TAG_MODEL))
        val orientation = output.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
        assertTrue(orientation == ExifInterface.ORIENTATION_UNDEFINED || orientation == ExifInterface.ORIENTATION_NORMAL)
    }

    private fun png(width: Int, height: Int): ByteArray = createBitmap(width, height).use { bitmap ->
        val pixels = IntArray(width * height) { index ->
            val red = (index * 37) and 0xFF
            val green = (index * 13) and 0xFF
            val blue = index and 0xFF
            (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            output.toByteArray()
        }
    }

    private fun stored(
        bytes: ByteArray,
        tier: ImageCompressTier = ImageCompressTier.Standard,
    ): ImageIntake.SavedImage {
        val result = ImageIntake.write(temporary.root, bytes, tier)
        assertTrue(result is ImageIntake.SaveResult.Saved)
        return (result as ImageIntake.SaveResult.Saved).image
    }

    private fun directoryContains(root: File, needle: ByteArray): Boolean {
        val files = root.listFiles() ?: return false
        return files.any { file ->
            file.isFile && file.readBytes().let { bytes -> bytes.indexOfSlice(needle) >= 0 } ||
                file.isDirectory && directoryContains(file, needle)
        }
    }

    private fun ByteArray.indexOfSlice(needle: ByteArray): Int {
        if (needle.isEmpty() || size < needle.size) return -1
        for (start in 0..size - needle.size) {
            if (needle.indices.all { this[start + it] == needle[it] }) return start
        }
        return -1
    }

    private fun longEdge(path: String): Int =
        checkNotNull(BitmapFactory.decodeFile(path)).use { bitmap -> maxOf(bitmap.width, bitmap.height) }

    private inline fun <T> Bitmap.use(block: (Bitmap) -> T): T = try {
        block(this)
    } finally {
        recycle()
    }
}
