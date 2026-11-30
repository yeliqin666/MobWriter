package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.model.BlogSettings
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/** A personal HTTPS server can expose the site's directory over WebDAV. The
 * server's collection lock serializes writers. Write the catalog last. */
internal class DavDestination(settings: BlogSettings) : StaticDestination {
    private val base = PublishedSite.siteRoot(settings.siteUrl)
    private val auth = if (':' in settings.token) Credentials.basic(settings.token.substringBefore(':'), settings.token.substringAfter(':'))
        else "Bearer ${settings.token}"
    private val observed = mutableMapOf<String, ByteArray?>()
    private val empty = byteArrayOf().toRequestBody()

    private fun current(path: String): ByteArray? {
        val response = HostingHttp.call("GET", assetUrl(base, path), auth)
        return if (response.code == 404) null else response.checked()
    }
    override fun read(path: String): ByteArray = current(path)?.also { observed[path] = it }
        ?: throw BlogException("找不到站点文件。", 404)
    override fun exists(path: String) = (current(path).also { observed[path] = it }) != null

    override fun publish(files: Map<String, ByteArray>, message: String) {
        val lockInfo = """<?xml version="1.0"?><D:lockinfo xmlns:D="DAV:"><D:lockscope><D:exclusive/></D:lockscope><D:locktype><D:write/></D:locktype></D:lockinfo>"""
        val lock = HostingHttp.call("LOCK", base.toString(), auth, lockInfo.toRequestBody("application/xml".toMediaType()),
            mapOf("Depth" to "infinity", "Timeout" to "Second-600"))
        lock.checked()
        val token = lock.lockToken ?: throw BlogException("WebDAV 没有返回站点写锁。")
        val headers = mapOf("If" to "($token)")
        val previous = linkedMapOf<String, ByteArray?>()
        try {
            for ((path, before) in observed) {
                if (!before.contentEquals(current(path))) throw BlogException("站点刚被其他设备更新，请重新发布。")
            }
            val dirs = mutableSetOf<String>()
            for ((path, bytes) in files) {
                val parts = path.split('/')
                for (i in 1 until parts.size) {
                    val dir = parts.take(i).joinToString("/")
                    if (!dirs.add(dir)) continue
                    val made = HostingHttp.call("MKCOL", assetUrl(base, dir) + "/", auth, empty, headers)
                    if (made.code != 405) made.checked()
                }
                val old = current(path)
                if (old.contentEquals(bytes)) continue
                previous[path] = old
                HostingHttp.call("PUT", assetUrl(base, path), auth, bytes.toRequestBody(), headers).checked()
            }
        } catch (e: Exception) {
            for ((path, bytes) in previous.entries.reversed()) {
                val response = if (bytes == null) HostingHttp.call("DELETE", assetUrl(base, path), auth, headers = headers)
                    else HostingHttp.call("PUT", assetUrl(base, path), auth, bytes.toRequestBody(), headers)
                if (response.code != 404) response.checked()
            }
            throw e
        } finally {
            HostingHttp.call("UNLOCK", base.toString(), auth, headers = mapOf("Lock-Token" to token))
        }
    }
}
