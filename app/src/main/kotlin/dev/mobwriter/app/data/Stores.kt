package dev.mobwriter.app.data

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import dev.mobwriter.app.core.model.AccountSession
import dev.mobwriter.app.core.model.BlogAccount
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.ImageCompressTier
import dev.mobwriter.app.core.model.ImageMode
import dev.mobwriter.app.core.model.PostDocument
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import dev.mobwriter.app.core.model.PostSummary
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.util.Base64
import java.util.Locale
import java.util.UUID

internal class AccountStore internal constructor(
    private val prefs: SharedPreferences,
) {
    constructor(context: Context, cloudScope: String = "") : this(openPrefs(context, cloudScope))

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): AccountSession {
        val raw = prefs.getString(ACCOUNTS, null)
        if (raw != null) {
            val session = runCatching { json.decodeFromString<AccountSession>(raw) }.getOrNull()
                ?: return AccountSession()
            dropLegacyKeys()
            return session
        }
        val legacy = readLegacy()
        if (legacy.owner.isBlank() && legacy.repo.isBlank() && legacy.token.isBlank()) {
            return AccountSession()
        }
        val id = UUID.randomUUID().toString()
        val session = AccountSession(accounts = listOf(BlogAccount(id, legacy)), activeId = id)
        save(session)
        return session
    }

    fun save(session: AccountSession) {
        val editor = prefs.edit().putString(ACCOUNTS, json.encodeToString(session))
        legacyKeys().forEach { editor.remove(it) }
        editor.commit()
    }

    private fun dropLegacyKeys() {
        val stale = legacyKeys()
        if (stale.isEmpty()) return
        val editor = prefs.edit()
        stale.forEach { editor.remove(it) }
        editor.commit()
    }

    private fun legacyKeys(): Set<String> = prefs.all.keys.filter { it != ACCOUNTS }.toSet()

    private fun readLegacy(): BlogSettings = BlogSettings(
        owner = prefs.getString("owner", "") ?: "",
        repo = prefs.getString("repo", "") ?: "",
        branch = prefs.getString("branch", "main") ?: "main",
        postsPath = prefs.getString("posts", "source/_posts") ?: "source/_posts",
        imageMode = if (prefs.getString("images", "post") == "source") ImageMode.SourceImages else ImageMode.PostFolder,
        autoBuild = prefs.getBoolean("auto", true),
        workflow = prefs.getString("workflow", "publish.yml") ?: "publish.yml",
        token = prefs.getString("token", "") ?: "",
    )

    companion object {
        private const val ACCOUNTS = "accounts"
        /** 密码或令牌等私密凭据只允许存到加密偏好里；加密失效时不回退到明文存储。 */
        private fun openPrefs(context: Context, scope: String): SharedPreferences {
            val name = if (scope.isEmpty()) "mobwriter.settings" else "mobwriter.settings." + UUID.nameUUIDFromBytes(scope.toByteArray())
            val masterKey = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
            return EncryptedSharedPreferences.create(
                name,
                masterKey,
                context,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
    }
}

class DraftStore(context: Context, accountId: String = "") {
    private val directory = File(context.filesDir, "drafts/${draftFolderName(accountId)}").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val compact = Json { ignoreUnknownKeys = true }

    fun save(key: String, document: PostDocument) {
        val stored = StoredDraft(System.currentTimeMillis(), document, key)
        File(directory, "$key.json").writeText(json.encodeToString(stored))
    }

    fun load(key: String): StoredDraft? {
        val file = File(directory, "$key.json")
        if (!file.exists()) return null
        return runCatching { json.decodeFromString<StoredDraft>(file.readText()) }.getOrNull()
    }

    fun delete(key: String) {
        File(directory, "$key.json").delete()
    }

    /** 上次拉到的文章列表（只在这台手机上，跟草稿放在同一个账号目录里，删账号一起删）。[source] 换了仓库就作废。 */
    fun loadCatalog(source: String): List<PostSummary>? = runCatching {
        val file = File(directory, CATALOG)
        if (!file.exists()) return@runCatching null
        compact.decodeFromString<StoredCatalog>(file.readText()).takeIf { it.source == source }?.posts
    }.getOrNull()

    fun saveCatalog(source: String, posts: List<PostSummary>) {
        runCatching { File(directory, CATALOG).writeText(compact.encodeToString(StoredCatalog(source, posts))) }
    }

    fun list(): List<StoredDraft> =
        directory.listFiles { file -> file.extension == "json" }.orEmpty()
            .mapNotNull { file ->
                runCatching { json.decodeFromString<StoredDraft>(file.readText()) }.getOrNull()
            }
            .sortedByDescending { it.savedAt }

    companion object {
        fun keyForRemote(path: String): String =
            "p-" + Base64.getUrlEncoder().withoutPadding().encodeToString(path.toByteArray())

        fun newKey(): String = "n-" + UUID.randomUUID()

        /** 只删除这一个账号的草稿目录。 */
        fun deleteAccountFiles(context: Context, accountId: String) {
            val folder = draftFolderName(accountId)
            if (folder == SIGNED_OUT) return
            File(context.filesDir, "drafts/$folder").deleteRecursively()
        }

        /** 升级前的草稿直接放在 drafts 目录。迁到当时正在使用的账号下面，别的账号碰不到。 */
        fun migrateLooseDrafts(context: Context, accountId: String?) {
            val folder = accountId?.let(::draftFolderName) ?: return
            if (folder == SIGNED_OUT) return
            val root = File(context.filesDir, "drafts")
            if (!root.isDirectory) return
            val loose = root.listFiles { file -> file.isFile && file.extension == "json" }.orEmpty()
            if (loose.isEmpty()) return
            val destination = File(root, folder)
            destination.mkdirs()
            loose.forEach { file ->
                val target = File(destination, file.name)
                if (!target.exists() && !file.renameTo(target)) {
                    file.copyTo(target, overwrite = false)
                }
                if (target.exists()) file.delete()
            }
        }

        private fun draftFolderName(accountId: String): String {
            val cleaned = accountId.trim()
            if (cleaned.isEmpty() || cleaned.contains('/') || cleaned.contains('\\') || cleaned.contains("..")) {
                return SIGNED_OUT
            }
            return cleaned
        }

        private const val SIGNED_OUT = "_signed_out"

        /** 扩展名不是 json，草稿列表不会把它当草稿读。 */
        private const val CATALOG = ".posts.cache"
    }
}

@Serializable
data class StoredDraft(val savedAt: Long, val document: PostDocument, val key: String = "")

object ImageIntake {
    internal const val MAX_IMAGE_BYTES = 12 * 1024 * 1024

    /** 读取结果：成功返回字节；超限或读取失败给出可展示原因。 */
    sealed interface ReadResult {
        data class Ready(val bytes: ByteArray) : ReadResult
        data class Rejected(val message: String) : ReadResult
    }

    fun read(context: Context, uri: Uri): ReadResult {
        val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
            val chunks = ArrayList<ByteArray>()
            var total = 0
            var read = 0
            val chunk = ByteArray(64 * 1024)
            while (true) {
                read = stream.read(chunk)
                if (read < 0) break
                total += read
                if (total > MAX_IMAGE_BYTES) return ReadResult.Rejected("图片超过 12 MiB，请换一张较小的图片。")
                chunks.add(chunk.copyOf(read))
            }
            val out = ByteArray(total)
            var offset = 0
            for (part in chunks) {
                System.arraycopy(part, 0, out, offset, part.size)
                offset += part.size
            }
            out
        } ?: return ReadResult.Rejected("图片无法读取，请重新选择。")
        return ReadResult.Ready(bytes)
    }

    /** 解码失败时的提示。原图可能带定位信息，不能落盘或上传。 */
    internal const val UNDECODABLE_MESSAGE = "这张图片无法解码，没有插入。原图不会保存，以免定位和设备信息被带出去。"

    /** 写入结果。体积是插入前的原文件字节，和重新编码后的文件字节。 */
    data class SavedImage(
        val path: String,
        val originalBytes: Int,
        val savedBytes: Long,
        val tier: ImageCompressTier,
    ) {
        fun summary(): String =
            "${tier.label()} · ${formatBytes(originalBytes.toLong())} → ${formatBytes(savedBytes)}"
    }

    sealed interface SaveResult {
        data class Saved(val image: SavedImage) : SaveResult
        data class Rejected(val message: String) : SaveResult
    }

    /**
     * 沿用插入时的缩放和有损 WebP 编码。[tier] 只改最长边和质量。
     * 默认 [ImageCompressTier.Standard]：最长边 1920，质量 80。方向先应用，EXIF 不写回。
     * 解码失败时不写原文件。
     */
    fun save(
        context: Context,
        bytes: ByteArray,
        tier: ImageCompressTier = ImageCompressTier.Standard,
    ): SaveResult = write(File(context.filesDir, "images"), bytes, tier)

    internal fun write(
        directory: File,
        bytes: ByteArray,
        tier: ImageCompressTier = ImageCompressTier.Standard,
    ): SaveResult {
        val bitmap = decode(bytes, tier.maxEdge)
        if (bitmap == null) return SaveResult.Rejected(UNDECODABLE_MESSAGE)
        val rotated = rotate(bitmap, bytes)
        val maxSide = maxOf(rotated.width, rotated.height)
        val scale = minOf(1f, tier.maxEdge.toFloat() / maxSide.toFloat())
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                rotated,
                (rotated.width * scale).toInt().coerceAtLeast(1),
                (rotated.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            rotated
        }
        directory.mkdirs()
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(java.util.Date())
        val suffix = UUID.randomUUID().toString().take(8)
        val file = File(directory, "img-$stamp-$suffix.webp")
        val encoded = FileOutputStream(file).use { scaled.compress(Bitmap.CompressFormat.WEBP_LOSSY, tier.webpQuality, it) }
        if (scaled !== rotated) scaled.recycle()
        if (rotated !== bitmap) rotated.recycle()
        bitmap.recycle()
        if (!encoded || file.length() <= 0L) {
            file.delete()
            return SaveResult.Rejected("这张图片无法编码，没有插入。原图不会保存，以免定位和设备信息被带出去。")
        }
        return SaveResult.Saved(SavedImage(file.absolutePath, bytes.size, file.length(), tier))
    }

    private fun decode(bytes: ByteArray, maxEdge: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxEdge)
        }) ?: return@runCatching null
        if (decoded.width <= 0 || decoded.height <= 0) {
            decoded.recycle()
            return@runCatching null
        }
        decoded
    }.getOrNull()

    private fun rotate(bitmap: Bitmap, bytes: ByteArray): Bitmap {
        val orientation = runCatching {
            ExifInterface(bytes.inputStream()).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun sampleSize(width: Int, height: Int, maxEdge: Int): Int {
        var sample = 1
        while (width / sample > maxEdge || height / sample > maxEdge) sample *= 2
        return sample
    }
}

internal fun ImageCompressTier.label(): String = when (this) {
    ImageCompressTier.Clear -> "清晰"
    ImageCompressTier.Standard -> "标准"
    ImageCompressTier.Compact -> "省空间"
}

internal fun ImageCompressTier.detail(): String = "最长边 $maxEdge，WebP 质量 $webpQuality"

internal fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0)
    if (safe < 1024L) return "$safe B"
    val kib = safe / 1024.0
    if (kib < 1024.0) return String.format(Locale.US, "%.1f KiB", kib)
    return String.format(Locale.US, "%.1f MiB", kib / 1024.0)
}

@Serializable
private data class StoredCatalog(val source: String, val posts: List<PostSummary>)
