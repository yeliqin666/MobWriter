package dev.mobwriter.app.core

import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.DetectedBlog
import dev.mobwriter.app.core.blog.RepoBlogDetector
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpResponse
import dev.mobwriter.app.core.github.HttpTransport
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.ImageMode
import dev.mobwriter.app.core.model.SiteEngine
import dev.mobwriter.app.core.sync.GitHubRepository
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class RepoBlogDetectorTest {
    private fun dirJson(vararg items: Pair<String, Pair<String, String>>): HttpResponse {
        val body = items.joinToString(",", "[", "]") { (name, pathAndType) ->
            val (path, type) = pathAndType
            """{"name":"$name","path":"$path","sha":"1111111111111111111111111111111111111111","type":"$type"}"""
        }
        return HttpResponse(200, body.toByteArray())
    }

    private fun fileJson(text: String): HttpResponse {
        val b64 = Base64.getEncoder().encodeToString(text.toByteArray())
        return HttpResponse(200, """{"content":"$b64","sha":"2222222222222222222222222222222222222222","type":"file"}""".toByteArray())
    }

    @Test
    fun detectsHexoBlogOnDefaultBranch() {
        val github = GitHubClient(HttpTransport { req ->
            when {
                req.url.endsWith("/contents?ref=main") -> dirJson(
                    "_config.yml" to ("_config.yml" to "file"),
                    "source" to ("source" to "dir"),
                    ".github" to (".github" to "dir"),
                )
                req.url.endsWith("/contents/source?ref=main") -> dirJson(
                    "_posts" to ("source/_posts" to "dir"),
                    "images" to ("source/images" to "dir"),
                )
                req.url.endsWith("/contents/.github/workflows?ref=main") -> dirJson(
                    "deploy.yml" to (".github/workflows/deploy.yml" to "file"),
                )
                else -> HttpResponse(404, byteArrayOf())
            }
        }, "tok")

        val result = RepoBlogDetector.detect(github, GitHubRepository("alice", "blog", "main"), "tok")
        val source = assertIs<DetectedBlog.Source>(result)
        assertEquals(SiteEngine.Hexo, source.settings.engine)
        assertEquals("source/_posts", source.settings.postsPath)
        assertEquals(ImageMode.SourceImages, source.settings.imageMode)
        assertEquals("deploy.yml", source.settings.workflow)
        assertEquals("github", source.settings.authProvider)
    }

    @Test
    fun detectsAstroBlogOnAlternateSourceBranch() {
        val github = GitHubClient(HttpTransport { req ->
            when {
                req.url.endsWith("/contents?ref=main") -> dirJson(
                    "index.html" to ("index.html" to "file"),
                )
                req.url.contains("/branches") -> HttpResponse(200, """[{"name":"main"},{"name":"source"}]""".toByteArray())
                req.url.endsWith("/contents?ref=source") -> dirJson(
                    "astro.config.mjs" to ("astro.config.mjs" to "file"),
                    "src" to ("src" to "dir"),
                )
                req.url.endsWith("/contents/src?ref=source") -> dirJson(
                    "content" to ("src/content" to "dir"),
                    "assets" to ("src/assets" to "dir"),
                )
                req.url.endsWith("/contents/src/content/blog?ref=source") -> dirJson(
                    "hello.md" to ("src/content/blog/hello.md" to "file"),
                )
                req.url.endsWith("/contents/src/assets/imgs?ref=source") -> dirJson(
                    "pic.png" to ("src/assets/imgs/pic.png" to "file"),
                )
                else -> HttpResponse(404, byteArrayOf())
            }
        }, "tok")

        val result = RepoBlogDetector.detect(github, GitHubRepository("alice", "alice.github.io", "main", hasPages = true), "tok")
        val source = assertIs<DetectedBlog.Source>(result)
        assertEquals(SiteEngine.Astro, source.settings.engine)
        assertEquals("source", source.settings.branch)
        assertEquals("src/content/blog", source.settings.postsPath)
        assertEquals("src/assets/imgs", source.settings.assetsDirectory)
    }

    @Test
    fun fallsBackToPublishedPagesWithCname() {
        val github = GitHubClient(HttpTransport { req ->
            when {
                req.url.endsWith("/contents?ref=main") -> dirJson(
                    "index.html" to ("index.html" to "file"),
                    "CNAME" to ("CNAME" to "file"),
                )
                req.url.endsWith("/contents/CNAME?ref=main") -> fileJson("blog.example.org\n")
                req.url.contains("/branches") -> HttpResponse(200, """[{"name":"main"}]""".toByteArray())
                else -> HttpResponse(404, byteArrayOf())
            }
        }, "tok")

        val result = RepoBlogDetector.detect(github, GitHubRepository("alice", "alice.github.io", "main", hasPages = true), "tok")
        val pages = assertIs<DetectedBlog.PublishedPages>(result)
        assertEquals("https://blog.example.org/", pages.siteUrl)
    }

    @Test
    fun returnsManualRequiredForPlainRepo() {
        val github = GitHubClient(HttpTransport { req ->
            when {
                req.url.endsWith("/contents?ref=main") -> dirJson("README.md" to ("README.md" to "file"))
                req.url.contains("/branches") -> HttpResponse(200, """[{"name":"main"}]""".toByteArray())
                else -> HttpResponse(404, byteArrayOf())
            }
        }, "tok")

        val result = RepoBlogDetector.detect(github, GitHubRepository("alice", "notes", "main", hasPages = false), "tok")
        assertIs<DetectedBlog.ManualRequired>(result)
    }

    @Test
    fun detectsNestedBlogSubfolderAndListsPostsRecursively() {
        val github = GitHubClient(HttpTransport { req ->
            when {
                req.url.endsWith("/contents?ref=main") -> dirJson(
                    "README.md" to ("README.md" to "file"),
                    "blog" to ("blog" to "dir"),
                )
                req.url.endsWith("/contents/blog?ref=main") -> dirJson(
                    "astro.config.mjs" to ("blog/astro.config.mjs" to "file"),
                    "src" to ("blog/src" to "dir"),
                )
                req.url.endsWith("/contents/blog/src?ref=main") -> dirJson(
                    "content" to ("blog/src/content" to "dir"),
                )
                req.url.endsWith("/contents/blog/src/content/blog?ref=main") -> dirJson(
                    "2026" to ("blog/src/content/blog/2026" to "dir"),
                )
                req.url.endsWith("/contents/blog/src/content/blog/2026?ref=main") -> dirJson(
                    "nested.md" to ("blog/src/content/blog/2026/nested.md" to "file"),
                )
                req.url.endsWith("/contents/blog/src/content/blog/2026/nested.md?ref=main") -> fileJson("---\ntitle: 嵌套文章\ndate: 2026-05-01\n---\n正文")
                else -> HttpResponse(404, byteArrayOf())
            }
        }, "tok")

        val detected = RepoBlogDetector.detect(github, GitHubRepository("alice", "alice.github.io", "main"), "tok")
        val source = assertIs<DetectedBlog.Source>(detected)
        assertEquals("blog/src/content/blog", source.settings.postsPath)

        val posts = BlogService(github, source.settings).listPosts()
        assertEquals(listOf("嵌套文章"), posts.map { it.title })
    }
}
