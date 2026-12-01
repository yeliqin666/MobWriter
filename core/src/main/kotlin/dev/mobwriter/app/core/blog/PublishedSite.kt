package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.markdown.parseBlocks
import dev.mobwriter.app.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.net.URI

@Serializable
data class PublishedPost(
    val path: String,
    val url: String,
    val sha: String,
    val title: String,
    val date: String = "",
    val tags: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val series: String? = null,
    val seriesIndex: Int? = null,
    val previous: List<String> = emptyList(),
    val file: String = "",
    val revision: Long = 1,
    val markdown: Boolean = false,
    val assets: List<String> = emptyList(),
) {
    fun summary() = PostSummary(path, sha, title, date, tags, categories, series, seriesIndex)
}

@Serializable
data class PublishedSite(
    val version: Int,
    val repository: String = "",
    val branch: String,
    val postsPath: String,
    val engine: SiteEngine,
    val posts: List<PublishedPost>,
    val outputDirectory: String? = null,
    val publishMarkdown: Boolean = false,
    val hosting: HostingTarget? = null,
) {
    fun settings(url: String, token: String): BlogSettings = BlogSettings(
        hosting = hosting, outputDirectory = outputDirectory, siteUrl = siteRoot(url).toString(), owner = repository.substringBefore('/'), repo = repository.substringAfter('/'),
        branch = branch, postsPath = postsPath, engine = engine, token = token, autoBuild = false,
        imageMode = if (engine == SiteEngine.Astro) ImageMode.Assets else ImageMode.PostFolder,
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun siteRoot(url: String): URI {
            val base = URI(url.trim().trimEnd('/') + "/").normalize()
            require(base.scheme == "https" && base.host != null && base.userInfo == null &&
                base.rawQuery == null && base.rawFragment == null) { "请输入博客的 HTTPS 网址，可以带子目录。" }
            return base
        }

        fun read(url: String, fetch: (String) -> ByteArray): PublishedSite {
            val root = siteRoot(url)
            val site = json.decodeFromString<PublishedSite>(fetch(root.resolve("mobwriter/site.json").toString()).decodeToString())
            require(site.version == 1) { "请更新 MobWriter 以读取这个博客。" }
            if (site.hosting == null) require(site.repository.matches(Regex("""[\w.-]+/[\w.-]+""")) &&
                site.repository.split('/').none { it in listOf(".", "..") } && site.branch.isNotBlank()) { "博客的发布位置无效。" }
            site.hosting?.let { target ->
                require(site.outputDirectory != null && target.provider in setOf("vercel", "cloudflare", "webdav"))
                require(target.provider == "webdav" || target.project.matches(Regex("[A-Za-z0-9_.-]+")))
                require(target.account.matches(Regex("[A-Za-z0-9_-]*")))
                require(target.provider != "cloudflare" || target.account.isNotBlank())
            }
            require(site.outputDirectory.isNullOrEmpty() || safePath(site.outputDirectory))
            require(safePath(site.postsPath) && site.posts.all {
                safePath(it.path) && it.path.startsWith(site.postsPath + "/") && it.path.endsWith(".md") &&
                    it.sha.matches(Regex("[a-f0-9]{40}")) && articleUrl(root, it.url) != null &&
                    (site.outputDirectory == null || safeOutput(it.file))
            } && site.posts.distinctBy { it.path }.size == site.posts.size) { "博客的文章目录无效。" }
            return site
        }

        fun safeOutput(path: String): Boolean = safePath(path) && path.endsWith(".html") &&
            path.split('/').none { it.startsWith('.') } && !path.startsWith("mobwriter/") && path != "index.html"

        internal fun safePath(path: String) = path.split('/').all {
            it.isNotBlank() && it !in listOf(".", "..") && it.none { c -> c.isISOControl() || c == '\\' }
        }

        fun articleUrl(root: URI, path: String): URI? {
            val target = root.resolve(path).normalize()
            return target.takeIf { it.scheme == root.scheme && it.rawAuthority == root.rawAuthority &&
                it.path.startsWith(root.path) && it.userInfo == null }
        }
    }
}

/** Convert the published article without executing theme scripts. */
internal object ArticleHtml {
    private val bodySelectors = listOf(
        "[data-mobwriter-body]",
        "[itemprop=articleBody]",
        ".post-content",
        ".article-entry",
        ".post-body",
        ".article-content",
        ".markdown-body",
        ".entry-content",
        ".prose",
        "article",
        "main",
    )

    fun findBody(page: org.jsoup.nodes.Document): Element? =
        bodySelectors.firstNotNullOfOrNull { page.selectFirst(it) }

    fun blocks(html: String, url: String): List<Block> {
        val page = Jsoup.parse(html, url)
        val body = findBody(page)
            ?: throw BlogException("没有找到文章正文。请在主题的正文容器上加 data-mobwriter-body。")
        body.select("script, style, nav, header, footer, button, .headerlink, [aria-hidden=true]:not(svg)").remove()
        return parseBlocks(body.childNodes().joinToString("") { markdown(it) }.trim())
    }

    private fun markdown(node: Node): String {
        if (node is TextNode) return node.text()
        if (node !is Element) return ""
        val tag = node.normalName()
        fun children() = node.childNodes().joinToString("") { markdown(it) }
        fun block(value: String) = "\n\n${value.trim()}\n\n"
        if (tag == "figure" && node.hasClass("highlight")) {
            val lang = node.classNames().firstOrNull { it !in setOf("highlight", "plain", "plaintext") }.orEmpty()
            val lines = node.select("td.code .line")
            val source = if (lines.isNotEmpty()) {
                lines.joinToString("\n") { it.wholeText() }
            } else {
                (node.selectFirst("td.code pre") ?: node.selectFirst("td.code") ?: node).wholeText().trim('\n', '\r')
            }
            val fence = "`".repeat(maxOf(3, (Regex("`+").findAll(source).maxOfOrNull { it.value.length } ?: 0) + 1))
            return block("$fence$lang\n$source\n$fence")
        }
        if (node.hasClass("katex-display")) {
            val tex = node.selectFirst("annotation[encoding=application/x-tex]")?.wholeText()?.trim()
            if (!tex.isNullOrBlank()) return block("$$\n$tex\n$$")
        }
        if (node.hasClass("katex")) {
            val tex = node.selectFirst("annotation[encoding=application/x-tex]")?.wholeText()?.trim()
            if (!tex.isNullOrBlank()) return "$$tex$"
        }
        val code = node.children().singleOrNull { it.normalName() == "code" }
        if (tag == "pre" || node.hasClass("mermaid")) {
            val classes = node.classNames() + code?.classNames().orEmpty()
            val dataLang = node.attr("data-language").ifBlank { code?.attr("data-language").orEmpty() }
            val lang = if (classes.any { it == "mermaid" || it == "language-mermaid" }) "mermaid"
                else dataLang.ifBlank {
                    classes.firstOrNull { it.startsWith("language-") }?.removePrefix("language-").orEmpty()
                }
            val source = (code ?: node).wholeText().trim('\n', '\r')
            val fence = "`".repeat(maxOf(3, (Regex("`+").findAll(source).maxOfOrNull { it.value.length } ?: 0) + 1))
            return block("$fence$lang\n$source\n$fence")
        }
        return when (tag) {
            "h1", "h2", "h3", "h4", "h5", "h6" -> block("#".repeat(tag.last().digitToInt()) + " " + children().trim())
            "p", "div", "section", "figure", "figcaption" -> block(children())
            "br" -> "  \n"
            "hr" -> block("---")
            "em", "i" -> "*${children()}*"
            "strong", "b" -> "**${children()}**"
            "s", "del" -> "~~${children()}~~"
            "u", "sup", "sub", "mark" -> "<$tag>${children()}</$tag>"
            "blockquote" -> block(children().trim().lines().joinToString("\n") { "> $it" })
            "ul", "ol" -> block(node.children().filter { it.normalName() == "li" }.mapIndexed { idx, li ->
                (if (tag == "ol") "${idx + 1}. " else "- ") + markdown(li).trim().replace("\n", "\n  ")
            }.joinToString("\n"))
            "a" -> node.absUrl("href").takeIf(::webLink)?.let { "[${children()}]($it)" } ?: children()
            "img" -> (node.absUrl("data-src").ifBlank { node.absUrl("src") }).takeIf(::webLink)?.let {
                "![${node.attr("alt")}]($it)"
            }.orEmpty()
            "code" -> "`${node.wholeText()}`"
            "table" -> {
                val rows = node.select("tr").map { row -> row.children().map { markdown(it).trim().replace("|", "\\|") } }
                if (rows.isEmpty()) "" else block((listOf(rows.first(), rows.first().map { "---" }) + rows.drop(1))
                    .joinToString("\n") { it.joinToString(" | ", "| ", " |") })
            }
            else -> children()
        }
    }
    private fun webLink(url: String) = url.startsWith("https://") || url.startsWith("http://")
}
