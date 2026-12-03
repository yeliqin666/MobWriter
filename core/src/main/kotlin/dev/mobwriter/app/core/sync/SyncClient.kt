package dev.mobwriter.app.core.sync

import dev.mobwriter.app.core.update.AppUpdate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
data class SyncSession(
    val userId: String,
    val username: String,
    val token: String,
    val nickname: String = "",
    val avatar: String = "",
)

@Serializable
data class Profile(
    val userId: String,
    val username: String,
    val nickname: String = "",
    val avatar: String = "",
)

@Serializable
data class Manuscript(val id: String, val revision: Long, val kind: String, val title: String, val markdown: String)

@Serializable
data class DocumentChange(val id: String, val revision: Long)

@Serializable
data class ChangePage(val changes: List<DocumentChange>, val cursor: Long, val more: Boolean)

@Serializable
data class ProviderStatus(val provider: String, val available: Boolean, val linked: Boolean, val installUrl: String = "")

@Serializable
data class GitHubTokenInfo(val accessToken: String, val expiresAt: Long = 0, val installUrl: String = "")

@Serializable
data class GitHubRepository(
    val owner: String,
    val name: String,
    val defaultBranch: String = "main",
    val private: Boolean = false,
    val hasPages: Boolean = false,
    val homepage: String = "",
    val canPush: Boolean = true,
)

@Serializable
data class GitHubRepositoryList(
    val installUrl: String = "",
    val repositories: List<GitHubRepository> = emptyList(),
)

class SyncError(val status: Int, message: String) : IOException(message)
data class SaveResult(val document: Manuscript, val conflict: Boolean)

class SyncClient(address: String, private val token: String = "") {
    private val base = normalize(address)
    private val json = Json { ignoreUnknownKeys = true }
    private fun call(method: String, path: String, body: String? = null, conflictAllowed: Boolean = false): Pair<Int, String> {
        val request = Request.Builder().url("$base/v1/$path").apply {
            if (token.isNotBlank()) header("Authorization", "Bearer $token")
            method(method, body?.toRequestBody("application/json; charset=utf-8".toMediaType()))
        }.build()
        return http.newCall(request).execute().use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful && !(it.code == 409 && conflictAllowed)) {
                val detail = runCatching { json.parseToJsonElement(text).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()
                throw SyncError(it.code, detail ?: "同步服务请求失败（${it.code}）")
            }
            it.code to text
        }
    }

    fun register(username: String, password: String) {
        val body = buildJsonObject {
            put("username", username.trim())
            put("password", password)
            put("createSession", false)
        }
        call("POST", "accounts", body.toString())
    }

    fun login(username: String, password: String): SyncSession {
        val body = buildJsonObject { put("username", username.trim()); put("password", password) }
        return json.decodeFromString(call("POST", "sessions", body.toString()).second)
    }

    fun providers(): List<ProviderStatus> = json.decodeFromString(call("GET", "providers").second)
    fun githubToken(): GitHubTokenInfo = json.decodeFromString(call("GET", "providers/github/token").second)
    fun githubRepositories(): GitHubRepositoryList = json.decodeFromString(call("GET", "providers/github/repositories").second)
    fun profile(): Profile = json.decodeFromString(call("GET", "profile").second)

    fun updateProfile(nickname: String? = null, avatar: String? = null, username: String? = null): Profile {
        val body = buildJsonObject {
            if (nickname != null) put("nickname", nickname)
            if (avatar != null) put("avatar", avatar)
            if (username != null) put("username", username)
        }
        return json.decodeFromString(call("PATCH", "profile", body.toString()).second)
    }
    fun authorize(provider: String): String {
        require(provider in setOf("github", "cloudflare", "vercel"))
        val url = json.parseToJsonElement(call("POST", "providers/$provider", "{}").second).jsonObject.getValue("url").jsonPrimitive.content
        require(url.startsWith("$base/v1/oauth/start/"))
        return url
    }
    fun confirmAuthorization(receipt: String) {
        call("POST", "oauth/finish", buildJsonObject { put("receipt", receipt) }.toString())
    }
    fun disconnect(provider: String) {
        require(provider in setOf("github", "cloudflare", "vercel"))
        call("DELETE", "providers/$provider")
    }

    fun logout() { call("DELETE", "sessions/current") }
    fun changes(after: Long): ChangePage = json.decodeFromString(call("GET", "documents?after=$after").second)
    fun get(id: String): Manuscript = json.decodeFromString(call("GET", "documents/${UUID.fromString(id)}").second)
    fun put(doc: Manuscript): SaveResult {
        val body = buildJsonObject {
            put("baseRevision", doc.revision); put("kind", doc.kind); put("title", doc.title); put("markdown", doc.markdown)
        }
        val (code, text) = call("PUT", "documents/${UUID.fromString(doc.id)}", body.toString(), conflictAllowed = true)
        return SaveResult(json.decodeFromString(text), code == 409)
    }

    companion object {
        private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(45, TimeUnit.SECONDS).build()
        private val directoryHttp = http.newBuilder().followRedirects(true)
            .callTimeout(15, TimeUnit.SECONDS).build()

        fun officialAddress(owner: String, repo: String): String {
            require(AppUpdate.isRepositorySlug(owner) && AppUpdate.isRepositorySlug(repo))
            // The account directory belongs to the release that introduced the service.
            // It can be updated independently of subsequent app releases.
            val directory = "https://github.com/$owner/$repo/releases/download/v0.2.0/account-service.json"
            val request = Request.Builder().url(directory).get().build()
            return directoryHttp.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Account service unavailable")
                val source = response.body?.source() ?: throw IOException("Empty account directory")
                require(!source.request(4097)) { "Account directory too large" }
                val origin = Json.parseToJsonElement(source.readUtf8()).jsonObject.getValue("accountService").jsonPrimitive.content
                normalize(origin)
            }
        }

        fun normalize(address: String): String {
            val url = address.trim().toHttpUrl()
            require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null) { "请输入同步服务器的 HTTPS 地址。" }
            return url.toString().trimEnd('/')
        }
    }
}
