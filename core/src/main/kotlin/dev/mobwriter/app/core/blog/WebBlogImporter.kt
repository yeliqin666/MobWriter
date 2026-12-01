package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.markdown.PostCodec
import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.model.PostDocument
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.net.URI

data class WebArticleItem(
    val url: String,
    val title: String,
    val date: String = "",
    val tags: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val inlineHtml: String = "",
)

data class WebDiscovery(
    val siteUrl: String,
    val sourceLabel: String,
    val singleArticle: Boolean,
    val articles: List<WebArticleItem>,
)

data class ImportedMarkdown(
    val title: String,
    val date: String,
    val markdown: String,
    val sourceUrl: String,
)

object WebBlogImporter {
    private val json = Json { ignoreUnknownKeys = true }
    private val feedPaths = listOf("atom.xml", "rss.xml", "rss2.xml", "feed.xml", "index.xml")
    private val sitemapPaths = listOf("sitemap-index.xml", "sitemap.xml", "sitemap-0.xml", "baidusitemap.xml")
    private val nonArticleSegments = setOf(
        "tags", "tag", "categories", "category", "archives", "archive",
        "page", "pages", "about", "friends", "links", "search", "rss", "feed",
    )
    private val blogRootSegments = setOf("blog", "blogs", "posts", "post", "articles", "notes")
    private val isoDateRegex = Regex("""^(\d{4}-\d{2}-\d{2})(?:[T ](\d{2}:\d{2}:\d{2}))?.*$""")

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) throw BlogException("请输入博客或文章网址。")
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val uri = runCatching { URI(withScheme).normalize() }.getOrElse {
            throw BlogException("网址格式无效，请检查后重试。")
        }
        val scheme = uri.scheme?.lowercase()
        if ((scheme != "https" && scheme != "http") || uri.host.isNullOrBlank() || uri.userInfo != null) {
            throw BlogException("请输入有效的 http 或 https 博客网址。")
        }
        val path = uri.path.orEmpty().ifEmpty { "/" }
        return URI(scheme, null, uri.host, uri.port, path, uri.query, null).toString()
    }

    fun discover(inputUrl: String, fetch: (String) -> String): WebDiscovery {
        val normalized = normalizeUrl(inputUrl)
        val inputUri = URI(normalized)
        val siteRootUri = URI(inputUri.scheme, null, inputUri.host, inputUri.port, "/", null, null)
        val siteRoot = siteRootUri.toString()

        val pageHtml = fetch(normalized)
        val doc = Jsoup.parse(pageHtml, normalized)
        if (looksLikeSingleArticle(inputUri, doc)) {
            val item = WebArticleItem(
                url = normalized,
                title = extractTitle(doc, normalized),
                date = extractDate(doc),
                tags = extractTags(doc),
                inlineHtml = ArticleHtml.findBody(doc)?.html().orEmpty(),
            )
            return WebDiscovery(
                siteUrl = siteRoot,
                sourceLabel = "当前文章页",
                singleArticle = true,
                articles = listOf(item),
            )
        }

        val baseCandidates = buildList {
            val rawPath = inputUri.path.orEmpty()
            if (rawPath.isNotEmpty() && rawPath != "/" && !rawPath.endsWith(".html", ignoreCase = true)) {
                val withSlash = rawPath.trimEnd('/') + "/"
                add(URI(inputUri.scheme, null, inputUri.host, inputUri.port, withSlash, null, null))
            }
            add(siteRootUri)
        }.distinct()
        val displayBase = baseCandidates.first().toString()

        for (baseUri in baseCandidates) {
            discoverFromSiteJson(baseUri, fetch)?.let { posts ->
                if (posts.isNotEmpty()) {
                    return WebDiscovery(baseUri.toString(), "MobWriter 站点清单", false, posts.take(80))
                }
            }
        }

        val feedUrls = baseCandidates.flatMap { discoverFeedUrls(doc, it) }.distinct()
        for (feedUrl in feedUrls) {
            val xml = runCatching { fetch(feedUrl) }.getOrNull() ?: continue
            val items = parseFeed(xml, baseCandidates.first())
            if (items.isNotEmpty()) {
                return WebDiscovery(displayBase, "RSS / Atom 订阅源", false, items.take(80))
            }
        }

        for (baseUri in baseCandidates) {
            val sitemapItems = discoverFromSitemaps(baseUri, fetch)
            if (sitemapItems.isNotEmpty()) {
                return WebDiscovery(baseUri.toString(), "站点地图 (Sitemap)", false, sitemapItems.take(80))
            }
        }

        val homeLinks = extractHomepageArticles(doc, baseCandidates.first())
        if (homeLinks.isNotEmpty()) {
            return WebDiscovery(displayBase, "博客首页链接", false, homeLinks.take(80))
        }

        throw BlogException("没有在当前网址发现可导入的文章，可以试着直接粘贴某篇文章的链接。")
    }

    fun importArticle(item: WebArticleItem, fetch: (String) -> String): ImportedMarkdown {
        val fetchedDoc = runCatching { Jsoup.parse(fetch(item.url), item.url) }.getOrNull()
        val fetchedBody = fetchedDoc?.let { ArticleHtml.findBody(it) }
        val (doc, htmlForBlocks) = when {
            fetchedDoc != null && fetchedBody != null -> fetchedDoc to fetchedDoc.outerHtml()
            item.inlineHtml.isNotBlank() -> {
                val wrapped = "<article data-mobwriter-body>${item.inlineHtml}</article>"
                Jsoup.parse(wrapped, item.url) to wrapped
            }
            fetchedDoc != null -> fetchedDoc to fetchedDoc.outerHtml()
            else -> throw BlogException("无法读取文章内容：${item.url}")
        }

        val title = item.title.takeIf { it.isNotBlank() && !it.startsWith("http") }
            ?: extractTitle(doc, item.url)
        val date = item.date.ifBlank { extractDate(doc) }
        val tags = item.tags.ifEmpty { extractTags(doc) }
        val blocks = ArticleHtml.blocks(htmlForBlocks, item.url)
        val document = PostDocument(
            title = title,
            date = normalizeDate(date),
            tags = tags,
            categories = item.categories,
            blocks = blocks,
        )
        return ImportedMarkdown(
            title = title,
            date = document.date,
            markdown = PostCodec.render(document),
            sourceUrl = item.url,
        )
    }

    private fun looksLikeSingleArticle(uri: URI, doc: Document): Boolean {
        val path = uri.path.orEmpty().trim('/')
        if (path.isEmpty() || path.equals("index.html", ignoreCase = true)) return false
        val segments = path.split('/').filter { it.isNotEmpty() }
        val firstSegment = segments.first().lowercase()
        if (firstSegment in nonArticleSegments) return false

        val ogType = doc.selectFirst("meta[property=og:type]")?.attr("content")?.trim()?.lowercase()
        if (ogType == "article") return true

        if (segments.size == 1 && firstSegment in blogRootSegments) return false

        val articleCount = doc.select("article").size
        if (articleCount > 1) return false

        val postLinkCount = doc.select(".post-title a[href], .article-title a[href], h2 a[href], h3 a[href], a.post-link[href]").size
        if (postLinkCount >= 2) return false

        val body = ArticleHtml.findBody(doc) ?: return false
        return body.text().trim().length >= 120
    }

    private fun discoverFromSiteJson(base: URI, fetch: (String) -> String): List<WebArticleItem>? {
        val raw = runCatching { fetch(base.resolve("mobwriter/site.json").toString()) }.getOrNull() ?: return null
        val site = runCatching { json.decodeFromString<PublishedSite>(raw) }.getOrNull() ?: return null
        return site.posts.mapNotNull { post ->
            val resolved = PublishedSite.articleUrl(base, post.url)?.toString() ?: return@mapNotNull null
            WebArticleItem(
                url = resolved,
                title = post.title,
                date = normalizeDate(post.date),
                tags = post.tags,
                categories = post.categories,
            )
        }
    }

    private fun discoverFeedUrls(doc: Document, base: URI): List<String> {
        val linked = doc.select("link[rel=alternate]").mapNotNull { link ->
            val type = link.attr("type").lowercase()
            if ("rss" in type || "atom" in type || "xml" in type) {
                link.absUrl("href").ifBlank { runCatching { base.resolve(link.attr("href")).toString() }.getOrNull().orEmpty() }
                    .takeIf(String::isNotBlank)
            } else {
                null
            }
        }
        val probed = feedPaths.map { base.resolve(it).toString() }
        return (linked + probed).distinct()
    }

    private fun parseFeed(xml: String, base: URI): List<WebArticleItem> {
        val doc = runCatching { Jsoup.parse(xml, base.toString(), Parser.xmlParser()) }.getOrNull() ?: return emptyList()
        val seen = LinkedHashSet<String>()
        val items = mutableListOf<WebArticleItem>()

        for (entry in doc.select("entry")) {
            val linkEl = entry.selectFirst("link[rel=alternate][href]") ?: entry.selectFirst("link[href]")
            val rawUrl = linkEl?.attr("href")?.ifBlank { linkEl.text() }
                ?: entry.selectFirst("id")?.text()?.takeIf { it.startsWith("http") }
                ?: continue
            val resolved = resolveSameHostOrHttp(base, rawUrl) ?: continue
            if (!seen.add(resolved)) continue
            val title = entry.selectFirst("title")?.text()?.trim().orEmpty().ifBlank { titleFromUrl(resolved) }
            val date = normalizeDate(
                entry.selectFirst("published")?.text()
                    ?: entry.selectFirst("updated")?.text()
                    ?: "",
            )
            val inline = entry.selectFirst("content")?.text()?.trim().orEmpty()
                .ifBlank { entry.selectFirst("summary")?.text()?.trim().orEmpty() }
            val tags = entry.select("category").mapNotNull { it.attr("term").ifBlank { it.text() }.trim().takeIf(String::isNotBlank) }.distinct()
            items += WebArticleItem(url = resolved, title = title, date = date, tags = tags, inlineHtml = inline)
        }
        if (items.isNotEmpty()) return items

        for (item in doc.select("item")) {
            val rawUrl = item.selectFirst("link")?.text()?.trim()
                ?: item.selectFirst("guid")?.text()?.trim()?.takeIf { it.startsWith("http") }
                ?: continue
            val resolved = resolveSameHostOrHttp(base, rawUrl) ?: continue
            if (!seen.add(resolved)) continue
            val title = item.selectFirst("title")?.text()?.trim().orEmpty().ifBlank { titleFromUrl(resolved) }
            val date = normalizeDate(item.selectFirst("pubDate")?.text() ?: item.selectFirst("dc\\:date")?.text().orEmpty())
            val inline = item.selectFirst("content\\:encoded")?.text()?.trim().orEmpty()
                .ifBlank { item.selectFirst("description")?.text()?.trim().orEmpty() }
            val categories = item.select("category").mapNotNull { it.text().trim().takeIf(String::isNotBlank) }.distinct()
            items += WebArticleItem(url = resolved, title = title, date = date, categories = categories, inlineHtml = inline)
        }
        return items
    }

    private fun discoverFromSitemaps(base: URI, fetch: (String) -> String): List<WebArticleItem> {
        val seen = LinkedHashSet<String>()
        val results = mutableListOf<WebArticleItem>()
        for (path in sitemapPaths) {
            val url = base.resolve(path).toString()
            val xml = runCatching { fetch(url) }.getOrNull() ?: continue
            val doc = runCatching { Jsoup.parse(xml, url, Parser.xmlParser()) }.getOrNull() ?: continue
            val childSitemaps = doc.select("sitemap > loc").map { it.text().trim() }.filter { it.isNotBlank() }.take(3)
            val docsToRead = if (childSitemaps.isNotEmpty()) {
                childSitemaps.mapNotNull { child ->
                    runCatching { Jsoup.parse(fetch(child), child, Parser.xmlParser()) }.getOrNull()
                }
            } else {
                listOf(doc)
            }
            for (sitemapDoc in docsToRead) {
                for (urlEl in sitemapDoc.select("url")) {
                    val loc = urlEl.selectFirst("loc")?.text()?.trim().orEmpty()
                    val resolved = resolveArticleCandidate(base, loc) ?: continue
                    if (!seen.add(resolved)) continue
                    val lastMod = normalizeDate(urlEl.selectFirst("lastmod")?.text().orEmpty())
                    results += WebArticleItem(url = resolved, title = titleFromUrl(resolved), date = lastMod)
                    if (results.size >= 80) return results
                }
            }
            if (results.isNotEmpty()) return results
        }
        return results
    }

    private fun extractHomepageArticles(doc: Document, base: URI): List<WebArticleItem> {
        val seen = LinkedHashSet<String>()
        val results = mutableListOf<WebArticleItem>()
        val selectors = listOf("article a[href]", ".post-title a[href]", ".article-title a[href]", "h1 a[href]", "h2 a[href]", "h3 a[href]", "a.post-link[href]")
        for (selector in selectors) {
            for (el in doc.select(selector)) {
                val rawHref = el.absUrl("href").ifBlank { el.attr("href") }
                val resolved = resolveArticleCandidate(base, rawHref) ?: continue
                if (!seen.add(resolved)) continue
                val title = el.text().trim().ifBlank { titleFromUrl(resolved) }
                results += WebArticleItem(url = resolved, title = title)
                if (results.size >= 80) return results
            }
        }
        return results
    }

    private fun resolveArticleCandidate(base: URI, rawUrl: String): String? {
        val resolved = resolveSameHostOrHttp(base, rawUrl) ?: return null
        val uri = runCatching { URI(resolved) }.getOrNull() ?: return null
        if (!uri.host.equals(base.host, ignoreCase = true)) return null
        val path = uri.path.orEmpty().trim('/')
        if (path.isEmpty() || path.equals("index.html", ignoreCase = true)) return null
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        if (segments.first().lowercase() in nonArticleSegments) return null
        if (segments.any { it.lowercase() in setOf("page", "pages") }) return null
        if (path.endsWith(".xml", true) || path.endsWith(".json", true) || path.endsWith(".css", true) || path.endsWith(".js", true)) return null
        return resolved
    }

    private fun resolveSameHostOrHttp(base: URI, rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("javascript:", true)) return null
        val uri = runCatching { base.resolve(trimmed).normalize() }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        if ((scheme != "https" && scheme != "http") || uri.host.isNullOrBlank()) return null
        return URI(uri.scheme, null, uri.host, uri.port, uri.path, uri.query, null).toString()
    }

    private fun extractTitle(doc: Document, url: String): String {
        val candidates = listOf(
            doc.selectFirst("article h1")?.text(),
            doc.selectFirst(".post-title")?.text(),
            doc.selectFirst(".article-title")?.text(),
            doc.selectFirst("h1")?.text(),
            doc.selectFirst("meta[property=og:title]")?.attr("content"),
            doc.title().substringBefore(" - ").substringBefore(" | ").substringBefore(" · "),
        )
        return candidates.firstNotNullOfOrNull { it?.trim()?.takeIf(String::isNotBlank) } ?: titleFromUrl(url)
    }

    private fun extractDate(doc: Document): String {
        val raw = listOf(
            doc.selectFirst("time[datetime]")?.attr("datetime"),
            doc.selectFirst("meta[property=article:published_time]")?.attr("content"),
            doc.selectFirst("meta[name=date]")?.attr("content"),
            doc.selectFirst("time")?.text(),
        ).firstNotNullOfOrNull { it?.trim()?.takeIf(String::isNotBlank) }.orEmpty()
        return normalizeDate(raw)
    }

    private fun extractTags(doc: Document): List<String> {
        val metaTags = doc.select("meta[property=article:tag]").mapNotNull { it.attr("content").trim().takeIf(String::isNotBlank) }
        if (metaTags.isNotEmpty()) return metaTags.distinct()
        return doc.select(".post-tags a, .tag-list a, a[rel=tag]")
            .mapNotNull { it.text().trim().removePrefix("#").takeIf(String::isNotBlank) }
            .distinct()
    }

    private fun normalizeDate(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val match = isoDateRegex.matchEntire(trimmed) ?: return trimmed
        val day = match.groupValues[1]
        val time = match.groupValues[2]
        return if (time.isNotBlank()) "$day $time" else day
    }

    private fun titleFromUrl(url: String): String {
        val path = runCatching { URI(url).path.orEmpty().trim('/') }.getOrDefault("")
        val slug = path.substringAfterLast('/').removeSuffix(".html").removeSuffix(".htm")
        return slug.ifBlank { "未命名文章" }
    }
}
