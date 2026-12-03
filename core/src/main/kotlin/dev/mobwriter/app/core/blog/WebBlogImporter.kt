package dev.mobwriter.app.core.blog

import dev.mobwriter.app.core.markdown.PostCodec
import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.model.PostDocument
import dev.mobwriter.app.core.net.PublicUrls
import kotlinx.serialization.json.Json
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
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
    private val sitemapPaths = listOf("baidusitemap.xml", "sitemap-index.xml", "sitemap.xml", "sitemap-0.xml")
    private val archivePaths = listOf("archives/", "archives/index.html", "posts/", "articles/")
    private val nonArticleSegments = setOf(
        "tags", "tag", "categories", "category", "archives", "archive",
        "page", "pages", "about", "friends", "friend", "links", "link",
        "search", "rss", "feed", "atom", "sitemap",
        "music", "songs", "playlist", "shuoshuo", "essays", "essay", "moments", "talk", "talks", "diary",
        "gallery", "photos", "photo", "albums", "album", "bangumi", "anime", "movies", "movie", "books", "book",
        "projects", "project", "comments", "comment", "guestbook", "message", "messages", "board",
        "resume", "cv", "contact", "privacy", "terms", "404", "tools", "tool", "demos", "demo", "fc", "circle", "fcircle",
    )
    private val nonHtmlExtensions = setOf(
        "xml", "json", "css", "js", "mjs", "png", "jpg", "jpeg", "gif", "webp",
        "svg", "ico", "pdf", "txt", "zip", "woff", "woff2", "ttf", "eot", "map",
    )
    private val blogRootSegments = setOf("blog", "blogs", "posts", "post", "articles", "notes")
    private val numericSegmentRegex = Regex("""^\d{1,4}$""")
    private val isoDateRegex = Regex("""^(\d{4}-\d{2}-\d{2})(?:[T ](\d{2}:\d{2}:\d{2}))?.*$""")
    private const val MAX_ARTICLES = 500

    fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) throw BlogException("请输入博客或文章网址。")
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val uri = runCatching { URI(withScheme).normalize() }.getOrElse {
            throw BlogException("网址格式无效，请检查后重试。")
        }
        val scheme = uri.scheme?.lowercase()
        if ((scheme != "https" && scheme != "http") || uri.host.isNullOrBlank() || uri.userInfo != null) {
            throw BlogException("请输入有效的 https 博客网址。")
        }
        if (scheme == "http" && !PublicUrls.isLoopback(uri.host)) {
            throw BlogException(PublicUrls.CLEARTEXT_BLOCKED)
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
                    return WebDiscovery(baseUri.toString(), "MobWriter 站点清单", false, posts.take(MAX_ARTICLES))
                }
            }
        }

        val feedUrls = baseCandidates.flatMap { discoverFeedUrls(doc, it) }.distinct()
        var feedItems = emptyList<WebArticleItem>()
        for (feedUrl in feedUrls) {
            val xml = runCatching { fetch(feedUrl) }.getOrNull() ?: continue
            val items = parseFeed(xml, baseCandidates.first())
            if (items.isNotEmpty()) {
                feedItems = items
                break
            }
        }

        var sitemapItems = emptyList<WebArticleItem>()
        for (baseUri in baseCandidates) {
            val items = discoverFromSitemaps(baseUri, fetch)
            if (items.isNotEmpty()) {
                sitemapItems = items
                break
            }
        }

        val archiveItems = discoverFromArchivesAndPages(doc, baseCandidates, fetch, needMorePosts = sitemapItems.isEmpty())
        val rawMerged = mergeArticles(feedItems, sitemapItems, archiveItems)
        val scopePrefix = baseCandidates.first().path.orEmpty().trim('/')
        val scoped = if (scopePrefix.isNotEmpty() && rawMerged.any { isUnderPrefix(it.url, scopePrefix) }) {
            rawMerged.filter { isUnderPrefix(it.url, scopePrefix) }
        } else {
            rawMerged
        }
        val merged = scoped.take(MAX_ARTICLES)
        if (merged.isNotEmpty()) {
            val label = when {
                feedItems.isNotEmpty() && (sitemapItems.size > feedItems.size || archiveItems.size > feedItems.size) ->
                    "订阅源与站点索引"
                sitemapItems.isNotEmpty() -> "站点地图 (Sitemap)"
                feedItems.isNotEmpty() -> "RSS / Atom 订阅源"
                else -> "博客首页链接"
            }
            return WebDiscovery(displayBase, label, false, merged)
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
            val childSitemaps = doc.select("sitemap > loc").map { it.text().trim() }.filter { it.isNotBlank() }.take(10)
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
                    val key = articleKey(resolved)
                    if (!seen.add(key)) continue
                    val lastMod = normalizeDate(urlEl.selectFirst("lastmod")?.text().orEmpty())
                    results += WebArticleItem(url = resolved, title = titleFromUrl(resolved), date = lastMod)
                    if (results.size >= MAX_ARTICLES) return results
                }
            }
            if (results.isNotEmpty()) return results
        }
        return results
    }

    private fun discoverFromArchivesAndPages(
        homeDoc: Document,
        baseCandidates: List<URI>,
        fetch: (String) -> String,
        needMorePosts: Boolean,
    ): List<WebArticleItem> {
        val primaryBase = baseCandidates.first()
        val collected = mutableListOf<WebArticleItem>()
        val seenKeys = LinkedHashSet<String>()

        fun addFromDoc(doc: Document, base: URI, isArchive: Boolean = false) {
            for (item in extractHomepageArticles(doc, base, includeGenericLinks = isArchive)) {
                if (seenKeys.add(articleKey(item.url))) collected += item
            }
        }

        addFromDoc(homeDoc, primaryBase, isArchive = false)

        // Probe common archive pages (e.g. Hexo /archives/, Astro /posts/) for full post titles and URLs.
        val archiveDocs = mutableListOf<Pair<Document, URI>>()
        for (base in baseCandidates) {
            for (archivePath in archivePaths) {
                val url = base.resolve(archivePath).toString()
                val html = runCatching { fetch(url) }.getOrNull() ?: continue
                val archiveDoc = Jsoup.parse(html, url)
                archiveDocs += archiveDoc to base
                addFromDoc(archiveDoc, base, isArchive = true)
                followPagination(archiveDoc, base, fetch, maxPages = 15) { pageDoc ->
                    addFromDoc(pageDoc, base, isArchive = true)
                }
                if (collected.size >= MAX_ARTICLES) return collected
                break
            }
            if (archiveDocs.isNotEmpty()) break
        }

        // If no sitemap and archive page wasn't found, follow homepage pagination and sub-index links (/blog/page/2/, /blog/2026/, /blog/categories/...).
        if (needMorePosts && archiveDocs.isEmpty()) {
            followPagination(homeDoc, primaryBase, fetch, maxPages = 20) { pageDoc ->
                addFromDoc(pageDoc, primaryBase, isArchive = false)
            }
            if (collected.size <= 20) {
                val subIndexQueue = ArrayDeque<String>()
                val visitedIndex = hashSetOf(articleKey(homeDoc.location()))
                val basePrefix = primaryBase.path.orEmpty().trim('/')
                homeDoc.select("a[href]").forEach { el ->
                    val raw = el.absUrl("href").ifBlank { el.attr("href") }
                    val resolved = resolveSameHostOrHttp(primaryBase, raw) ?: return@forEach
                    val uri = runCatching { URI(resolved) }.getOrNull() ?: return@forEach
                    if (!uri.host.equals(primaryBase.host, ignoreCase = true)) return@forEach
                    val p = uri.path.orEmpty().trim('/')
                    if (basePrefix.isNotEmpty() && !p.startsWith(basePrefix, ignoreCase = true)) return@forEach
                    val key = articleKey(resolved)
                    if (key !in visitedIndex && (resolveArticleCandidate(primaryBase, resolved) == null || p.contains("/archive") || p.contains("/categor") || p.contains("/posts"))) {
                        if (!p.endsWith(".xml", true) && !p.endsWith(".json", true) && !p.endsWith(".css", true) && !p.endsWith(".js", true)) {
                            visitedIndex += key
                            subIndexQueue += resolved
                        }
                    }
                }
                var fetchedPages = 0
                while (subIndexQueue.isNotEmpty() && fetchedPages < 20 && collected.size < MAX_ARTICLES) {
                    val nextUrl = subIndexQueue.removeFirst()
                    val html = runCatching { fetch(nextUrl) }.getOrNull() ?: continue
                    fetchedPages++
                    val subDoc = Jsoup.parse(html, nextUrl)
                    addFromDoc(subDoc, primaryBase, isArchive = true)
                    followPagination(subDoc, primaryBase, fetch, maxPages = 5) { pageDoc ->
                        addFromDoc(pageDoc, primaryBase, isArchive = true)
                    }
                }
            }
        }
        return collected
    }

    private fun followPagination(
        startDoc: Document,
        base: URI,
        fetch: (String) -> String,
        maxPages: Int,
        onPage: (Document) -> Unit,
    ) {
        val visited = hashSetOf(articleKey(startDoc.location()))
        var currentDoc = startDoc
        for (step in 0 until maxPages) {
            val nextUrl = findNextPageUrl(currentDoc, base, visited) ?: break
            visited += articleKey(nextUrl)
            val html = runCatching { fetch(nextUrl) }.getOrNull() ?: break
            val nextDoc = Jsoup.parse(html, nextUrl)
            onPage(nextDoc)
            currentDoc = nextDoc
        }
    }

    private fun findNextPageUrl(doc: Document, base: URI, visited: Set<String>): String? {
        val candidates = mutableListOf<Element>()
        val firstNext: Element? = doc.selectFirst("a[rel=next][href]")
        if (firstNext != null) candidates.add(firstNext)
        doc.select("a.next[href], a.extend.next[href], .pagination a[href], nav a[href]").forEach { el ->
            val text = el.text().trim().lowercase()
            val cls = el.className().lowercase()
            if ("next" in cls || "下一页" in text || "下页" in text || "older" in text || "→" in text || "»" in text || "/page/" in el.attr("href")) {
                candidates.add(el)
            }
        }
        for (el in candidates) {
            val raw = el.absUrl("href").ifBlank { el.attr("href") }
            val resolved = resolveSameHostOrHttp(base, raw) ?: continue
            val uri = runCatching { URI(resolved) }.getOrNull() ?: continue
            if (!uri.host.equals(base.host, ignoreCase = true)) continue
            if (articleKey(resolved) !in visited) return resolved
        }
        return null
    }

    private fun extractHomepageArticles(
        doc: Document,
        base: URI,
        includeGenericLinks: Boolean = false,
    ): List<WebArticleItem> {
        val seen = LinkedHashSet<String>()
        val results = mutableListOf<WebArticleItem>()
        val clean = doc.clone()
        clean.select(
            "nav, header, footer, aside, .sidebar, .widget, .tag-cloud, .tags, .post-tags, " +
                ".categories, .post-categories, .post-meta, .article-meta, .meta, .breadcrumb, .pagination, .toc",
        ).remove()
        val titleSelectors = listOf(
            ".post-title a[href]",
            ".post-title-link[href]",
            ".article-title a[href]",
            ".archive-article-title[href]",
            ".archive-post a[href]",
            "article h1 a[href]",
            "article h2 a[href]",
            "article h3 a[href]",
            "h1 a[href]",
            "h2 a[href]",
            "h3 a[href]",
            "a.post-link[href]",
        )
        val genericLinks = if (includeGenericLinks) {
            clean.select(".archive a[href], .posts-collapse a[href], .post-list a[href], .archive-list a[href], ul.posts a[href]")
        } else {
            emptyList()
        }
        val elements = titleSelectors.flatMap { clean.select(it) } + genericLinks
        val skipTexts = setOf("read more", "more", "阅读全文", "查看全文", "继续阅读", "详情", "原文")
        for (el in elements) {
            if (el.attr("rel").contains("tag", ignoreCase = true)) continue
            val rawHref = el.absUrl("href").ifBlank { el.attr("href") }
            val resolved = resolveArticleCandidate(base, rawHref) ?: continue
            val text = el.text().trim()
            if (text.lowercase() in skipTexts || numericSegmentRegex.matches(text)) continue
            val key = articleKey(resolved)
            if (!seen.add(key)) continue
            val title = text.ifBlank { titleFromUrl(resolved) }
            results += WebArticleItem(url = resolved, title = title)
            if (results.size >= MAX_ARTICLES) return results
        }
        return results
    }

    private fun mergeArticles(
        feedItems: List<WebArticleItem>,
        sitemapItems: List<WebArticleItem>,
        archiveItems: List<WebArticleItem>,
    ): List<WebArticleItem> {
        val byKey = LinkedHashMap<String, WebArticleItem>()

        fun upsert(item: WebArticleItem, preferTitle: Boolean) {
            val key = articleKey(item.url)
            val existing = byKey[key]
            if (existing == null) {
                byKey[key] = item
                return
            }
            val slugTitle = titleFromUrl(existing.url)
            val chosenTitle = when {
                preferTitle && item.title.isNotBlank() && item.title != titleFromUrl(item.url) -> item.title
                existing.title.isBlank() || existing.title == slugTitle -> item.title.ifBlank { existing.title }
                else -> existing.title
            }
            byKey[key] = existing.copy(
                title = chosenTitle,
                date = existing.date.ifBlank { item.date },
                tags = existing.tags.ifEmpty { item.tags },
                categories = existing.categories.ifEmpty { item.categories },
                inlineHtml = existing.inlineHtml.ifBlank { item.inlineHtml },
            )
        }

        feedItems.forEach { upsert(it, preferTitle = true) }
        archiveItems.forEach { upsert(it, preferTitle = false) }
        sitemapItems.forEach { upsert(it, preferTitle = false) }
        return byKey.values.sortedByDescending { it.date }
    }

    private fun articleKey(url: String): String {
        val uri = runCatching { URI(url) }.getOrNull() ?: return url.trimEnd('/')
        val cleanPath = uri.path.orEmpty().removeSuffix("index.html").trimEnd('/')
        return "${uri.host?.lowercase().orEmpty()}$cleanPath"
    }

    private fun isUnderPrefix(url: String, prefix: String): Boolean {
        val path = runCatching { URI(url).path.orEmpty().trim('/') }.getOrDefault("")
        return path.startsWith("$prefix/", ignoreCase = true)
    }

    private fun resolveArticleCandidate(base: URI, rawUrl: String): String? {
        val resolved = resolveSameHostOrHttp(base, rawUrl) ?: return null
        val uri = runCatching { URI(resolved) }.getOrNull() ?: return null
        if (!uri.host.equals(base.host, ignoreCase = true)) return null
        val path = uri.path.orEmpty().trim('/')
        if (path.isEmpty() || path.equals("index.html", ignoreCase = true)) return null
        val basePrefix = base.path.orEmpty().trim('/')
        val relative = if (basePrefix.isNotEmpty() && path.equals(basePrefix, ignoreCase = true)) {
            return null
        } else if (basePrefix.isNotEmpty() && path.startsWith("$basePrefix/", ignoreCase = true)) {
            path.substring(basePrefix.length + 1)
        } else {
            path
        }.removeSuffix("/index.html").trim('/')
        if (relative.isEmpty()) return null
        val segments = relative.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        if (segments.any { it.lowercase() in nonArticleSegments }) return null
        val meaningful = if (segments.first().lowercase() in blogRootSegments) segments.drop(1) else segments
        if (meaningful.isEmpty() || meaningful.all { numericSegmentRegex.matches(it) }) return null
        val ext = path.substringAfterLast('.', "").lowercase()
        if (ext in nonHtmlExtensions) return null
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
