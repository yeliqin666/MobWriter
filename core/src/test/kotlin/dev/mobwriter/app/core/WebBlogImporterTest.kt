package dev.mobwriter.app.core

import dev.mobwriter.app.core.blog.WebBlogImporter
import dev.mobwriter.app.core.model.BlogException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebBlogImporterTest {
    @Test
    fun importsSingleHexoArticleWithHighlightAndKatex() {
        val pages = mapOf(
            "https://alice.github.io/2026/05/hello/" to """
                <!doctype html>
                <html>
                <head>
                  <title>测试文章 - Alice Blog</title>
                  <meta property="og:type" content="article">
                  <meta property="article:published_time" content="2026-05-01T12:30:00Z">
                  <meta property="article:tag" content="Hexo">
                  <meta property="article:tag" content="Kotlin">
                </head>
                <body>
                  <article>
                    <h1 class="post-title">测试文章</h1>
                    <div class="post-body">
                      <p>行内公式 <span class="katex"><annotation encoding="application/x-tex">E = mc^2</annotation></span>。</p>
                      <figure class="highlight kotlin">
                        <table><tr>
                          <td class="gutter"><pre><span class="line">1</span></pre></td>
                          <td class="code"><pre><span class="line">val x = 1</span><span class="line">println(x)</span></pre></td>
                        </tr></table>
                      </figure>
                      <div class="katex-display"><annotation encoding="application/x-tex">a^2 + b^2 = c^2</annotation></div>
                    </div>
                  </article>
                </body>
                </html>
            """.trimIndent(),
        )

        val discovery = WebBlogImporter.discover("alice.github.io/2026/05/hello/") { pages.getValue(it) }
        assertTrue(discovery.singleArticle)
        assertEquals(1, discovery.articles.size)

        val imported = WebBlogImporter.importArticle(discovery.articles.single()) { pages.getValue(it) }
        assertEquals("测试文章", imported.title)
        assertEquals("2026-05-01 12:30:00", imported.date)
        assertTrue(imported.markdown.contains("```kotlin\nval x = 1\nprintln(x)\n```"))
        assertTrue(imported.markdown.contains("\$E = mc^2\$"))
        assertTrue(imported.markdown.contains("$$\na^2 + b^2 = c^2\n$$"))
        assertTrue(imported.markdown.contains("Hexo"))
    }

    @Test
    fun discoversArticlesFromAtomFeedAndImportsShikiCode() {
        val pages = mapOf(
            "https://blog.example.org/" to """
                <html><head>
                  <link rel="alternate" type="application/atom+xml" href="/atom.xml">
                </head><body><h1>My Blog</h1></body></html>
            """.trimIndent(),
            "https://blog.example.org/atom.xml" to """
                <?xml version="1.0" encoding="utf-8"?>
                <feed xmlns="http://www.w3.org/2005/Atom">
                  <entry>
                    <title>Astro 文章</title>
                    <link href="https://blog.example.org/posts/astro-post/"/>
                    <published>2026-06-10T08:00:00+08:00</published>
                    <category term="Astro"/>
                  </entry>
                </feed>
            """.trimIndent(),
            "https://blog.example.org/posts/astro-post/" to """
                <html><body>
                  <main class="prose">
                    <h1>Astro 文章</h1>
                    <pre class="astro-code" data-language="ts"><code>const ok = true;</code></pre>
                  </main>
                </body></html>
            """.trimIndent(),
        )

        val discovery = WebBlogImporter.discover("https://blog.example.org") { pages.getValue(it) }
        assertFalse(discovery.singleArticle)
        assertEquals("RSS / Atom 订阅源", discovery.sourceLabel)
        assertEquals(1, discovery.articles.size)

        val imported = WebBlogImporter.importArticle(discovery.articles.single()) { pages.getValue(it) }
        assertEquals("Astro 文章", imported.title)
        assertTrue(imported.markdown.contains("```ts\nconst ok = true;\n```"))
    }

    @Test
    fun discoversArticlesFromAstroSitemapIndex() {
        val pages = mapOf(
            "https://astro.example.org/" to "<html><body><h1>Astro Site</h1></body></html>",
            "https://astro.example.org/sitemap-index.xml" to """
                <sitemapindex xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                  <sitemap><loc>https://astro.example.org/sitemap-0.xml</loc></sitemap>
                </sitemapindex>
            """.trimIndent(),
            "https://astro.example.org/sitemap-0.xml" to """
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                  <url><loc>https://astro.example.org/</loc></url>
                  <url><loc>https://astro.example.org/tags/astro/</loc></url>
                  <url><loc>https://astro.example.org/posts/first-note/</loc><lastmod>2026-07-01</lastmod></url>
                </urlset>
            """.trimIndent(),
        )

        val discovery = WebBlogImporter.discover("https://astro.example.org/") {
            pages[it] ?: error("404: $it")
        }
        assertEquals("站点地图 (Sitemap)", discovery.sourceLabel)
        assertEquals(listOf("https://astro.example.org/posts/first-note/"), discovery.articles.map { it.url })
        assertEquals("2026-07-01", discovery.articles.single().date)
    }

    @Test
    fun fallsBackToHomepageLinks() {
        val pages = mapOf(
            "https://plain.example.org/" to """
                <html><body>
                  <article><h2><a href="/2026/hello-world/">Hello World</a></h2></article>
                </body></html>
            """.trimIndent(),
        )

        val discovery = WebBlogImporter.discover("https://plain.example.org/") {
            pages[it] ?: error("404: $it")
        }
        assertEquals("博客首页链接", discovery.sourceLabel)
        assertEquals("Hello World", discovery.articles.single().title)
        assertEquals("https://plain.example.org/2026/hello-world/", discovery.articles.single().url)
    }

    @Test
    fun discoversAllArticlesOnSubpathBlogWithMainBody() {
        val pages = mapOf(
            "https://example.org/blog" to """
                <html><head>
                  <link rel="alternate" type="application/rss+xml" href="/blog/rss.xml">
                </head><body>
                  <main>
                    <h2><a href="/blog/posts/first/">第一篇</a></h2>
                    <p>这里有一段很长的博客简介或最近更新日志内容，超过一百二十个字符，用来模拟个人博客子路径首页在 main 容器里有大量文字的情况。</p>
                    <h2><a href="/blog/posts/second/">第二篇</a></h2>
                  </main>
                </body></html>
            """.trimIndent(),
            "https://example.org/blog/rss.xml" to """
                <rss version="2.0"><channel>
                  <item><title>第一篇</title><link>https://example.org/blog/posts/first/</link></item>
                  <item><title>第二篇</title><link>https://example.org/blog/posts/second/</link></item>
                  <item><title>第三篇</title><link>https://example.org/blog/posts/third/</link></item>
                </channel></rss>
            """.trimIndent(),
        )

        val discovery = WebBlogImporter.discover("https://example.org/blog") {
            pages[it] ?: error("404: $it")
        }
        assertFalse(discovery.singleArticle)
        assertEquals(3, discovery.articles.size)
    }

    @Test
    fun mergesTruncatedFeedWithFullSitemapAndArchives() {
        val pages = mutableMapOf<String, String>()
        pages["https://blog.example.org/"] = """
            <html><head>
              <link rel="alternate" type="application/atom+xml" href="/atom.xml">
            </head><body><h1>Blog</h1></body></html>
        """.trimIndent()
        val feedEntries = (1..20).joinToString("\n") { i ->
            """<entry><title>文章 $i</title><link href="https://blog.example.org/posts/p$i/"/><published>2026-05-${"%02d".format(21 - i)}T00:00:00Z</published></entry>"""
        }
        pages["https://blog.example.org/atom.xml"] = """<feed xmlns="http://www.w3.org/2005/Atom">$feedEntries</feed>"""
        val sitemapUrls = (1..55).joinToString("\n") { i ->
            """<url><loc>https://blog.example.org/posts/p$i/</loc><lastmod>2026-04-01</lastmod></url>"""
        }
        pages["https://blog.example.org/sitemap.xml"] = """<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">$sitemapUrls</urlset>"""
        val archiveLinks = (1..55).joinToString("\n") { i ->
            """<a class="post-title-link" href="/posts/p$i/">文章 $i</a>"""
        }
        pages["https://blog.example.org/archives/"] = """<html><body><main>$archiveLinks</main></body></html>"""

        val discovery = WebBlogImporter.discover("https://blog.example.org/") {
            pages[it] ?: error("404: $it")
        }
        assertEquals(55, discovery.articles.size)
        assertTrue(discovery.articles.any { it.title == "文章 55" })
    }

    @Test
    fun excludesMusicTagsDateArchivesAndOutOfScopePages() {
        val pages = mapOf(
            "https://example.org/blog" to """
                <html><body>
                  <nav><a href="/music/">音乐</a><a href="/about/">关于</a></nav>
                  <article>
                    <h2><a href="/blog/posts/real-post/">真正文章</a></h2>
                    <div class="post-tags"><a href="/blog/tag/kotlin/" rel="tag">Kotlin</a></div>
                  </article>
                </body></html>
            """.trimIndent(),
            "https://example.org/sitemap.xml" to """
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                  <url><loc>https://example.org/music/</loc></url>
                  <url><loc>https://example.org/tag/hexo/</loc></url>
                  <url><loc>https://example.org/blog/tag/kotlin/</loc></url>
                  <url><loc>https://example.org/blog/2026/05/</loc></url>
                  <url><loc>https://example.org/blog/friends/</loc></url>
                  <url><loc>https://example.org/blog/posts/real-post/</loc></url>
                  <url><loc>https://example.org/blog/posts/second-post/</loc></url>
                </urlset>
            """.trimIndent(),
        )

        val discovery = WebBlogImporter.discover("https://example.org/blog") {
            pages[it] ?: error("404: $it")
        }
        assertEquals(
            listOf("https://example.org/blog/posts/real-post/", "https://example.org/blog/posts/second-post/"),
            discovery.articles.map { it.url }.sorted(),
        )
    }

    @Test
    fun rejectsCleartextImportUrlsAndStillAllowsLoopback() {
        val blocked = assertFailsWith<BlogException> {
            WebBlogImporter.normalizeUrl("http://blog.example.org/posts/hello/")
        }
        assertTrue(blocked.message!!.contains("HTTPS"))
        assertTrue(WebBlogImporter.normalizeUrl("http://127.0.0.1:4000/").startsWith("http://127.0.0.1:4000"))
    }
}
