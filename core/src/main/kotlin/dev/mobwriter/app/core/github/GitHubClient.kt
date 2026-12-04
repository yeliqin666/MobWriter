package dev.mobwriter.app.core.github

import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.net.PublicUrls
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit

data class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: String?,
    /** 二进制请求体。设置后不再使用 [body] 字符串。 */
    val bodyBytes: ByteArray? = null,
    /** 未设置时按 JSON 发送。图床上传用图片的媒体类型。 */
    val contentType: String? = null,
)

data class HttpResponse(val code: Int, val bytes: ByteArray) {
    fun text(): String = bytes.toString(Charsets.UTF_8)
}

fun interface HttpTransport {
    fun execute(request: HttpRequest): HttpResponse
}

class OkHttpTransport : HttpTransport {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()

    override fun execute(request: HttpRequest): HttpResponse {
        val media = (request.contentType ?: "application/json; charset=utf-8").toMediaType()
        val body = when (request.method) {
            "GET", "HEAD" -> null
            else -> (request.bodyBytes ?: (request.body ?: "").toByteArray(Charsets.UTF_8)).toRequestBody(media)
        }
        var call = Request.Builder().url(request.url).apply {
            request.headers.forEach { (name, value) -> header(name, value) }
            method(request.method, body)
        }.build()
        var hops = 0
        while (true) {
            client.newCall(call).execute().use { response ->
                if (!response.isRedirect || hops >= 5) {
                    return HttpResponse(response.code, response.body?.bytes() ?: byteArrayOf())
                }
                val location = response.header("Location")
                    ?: return HttpResponse(response.code, response.body?.bytes() ?: byteArrayOf())
                hops++
                val next = call.url.resolve(location) ?: error("重定向地址无效")
                if (call.isHttps && !next.isHttps) error("重定向需要 HTTPS")
                if (call.header("Authorization") != null && (next.host != call.url.host || next.port != call.url.port)) {
                    error("授权请求被重定向到其他站点")
                }
                call = call.newBuilder().url(next).build()
            }
        }
    }

    /** 边下边写，供更新进度使用。重定向规则与 [execute] 相同。 */
    fun download(url: String, headers: Map<String, String>, destination: File, maxBytes: Long, onProgress: (Float) -> Unit) {
        var call = Request.Builder().url(url).apply {
            headers.forEach { (name, value) -> header(name, value) }
        }.build()
        var hops = 0
        while (true) {
            client.newCall(call).execute().use { response ->
                if (response.isRedirect && hops < 5) {
                    val location = response.header("Location") ?: error("下载被重定向但没有地址")
                    hops++
                    call = call.newBuilder().url(location).build()
                    return@use
                }
                if (response.code !in 200..299) error("下载失败（${response.code}）")
                val body = response.body ?: error("下载内容为空")
                val total = body.contentLength()
                destination.parentFile?.mkdirs()
                body.byteStream().use { input ->
                    destination.outputStream().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        var downloaded = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            downloaded += count
                            if (downloaded > maxBytes) error("安装包太大")
                            output.write(buffer, 0, count)
                            if (total > 0) onProgress((downloaded.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
                onProgress(1f)
                return
            }
        }
    }
}

data class RemoteEntry(val name: String, val path: String, val sha: String, val type: String)

class GitHubClient(
    private val transport: HttpTransport,
    token: String,
    private val refreshToken: (() -> String?)? = null,
) {
    @Volatile
    private var currentToken: String = token
    private val json = Json { ignoreUnknownKeys = true }

    fun listDirectory(owner: String, repo: String, path: String, branch: String): List<RemoteEntry> {
        val response = call("GET", contentsUrl(owner, repo, path, branch), null)
        if (response.code == 404) {
            throw BlogException("找不到目录 $path。请确认这是 Hexo 仓库，并且文章目录填写正确。", 404)
        }
        ensure(response)
        val element = json.parseToJsonElement(response.text())
        if (element !is JsonArray) throw BlogException("「$path」不是文件夹。")
        return element.map { item ->
            val obj = item.jsonObject
            RemoteEntry(
                name = obj.text("name"),
                path = obj.text("path"),
                sha = obj.text("sha"),
                type = obj.text("type"),
            )
        }
    }

    fun readText(owner: String, repo: String, path: String, branch: String): Pair<String, String> {
        val file = readObject(owner, repo, path, branch)
        return decodeText(file) to file.text("sha")
    }

    fun readBytes(owner: String, repo: String, path: String, branch: String): ByteArray {
        val meta = call("GET", contentsUrl(owner, repo, path, branch), null)
        if (meta.code == 404) throw BlogException("找不到 $path", 404)
        ensure(meta)
        val file = json.parseToJsonElement(meta.text()).jsonObject
        val inline = file["content"]?.jsonPrimitive?.contentOrNull
        if (!inline.isNullOrBlank()) return Base64.getMimeDecoder().decode(inline)
        val sha = file.text("sha")
        if (sha.isBlank()) throw BlogException("读不到这个文件。")
        val blobUrl = "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/git/blobs/${encode(sha)}"
        val raw = call("GET", blobUrl, null, accept = "application/vnd.github.raw")
        ensure(raw)
        return decodeDownloaded(owner, repo, raw.bytes)
    }

    /** 只取已有文件的 sha。没有这个文件时返回 null，不把内容读进内存。 */
    fun existingContentSha(owner: String, repo: String, path: String, branch: String): String? {
        val response = call("GET", contentsUrl(owner, repo, path, branch), null)
        if (response.code == 404) return null
        ensure(response)
        val element = json.parseToJsonElement(response.text())
        if (element !is JsonObject) return null
        return element.text("sha").ifBlank { null }
    }

    fun write(
        owner: String,
        repo: String,
        path: String,
        bytes: ByteArray,
        message: String,
        branch: String,
        sha: String?,
    ): String {
        val payload = buildJsonObject {
            put("message", message)
            put("content", Base64.getEncoder().encodeToString(bytes))
            put("branch", branch)
            if (!sha.isNullOrBlank()) put("sha", sha)
        }.toString()
        val response = call("PUT", contentsUrl(owner, repo, path, null), payload)
        if (response.code == 409 || response.code == 422) {
            throw BlogException("这篇文章刚被别处改过，请返回后重新打开再发布。", response.code)
        }
        ensure(response)
        val content = json.parseToJsonElement(response.text()).jsonObject["content"]?.jsonObject
        return content?.text("sha").orEmpty().ifBlank { sha.orEmpty() }
    }

    fun delete(owner: String, repo: String, path: String, message: String, branch: String, sha: String) {
        val payload = buildJsonObject {
            put("message", message)
            put("sha", sha)
            put("branch", branch)
        }.toString()
        val response = call("DELETE", contentsUrl(owner, repo, path, null), payload)
        if (response.code == 404) return
        ensure(response)
    }

    fun dispatch(owner: String, repo: String, workflow: String, branch: String): Int {
        val url = "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/actions/workflows/${encode(workflow)}/dispatches"
        val payload = buildJsonObject { put("ref", branch) }.toString()
        return call("POST", url, payload).code
    }

    fun branchHead(owner: String, repo: String, branch: String): String {
        val response = call("GET", "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/git/ref/heads/${encodePath(branch)}", null)
        ensure(response)
        return json.parseToJsonElement(response.text()).jsonObject.getValue("object").jsonObject.text("sha")
    }

    fun fileExists(owner: String, repo: String, path: String, branch: String): Boolean {
        val response = call("GET", contentsUrl(owner, repo, path, branch), null)
        if (response.code == 404) return false
        ensure(response)
        return true
    }

    fun commitFiles(owner: String, repo: String, branch: String, parent: String, files: Map<String, ByteArray>, message: String) {
        val base = "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/git"
        fun api(method: String, path: String, body: JsonObject? = null): JsonObject {
            val response = call(method, "$base/$path", body?.toString())
            ensure(response)
            return json.parseToJsonElement(response.text()).jsonObject
        }
        val baseTree = api("GET", "commits/$parent").getValue("tree").jsonObject.text("sha")
        val entries = buildJsonArray {
            for ((path, bytes) in files) {
                val blob = api("POST", "blobs", buildJsonObject {
                    put("encoding", "base64")
                    put("content", Base64.getEncoder().encodeToString(bytes))
                })
                add(buildJsonObject { put("path", path); put("mode", "100644"); put("type", "blob"); put("sha", blob.text("sha")) })
            }
        }
        val tree = api("POST", "trees", buildJsonObject { put("base_tree", baseTree); put("tree", entries) })
        val commit = api("POST", "commits", buildJsonObject {
            put("tree", tree.text("sha")); put("message", message); put("parents", buildJsonArray { add(parent) })
        })
        api("PATCH", "refs/heads/${encodePath(branch)}", buildJsonObject { put("sha", commit.text("sha")); put("force", false) })
    }

    fun verifyRepository(owner: String, repo: String, branch: String) {
        val url = "https://api.github.com/repos/${encode(owner)}/${encode(repo)}"
        val result = call("GET", url, null)
        ensure(result)
        val permissions = json.parseToJsonElement(result.text()).jsonObject["permissions"]?.jsonObject
        if (permissions?.text("push") == "false") throw BlogException("此账号没有这个项目的写入权限。")
        ensure(call("GET", "$url/branches/${encode(branch)}", null))
    }

    fun listBranches(owner: String, repo: String): List<String> {
        val response = call("GET", "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/branches?per_page=20", null)
        ensure(response)
        val element = json.parseToJsonElement(response.text())
        if (element !is JsonArray) return emptyList()
        return element.mapNotNull { it.jsonObject.text("name").takeIf(String::isNotBlank) }
    }

    fun listTreePaths(owner: String, repo: String, branch: String): List<RemoteEntry>? {
        val url = "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/git/trees/${encodePath(branch)}?recursive=1"
        val response = call("GET", url, null)
        if (response.code !in 200..299) return null
        val root = runCatching { json.parseToJsonElement(response.text()).jsonObject }.getOrNull() ?: return null
        if (root["truncated"]?.jsonPrimitive?.contentOrNull == "true") return null
        val tree = root["tree"] as? JsonArray ?: return null
        return tree.mapNotNull { item ->
            val obj = item.jsonObject
            if (obj.text("type") != "blob") return@mapNotNull null
            val path = obj.text("path")
            if (path.isBlank()) return@mapNotNull null
            RemoteEntry(
                name = path.substringAfterLast('/'),
                path = path,
                sha = obj.text("sha"),
                type = "file",
            )
        }
    }

    fun readPublicFile(url: String): ByteArray {
        require(java.net.URI(url).scheme == "https")
        val result = transport.execute(HttpRequest("GET", url, mapOf("User-Agent" to "MobWriter", "Cache-Control" to "no-cache"), null))
        if (result.code !in 200..299) throw BlogException("读不到博客页面（${result.code}）。请确认网址及博客插件。", result.code)
        return result.bytes
    }

    /** 读取公开网页或订阅源。明文 HTTP 只允许本机；其他 http 在发出请求前拒绝。 */
    fun readPublicText(url: String): String {
        PublicUrls.requireFetchable(url)
        val result = transport.execute(
            HttpRequest(
                method = "GET",
                url = url,
                headers = mapOf(
                    "User-Agent" to "MobWriter",
                    "Accept" to "text/html,application/xhtml+xml,application/xml,text/xml,application/json;q=0.9,*/*;q=0.8",
                    "Cache-Control" to "no-cache",
                ),
                body = null,
            ),
        )
        if (result.code !in 200..299) throw BlogException("无法打开页面（${result.code}）。", result.code)
        return result.text()
    }

    /** 拉取站点上的图片。不附带 GitHub 令牌。 */
    fun readPublicBytes(url: String): ByteArray {
        PublicUrls.requireFetchable(url, "图片需使用 HTTPS。明文 HTTP 无法加载。")
        val response = transport.execute(
            HttpRequest(
                method = "GET",
                url = url,
                headers = mapOf(
                    "Accept" to "image/*,*/*",
                    "User-Agent" to "MobWriter",
                ),
                body = null,
            ),
        )
        if (response.code !in 200..299 || response.bytes.isEmpty()) {
            throw BlogException("头像加载失败", response.code)
        }
        return response.bytes
    }

    private fun readObject(owner: String, repo: String, path: String, branch: String): JsonObject {
        val response = call("GET", contentsUrl(owner, repo, path, branch), null)
        if (response.code == 404) throw BlogException("找不到 $path", 404)
        ensure(response)
        val element = json.parseToJsonElement(response.text())
        if (element !is JsonObject) throw BlogException("$path 不是文件")
        return element
    }

    private fun decodeDownloaded(owner: String, repo: String, bytes: ByteArray): ByteArray {
        if (bytes.isEmpty() || bytes[0] != '{'.code.toByte()) return bytes
        val file = json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
        val inline = file["content"]?.jsonPrimitive?.contentOrNull
        if (!inline.isNullOrBlank()) return Base64.getMimeDecoder().decode(inline)
        val sha = file.text("sha")
        if (sha.isBlank()) throw BlogException("读不到这个文件。")
        val blobUrl = "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/git/blobs/${encode(sha)}"
        val raw = call("GET", blobUrl, null, accept = "application/vnd.github.raw")
        ensure(raw)
        if (raw.bytes.isNotEmpty() && raw.bytes[0] == '{'.code.toByte()) {
            val nested = json.parseToJsonElement(raw.text()).jsonObject["content"]?.jsonPrimitive?.contentOrNull
            if (!nested.isNullOrBlank()) return Base64.getMimeDecoder().decode(nested)
        }
        return raw.bytes
    }

    private fun call(
        method: String,
        url: String,
        body: String?,
        accept: String = "application/vnd.github+json",
    ): HttpResponse {
        if (currentToken.isBlank() && refreshToken != null) {
            refreshToken.invoke()?.takeIf(String::isNotBlank)?.let { currentToken = it }
        }
        if (currentToken.isBlank()) throw BlogException("还没有填写 GitHub 令牌。")
        fun executeWith(tok: String): HttpResponse = transport.execute(
            HttpRequest(
                method = method,
                url = url,
                headers = mapOf(
                    "Authorization" to "Bearer $tok",
                    "Accept" to accept,
                    "X-GitHub-Api-Version" to "2022-11-28",
                    "User-Agent" to "MobWriter",
                ),
                body = body,
            ),
        )
        val first = executeWith(currentToken)
        if (first.code == 401 && refreshToken != null) {
            val fresh = refreshToken.invoke()?.takeIf(String::isNotBlank)
            if (fresh != null && fresh != currentToken) {
                currentToken = fresh
                return executeWith(fresh)
            }
        }
        return first
    }

    private fun ensure(response: HttpResponse) {
        if (response.code in 200..299) return
        val message = runCatching {
            json.parseToJsonElement(response.text()).jsonObject["message"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        val text = when (response.code) {
            401 -> "令牌无效或已过期。"
            403 -> message ?: "没有权限写入这个仓库。令牌需要内容读写，自动构建还需要 Actions 权限。"
            404 -> message ?: "找不到仓库或文件。"
            else -> message ?: "GitHub 请求失败（${response.code}）。"
        }
        throw BlogException(text, response.code)
    }

    private fun decodeText(file: JsonObject): String {
        val encoded = file["content"]?.jsonPrimitive?.contentOrNull
            ?: throw BlogException("这篇文件太大，手机端暂时打不开。")
        return String(Base64.getMimeDecoder().decode(encoded), Charsets.UTF_8)
    }

    private fun JsonObject.text(name: String): String =
        this[name]?.jsonPrimitive?.contentOrNull.orEmpty()

    companion object {
        fun encodePath(path: String): String =
            path.trim().trim('/').split('/').filter { it.isNotEmpty() }.joinToString("/") { encode(it) }

        fun encode(value: String): String =
            URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

        fun contentsUrl(owner: String, repo: String, path: String, branch: String?): String {
            val encoded = encodePath(path)
            val base = if (encoded.isEmpty()) {
                "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/contents"
            } else {
                "https://api.github.com/repos/${encode(owner)}/${encode(repo)}/contents/$encoded"
            }
            return if (branch.isNullOrBlank()) base else "$base?ref=${encode(branch)}"
        }
    }
}
