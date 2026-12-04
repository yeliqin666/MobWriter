package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.ImageHostSettings
import dev.mobwriter.app.core.model.ImageStore
import java.net.URI

/** 发布前对图床配置的判断。未选择图床时保持博客仓库内存放。 */
sealed interface ImageHostPlan {
    data object Repository : ImageHostPlan
    data class Ready(val target: ImageTarget) : ImageHostPlan
    data class Invalid(val message: String) : ImageHostPlan
}

sealed interface ImageTarget {
    val objectPrefix: String

    data class S3(
        val endpoint: String,
        val region: String,
        val bucket: String,
        override val objectPrefix: String,
        val accessKey: String,
        val secretKey: String,
        val publicPrefix: String,
    ) : ImageTarget

    data class GitHub(
        val owner: String,
        val repo: String,
        val branch: String,
        override val objectPrefix: String,
        val publicTemplate: String,
        /** 留空表示用当前登录令牌。 */
        val token: String = "",
    ) : ImageTarget
}

/**
 * 把已经压缩好的文件名写成图床上的 HTTPS 地址。
 * 只处理这次要上传的新图片，不改写文章里已经存在的相对路径。
 */
object ImageHosts {
    private val slug = Regex("^[A-Za-z0-9._-]{1,100}$")
    private val regionName = Regex("^[A-Za-z0-9._-]{1,64}$")

    fun usesExternal(settings: BlogSettings): Boolean = settings.imageHost.store != ImageStore.Repository

    fun plan(settings: BlogSettings): ImageHostPlan = when (settings.imageHost.store) {
        ImageStore.Repository -> ImageHostPlan.Repository
        ImageStore.S3 -> s3Plan(settings.imageHost)
        ImageStore.GitHub -> githubPlan(settings.imageHost)
    }

    /** 编辑器在发布成功后回填正文地址。配置不完整时返回 null，调用方继续用仓库内路径。 */
    fun articleUrl(settings: BlogSettings, fileName: String): String? {
        val ready = plan(settings) as? ImageHostPlan.Ready ?: return null
        return runCatching { publicUrl(ready.target, fileName) }.getOrNull()
    }

    fun publicUrl(target: ImageTarget, fileName: String): String {
        val name = fileName(fileName)
        val key = objectKey(target.objectPrefix, name)
        val url = when (target) {
            is ImageTarget.S3 -> joinPublic(target.publicPrefix, key)
            is ImageTarget.GitHub -> renderTemplate(target, key, name)
        }
        requirePublic(url, target)
        return url
    }

    fun fileName(pathOrName: String): String {
        val name = pathOrName.trim().substringAfterLast('/').substringAfterLast('\\')
        if (name.isEmpty() || name == "." || name == ".." || name.contains('/') || name.contains('\\')) {
            throw BlogException("图片文件名无效。新图片仍留在文章里，正文没有改。")
        }
        return name
    }

    fun objectKey(prefix: String, fileName: String): String {
        val cleaned = prefix.trim().replace('\\', '/').trim('/')
        val parts = if (cleaned.isEmpty()) emptyList() else cleaned.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) {
            throw BlogException("对象前缀无效。新图片仍留在文章里，正文没有改。")
        }
        return if (cleaned.isEmpty()) fileName else "$cleaned/$fileName"
    }

    fun contentType(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "webp" -> "image/webp"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "avif" -> "image/avif"
        else -> "application/octet-stream"
    }

    private fun s3Plan(host: ImageHostSettings): ImageHostPlan {
        val endpoint = host.endpoint.trim()
        val region = host.region.trim()
        val bucket = host.bucket.trim()
        val accessKey = host.accessKey.trim()
        val secretKey = host.secretKey.trim()
        val publicPrefix = host.publicPrefix.trim()
        if (listOf(endpoint, region, bucket, accessKey, secretKey, publicPrefix).any { it.isEmpty() }) {
            return incomplete()
        }
        if (!httpsAddress(endpoint) || !httpsAddress(publicPrefix) || endpointHasQuery(endpoint)) {
            return badAddress()
        }
        if (bucket.contains('/') || bucket.contains(' ') || bucket.contains('\\')) {
            return ImageHostPlan.Invalid("存储桶名称无效。新图片仍留在文章里，正文没有改。")
        }
        if (!regionName.matches(region)) {
            return ImageHostPlan.Invalid("区域名称无效。新图片仍留在文章里，正文没有改。")
        }
        return ImageHostPlan.Ready(
            ImageTarget.S3(
                endpoint = endpoint.trimEnd('/'),
                region = region,
                bucket = bucket,
                objectPrefix = host.objectPrefix,
                accessKey = accessKey,
                secretKey = secretKey,
                publicPrefix = publicPrefix,
            ),
        )
    }

    private fun githubPlan(host: ImageHostSettings): ImageHostPlan {
        val owner = host.githubOwner.trim()
        val repo = host.githubRepo.trim()
        val branch = host.githubBranch.trim().ifBlank { "main" }
        val template = host.publicTemplate.trim()
        if (owner.isEmpty() || repo.isEmpty() || template.isEmpty()) return incomplete()
        if (!slug.matches(owner) || owner.contains("..") || !slug.matches(repo) || repo.contains("..")) {
            return ImageHostPlan.Invalid("图片仓库名称无效。新图片仍留在文章里，正文没有改。")
        }
        if (!slug.matches(branch) || branch.contains("..")) {
            return ImageHostPlan.Invalid("图片仓库分支无效。新图片仍留在文章里，正文没有改。")
        }
        if (!template.startsWith("https://")) return badAddress()
        return ImageHostPlan.Ready(
            ImageTarget.GitHub(
                owner = owner,
                repo = repo,
                branch = branch,
                objectPrefix = host.objectPrefix,
                publicTemplate = template,
                token = host.githubToken.trim(),
            ),
        )
    }

    private fun renderTemplate(target: ImageTarget.GitHub, key: String, file: String): String {
        val template = target.publicTemplate
        val encodedKey = encodeKey(key)
        val hadPlaceholder = listOf("{path}", "{file}", "{owner}", "{repo}", "{branch}").any { template.contains(it) }
        val rendered = template
            .replace("{path}", encodedKey)
            .replace("{file}", encodeSegment(file))
            .replace("{owner}", encodeSegment(target.owner))
            .replace("{repo}", encodeSegment(target.repo))
            .replace("{branch}", encodeSegment(target.branch))
        return if (hadPlaceholder) rendered else joinPublic(rendered, key)
    }

    private fun joinPublic(prefix: String, key: String): String {
        val base = prefix.trim()
        val encoded = encodeKey(key)
        return if (base.endsWith("/")) base + encoded else "$base/$encoded"
    }

    private fun requirePublic(url: String, target: ImageTarget) {
        if (!httpsAddress(url)) {
            throw BlogException("图床公开地址必须是不带账号的 HTTPS。新图片仍留在文章里，正文没有改。")
        }
        val leaked = when (target) {
            is ImageTarget.S3 -> leaksSecret(url, target.accessKey, target.secretKey)
            is ImageTarget.GitHub -> target.token.length >= 8 && url.contains(target.token)
        }
        if (leaked) {
            throw BlogException("公开地址不能包含密钥。新图片仍留在文章里，正文没有改。")
        }
    }

    private fun leaksSecret(url: String, accessKey: String, secretKey: String): Boolean =
        (accessKey.length >= 8 && url.contains(accessKey)) || (secretKey.length >= 8 && url.contains(secretKey))

    private fun httpsAddress(value: String): Boolean {
        val parsed = runCatching { URI(value.trim()) }.getOrNull() ?: return false
        return parsed.scheme?.lowercase() == "https" &&
            !parsed.host.isNullOrBlank() &&
            parsed.userInfo.isNullOrBlank()
    }

    private fun endpointHasQuery(endpoint: String): Boolean {
        val parsed = URI(endpoint.trim())
        return !parsed.rawQuery.isNullOrBlank() || !parsed.fragment.isNullOrBlank()
    }

    private fun incomplete() = ImageHostPlan.Invalid("图片存放还没填完整。新图片仍留在文章里，正文没有改。")

    private fun badAddress() = ImageHostPlan.Invalid("图床地址必须是不带账号的 HTTPS。新图片仍留在文章里，正文没有改。")

    internal fun encodeKey(key: String): String =
        key.split('/').filter { it.isNotEmpty() }.joinToString("/") { encodeSegment(it) }

    internal fun encodeSegment(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (byte in bytes) {
            val c = byte.toInt() and 0xff
            val unreserved = c in 'A'.code..'Z'.code ||
                c in 'a'.code..'z'.code ||
                c in '0'.code..'9'.code ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            if (unreserved) out.append(c.toChar()) else out.append("%").append("%02X".format(c))
        }
        return out.toString()
    }
}
