package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpTransport
import dev.mobwriter.app.core.model.Block
import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.PostDocument
import java.time.Clock

/**
 * 把待上传的新图片送到已配置的图床，并把正文地址换成 HTTPS。
 * 上传失败时抛出异常，不改原文档，调用方就不会把坏链接写进仓库。
 */
internal class ImageUploader(
    private val github: GitHubClient,
    private val settings: BlogSettings,
    private val readLocal: (String) -> ByteArray,
    private val transport: HttpTransport,
    private val clock: Clock,
) {
    /** 没选图床，或这篇没有新图片时，原样返回。配置不完整或上传失败则中断发布。 */
    fun place(document: PostDocument): PostDocument {
        val pending = document.blocks.any { it is Block.Image && !it.pendingFile.isNullOrBlank() }
        if (!pending) return document
        return when (val plan = ImageHosts.plan(settings)) {
            ImageHostPlan.Repository -> document
            is ImageHostPlan.Invalid -> throw BlogException(plan.message)
            is ImageHostPlan.Ready -> upload(document, plan.target)
        }
    }

    private fun upload(document: PostDocument, target: ImageTarget): PostDocument {
        val urls = linkedMapOf<String, String>()
        for (block in document.blocks) {
            if (block !is Block.Image) continue
            val pending = block.pendingFile?.takeIf { it.isNotBlank() } ?: continue
            urls[pending] = ImageHosts.publicUrl(target, pending)
        }
        val blocks = document.blocks.map { block ->
            if (block !is Block.Image) block
            else {
                val pending = block.pendingFile?.takeIf { it.isNotBlank() } ?: return@map block
                val name = ImageHosts.fileName(pending)
                val bytes = readLocal(pending)
                deliver(target, name, bytes)
                block.copy(src = urls.getValue(pending), pendingFile = null)
            }
        }
        return document.copy(blocks = blocks)
    }

    private fun deliver(target: ImageTarget, fileName: String, bytes: ByteArray) {
        val key = ImageHosts.objectKey(target.objectPrefix, fileName)
        when (target) {
            is ImageTarget.S3 -> putS3(target, key, fileName, bytes)
            is ImageTarget.GitHub -> putGitHub(target, key, fileName, bytes)
        }
    }

    private fun putS3(target: ImageTarget.S3, key: String, fileName: String, bytes: ByteArray) {
        val request = S3Signer.signedPut(
            endpoint = target.endpoint,
            region = target.region,
            bucket = target.bucket,
            key = key,
            bytes = bytes,
            accessKey = target.accessKey,
            secretKey = target.secretKey,
            contentType = ImageHosts.contentType(fileName),
            clock = clock,
        )
        if (target.secretKey.length >= 8 && request.url.contains(target.secretKey)) {
            throw BlogException("图床请求不能携带密钥原文。新图片仍留在文章里，正文没有改。")
        }
        val response = transport.execute(request)
        if (response.code !in 200..299) {
            throw BlogException("图片没有传到图床（${response.code}）。新图片仍留在文章里，正文没有改。")
        }
    }

    private fun putGitHub(target: ImageTarget.GitHub, key: String, fileName: String, bytes: ByteArray) {
        val client = imageGitHub(target)
        try {
            val sha = client.existingContentSha(target.owner, target.repo, key, target.branch)
            client.write(target.owner, target.repo, key, bytes, "配图：$fileName", target.branch, sha)
        } catch (error: BlogException) {
            throw BlogException(
                "图片没有传到图片仓库。${error.message.orEmpty()} 新图片仍留在文章里，正文没有改。",
                error.code,
            )
        }
    }

    /** 图片仓库令牌留空时，继续用当前登录令牌。 */
    private fun imageGitHub(target: ImageTarget.GitHub): GitHubClient {
        val token = target.token.trim()
        if (token.isEmpty()) return github
        return GitHubClient(transport, token)
    }
}
