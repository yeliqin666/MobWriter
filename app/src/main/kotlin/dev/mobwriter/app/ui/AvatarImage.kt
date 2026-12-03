package dev.mobwriter.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream

internal fun decodeAvatar(bytes: ByteArray): ImageBitmap? {
    if (bytes.isEmpty()) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 256)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
        })?.asImageBitmap()
    }.getOrNull()
}

/** 解析服务端存的 data URI（`data:image/...;base64,...`）头像；空串或损坏时返回 null。 */
internal fun decodeAvatarDataUri(uri: String?): ImageBitmap? {
    if (uri.isNullOrBlank()) return null
    val comma = uri.indexOf(',')
    if (comma < 0 || !uri.startsWith("data:image/")) return null
    val bytes = runCatching {
        Base64.decode(uri.substring(comma + 1), Base64.DEFAULT)
    }.getOrNull() ?: return null
    return decodeAvatar(bytes)
}

/**
 * 把选中的图片压成 256px 方形 JPEG 的 data URI，控制在服务端 256 KiB 限制内；
 * 解码失败返回 null。
 */
internal fun encodeAvatarDataUri(bytes: ByteArray): String? {
    if (bytes.isEmpty()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val sample = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 256)
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
        inSampleSize = sample
    }) ?: return null
    val side = minOf(decoded.width, decoded.height)
    val cropped = if (side == decoded.width && side == decoded.height) decoded else
        Bitmap.createBitmap(decoded, (decoded.width - side) / 2, (decoded.height - side) / 2, side, side)
    val scaled = Bitmap.createScaledBitmap(cropped, 256, 256, true)
    if (cropped !== decoded) decoded.recycle()
    if (scaled !== cropped) cropped.recycle()
    val stream = ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.JPEG, 82, stream)
    scaled.recycle()
    val encoded = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
    return "data:image/jpeg;base64,$encoded"
}
