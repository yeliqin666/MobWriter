package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.model.BlogSettings
import io.github.rctcwyvrn.blake3.Blake3
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.net.URLConnection
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

internal interface StaticDestination {
    fun read(path: String): ByteArray
    fun exists(path: String): Boolean
    fun publish(files: Map<String, ByteArray>, message: String)
}

internal fun staticDestination(settings: BlogSettings, github: GitHubClient): StaticDestination {
    if (settings.hosting?.provider == "webdav") return DavDestination(settings)
    if (settings.hosting != null) return CloudDestination(settings)
    val head = github.branchHead(settings.owner, settings.repo, settings.branch)
    fun full(path: String) = listOfNotNull(settings.outputDirectory?.takeIf(String::isNotEmpty), path).joinToString("/")
    return object : StaticDestination {
        override fun read(path: String) = github.readBytes(settings.owner, settings.repo, full(path), head)
        override fun exists(path: String) = github.fileExists(settings.owner, settings.repo, full(path), head)
        override fun publish(files: Map<String, ByteArray>, message: String) =
            github.commitFiles(settings.owner, settings.repo, settings.branch, head, files.mapKeys { full(it.key) }, message)
    }
}

fun verifyHosting(settings: BlogSettings, github: GitHubClient) {
    if (settings.hosting == null) github.verifyRepository(settings.owner, settings.repo, settings.branch)
    else {
        val source = staticDestination(settings, github)
        val site = PublishedSite.read(settings.siteUrl) { source.read("mobwriter/site.json") }
        require(site.hosting == settings.hosting && site.outputDirectory == settings.outputDirectory) { "发布项目与博客网址不匹配。" }
    }
}

internal fun assetUrl(base: URI, path: String): String {
    require(PublishedSite.safePath(path))
    return base.resolve(URI(null, null, "./$path", null)).toASCIIString()
}

internal data class HostingResponse(val code: Int, val bytes: ByteArray, val lockToken: String?) {
    fun checked(): ByteArray {
        if (code !in 200..299) throw BlogException("托管平台请求失败（$code）。", code)
        return bytes
    }
}

internal object HostingHttp {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(90, TimeUnit.SECONDS).build()
    val jsonType = "application/json".toMediaType()

    fun call(method: String, url: String, authorization: String? = null, body: RequestBody? = null,
             headers: Map<String, String> = emptyMap()): HostingResponse {
        val request = Request.Builder().url(url).method(method, body).apply {
            if (authorization != null) header("Authorization", authorization)
            header("Cache-Control", "no-cache")
            headers.forEach { (k,v) -> header(k, v) }
        }.build()
        client.newCall(request).execute().use { response ->
            return HostingResponse(response.code, response.body?.bytes() ?: byteArrayOf(), response.header("Lock-Token"))
        }
    }
}

@Serializable
internal data class DeployAsset(val size: Int, val sha: String, val cf: String) {
    companion object {
        fun of(name: String, bytes: ByteArray): DeployAsset {
            val hash = Blake3.newInstance()
            hash.update(Base64.getEncoder().encode(bytes))
            hash.update(name.substringAfterLast('/').substringAfterLast('.', "").encodeToByteArray())
            return DeployAsset(bytes.size, MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }, hash.hexdigest(16))
        }
    }
}

/** Only enabled for a dedicated, fully static Pages/Vercel project. The plugin
 * inventories the complete output. Read unchanged bytes from the pinned production
 * deployment, never from mutable site aliases or other user-supplied hosts. */
internal class CloudDestination(private val settings: BlogSettings) : StaticDestination {
    private val target = requireNotNull(settings.hosting)
    private val cloudflare = target.provider == "cloudflare"
    private val bearer = "Bearer ${settings.token}"
    private val cfBase = "https://api.cloudflare.com/client/v4"
    private val projectEndpoint = if (cloudflare) "$cfBase/accounts/${target.account}/pages/projects/${target.project}"
        else "https://api.vercel.com/v9/projects/${target.project}"
    private val teamQuery = if (!cloudflare && target.account.isNotEmpty()) "?teamId=${target.account}" else ""
    private val deployed = production()
    private val deploymentUrl: URI
    private val inventoryPath = "mobwriter/files.json"
    private val catalogBytes by lazy { download(inventoryPath) }
    private val inventory by lazy {
        Json.decodeFromString<Map<String, DeployAsset>>(catalogBytes.decodeToString()).also { assets ->
            require("index.html" in assets && "mobwriter/site.json" in assets && assets.keys.all(PublishedSite::safePath)) {
                "站点未提供完整的静态文件清单。"
            }
        }
    }

    init {
        require(cloudflare || target.provider == "vercel")
        val host = deployed.second.removePrefix("https://").trimEnd('/')
        require(host.matches(Regex("[A-Za-z0-9.-]+")) && host.endsWith(if (cloudflare) ".pages.dev" else ".vercel.app"))
        deploymentUrl = URI("https://$host/" + settings.outputDirectory.orEmpty().trim('/').let { if (it.isEmpty()) "" else "$it/" })
    }

    private fun api(method: String, url: String, body: RequestBody? = null, auth: String = bearer): JsonObject =
        Json.parseToJsonElement(HostingHttp.call(method, url, auth, body).checked().decodeToString()).jsonObject

    private fun production(): Pair<String, String> {
        val project = api("GET", projectEndpoint + teamQuery)
        val live = if (cloudflare) {
            val info = project.getValue("result").jsonObject
            require(info.getValue("production_branch").jsonPrimitive.content == settings.branch) { "绑定的分支不是当前生产分支。" }
            info.getValue("canonical_deployment").jsonObject
        } else project.getValue("targets").jsonObject.getValue("production").jsonObject
        return live.getValue("id").jsonPrimitive.content to live.getValue("url").jsonPrimitive.content
    }

    private fun download(path: String): ByteArray = HostingHttp.call("GET", assetUrl(deploymentUrl, path)).checked()
    override fun read(path: String): ByteArray = download(path)
    override fun exists(path: String) = inventory.containsKey(path)

    override fun publish(files: Map<String, ByteArray>, message: String) {
        val assets = inventory.toMutableMap()
        files.forEach { (name, data) -> assets[name] = DeployAsset.of(name, data) }
        val catalog = Json.encodeToString(assets).encodeToByteArray()
        assets[inventoryPath] = DeployAsset.of(inventoryPath, catalog)
        fun bytes(path: String): ByteArray {
            val data = if (path == inventoryPath) catalog else files[path] ?: download(path)
            require(DeployAsset.of(path, data) == assets.getValue(path)) { "站点文件与部署清单不一致，请重新构建。" }
            return data
        }
        fun recheck() {
            if (production().first != deployed.first) throw BlogException("另一台设备刚完成部署，请重新发布。")
        }
        recheck()
        if (cloudflare) publishPages(assets, ::bytes, ::recheck, message) else publishVercel(assets, ::bytes, ::recheck)
    }

    private fun destination(path: String) =
        listOfNotNull(settings.outputDirectory?.takeIf(String::isNotEmpty), path).joinToString("/")

    private fun publishVercel(assets: Map<String, DeployAsset>, bytes: (String) -> ByteArray, recheck: () -> Unit) {
        val payload = buildJsonObject {
            put("name", target.project); put("project", target.project); put("target", "production")
            put("projectSettings", buildJsonObject { put("framework", JsonNull); put("buildCommand", ""); put("installCommand", ""); put("outputDirectory", ".") })
            put("files", buildJsonArray {
                assets.forEach { (path, asset) -> add(buildJsonObject { put("file", destination(path)); put("sha", asset.sha); put("size", asset.size) }) }
            })
        }
        val create = "https://api.vercel.com/v13/deployments$teamQuery"
        fun deploy() = HostingHttp.call("POST", create, bearer, payload.toString().toRequestBody(HostingHttp.jsonType))
        val initial = deploy()
        if (initial.code in 200..299) return
        val error = runCatching { Json.parseToJsonElement(initial.bytes.decodeToString()).jsonObject["error"]?.jsonObject }.getOrNull()
        if (error?.get("code")?.jsonPrimitive?.content != "missing_files") initial.checked()
        val needed = error?.get("missing")?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
        require(needed.isNotEmpty()) { "托管平台未返回缺失文件列表。" }
        for ((path, asset) in assets.entries.distinctBy { it.value.sha }) {
            if (asset.sha !in needed) continue
            HostingHttp.call("POST", "https://api.vercel.com/v2/files$teamQuery", bearer,
                bytes(path).toRequestBody("application/octet-stream".toMediaType()), mapOf("x-vercel-digest" to asset.sha)).checked()
        }
        recheck()
        deploy().checked()
    }

    private fun publishPages(assets: Map<String, DeployAsset>, bytes: (String) -> ByteArray, recheck: () -> Unit, message: String) {
        val jwt = api("GET", "$projectEndpoint/upload-token").getValue("result").jsonObject.getValue("jwt").jsonPrimitive.content
        fun assetCall(path: String, json: JsonElement) = api("POST", "$cfBase/pages/assets/$path",
            json.toString().toRequestBody(HostingHttp.jsonType), "Bearer $jwt")
        val hashes = buildJsonObject { put("hashes", buildJsonArray { assets.values.map { it.cf }.distinct().forEach { add(it) } }) }
        val missing = assetCall("check-missing", hashes).getValue("result").jsonArray.map { it.jsonPrimitive.content }.toSet()
        for ((path, asset) in assets.entries.distinctBy { it.value.cf }) {
            if (asset.cf !in missing) continue
            val mime = when (path.substringAfterLast('.')) {
                "js", "mjs" -> "text/javascript"; "css" -> "text/css"; "webp" -> "image/webp"
                else -> URLConnection.guessContentTypeFromName(path) ?: "application/octet-stream"
            }
            assetCall("upload", buildJsonArray { add(buildJsonObject {
                put("key", asset.cf); put("value", Base64.getEncoder().encodeToString(bytes(path))); put("base64", true)
                put("metadata", buildJsonObject { put("contentType", mime) })
            }) })
        }
        assetCall("upsert-hashes", hashes)
        recheck()
        val manifest = buildJsonObject { assets.forEach { (path, asset) -> put("/" + destination(path), asset.cf) } }
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("manifest", manifest.toString()).addFormDataPart("branch", settings.branch)
            .addFormDataPart("commit_message", message).build()
        api("POST", "$projectEndpoint/deployments", form)
    }
}
