package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.github.HttpRequest
import dev.mobwriter.app.core.model.BlogException
import java.net.URI
import java.time.Clock
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 按用户填写的接口地址做路径风格的 S3 兼容 PUT。
 * 签名范围里只有这次请求的地址、区域和密钥，不写死任何服务商。
 */
internal object S3Signer {
    private val amzDate = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    private val day = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC)

    fun signedPut(
        endpoint: String,
        region: String,
        bucket: String,
        key: String,
        bytes: ByteArray,
        accessKey: String,
        secretKey: String,
        contentType: String,
        clock: Clock,
    ): HttpRequest {
        val base = runCatching { URI(endpoint.trim()) }.getOrElse {
            throw BlogException("图床接口地址无效。新图片仍留在文章里，正文没有改。")
        }
        if (base.scheme?.lowercase() != "https" || base.host.isNullOrBlank() || !base.userInfo.isNullOrBlank() ||
            !base.rawQuery.isNullOrBlank() || !base.fragment.isNullOrBlank()
        ) {
            throw BlogException("图床接口地址必须是不带账号的 HTTPS。新图片仍留在文章里，正文没有改。")
        }
        val prefix = base.path.trim('/')
        val segments = buildList {
            if (prefix.isNotEmpty()) addAll(prefix.split('/').filter { it.isNotEmpty() })
            add(bucket)
            addAll(key.split('/').filter { it.isNotEmpty() })
        }
        val canonicalUri = "/" + segments.joinToString("/") { ImageHosts.encodeSegment(it) }
        val portPart = if (base.port == -1) "" else ":${base.port}"
        val hostName = base.host.lowercase()
        val url = "https://$hostName$portPart$canonicalUri"
        val host = if (base.port == -1 || base.port == 443) hostName else "$hostName:${base.port}"
        val now = clock.instant()
        val stamp = amzDate.format(now)
        val date = day.format(now)
        val payloadHash = sha256Hex(bytes)
        val canonicalHeaders = listOf(
            "content-type" to contentType.trim(),
            "host" to host,
            "x-amz-content-sha256" to payloadHash,
            "x-amz-date" to stamp,
        ).sortedBy { it.first }
        val headerBlock = canonicalHeaders.joinToString("") { (name, value) -> "$name:${value.trim()}\n" }
        val signed = canonicalHeaders.joinToString(";") { it.first }
        val canonical = buildString {
            append("PUT\n")
            append(canonicalUri).append('\n')
            append('\n')
            append(headerBlock).append('\n')
            append(signed).append('\n')
            append(payloadHash)
        }
        val scope = "$date/$region/s3/aws4_request"
        val toSign = "AWS4-HMAC-SHA256\n$stamp\n$scope\n${sha256Hex(canonical.toByteArray(Charsets.UTF_8))}"
        val signature = hmac(
            hmac(hmac(hmac(("AWS4$secretKey").toByteArray(Charsets.UTF_8), date), region), "s3"),
            "aws4_request",
        ).let { signingKey -> hex(hmac(signingKey, toSign)) }
        val authorization = "AWS4-HMAC-SHA256 Credential=$accessKey/$scope, SignedHeaders=$signed, Signature=$signature"
        return HttpRequest(
            method = "PUT",
            url = url,
            headers = mapOf(
                "Authorization" to authorization,
                "x-amz-date" to stamp,
                "x-amz-content-sha256" to payloadHash,
                "Host" to host,
            ),
            body = null,
            bodyBytes = bytes,
            contentType = contentType,
        )
    }

    internal fun sha256Hex(bytes: ByteArray): String =
        hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun hmac(key: ByteArray, data: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8))
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
