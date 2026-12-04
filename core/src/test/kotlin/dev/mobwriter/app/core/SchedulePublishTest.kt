package dev.mobwriter.app.core

import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.HexoPaths
import dev.mobwriter.app.core.blog.PublishSchedule
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpRequest
import dev.mobwriter.app.core.github.HttpResponse
import dev.mobwriter.app.core.github.HttpTransport
import dev.mobwriter.app.core.markdown.PostCodec
import dev.mobwriter.app.core.model.Block
import dev.mobwriter.app.core.model.BlogException
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.PostDocument
import dev.mobwriter.app.core.model.PostSummary
import dev.mobwriter.app.core.model.SiteEngine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URLDecoder
import java.time.ZonedDateTime
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SchedulePublishTest {
    private val zoneNow = ZonedDateTime.of(2026, 12, 4, 12, 0, 0, 0, PublishSchedule.zone)

    @Test
    fun futureTimesUseShanghaiAndBlankImmediateDatesAreFilled() {
        assertFalse(PublishSchedule.isFuture("2026-12-04 12:00:00", zoneNow))
        assertFalse(PublishSchedule.isFuture("2026-12-04 11:59:59", zoneNow))
        assertTrue(PublishSchedule.isFuture("2026-12-04 12:00:01", zoneNow))
        assertEquals("2026年12月4日 20:00（北京时间）", PublishSchedule.display("2026-12-04T12:00:00Z"))
        assertEquals(
            "2099-06-01 08:30:00",
            PublishSchedule.format(
                PublishSchedule.fromFields("2099-06-01", "08:30")!!,
                SiteEngine.Hexo,
            ),
        )
        assertEquals(
            "2099-06-01T08:30:00+08:00",
            PublishSchedule.format(
                PublishSchedule.fromFields("2099-06-01", "08:30")!!,
                SiteEngine.Astro,
            ),
        )
        assertEquals("2026-12-04 12:00:00", PublishSchedule.immediateDate("", SiteEngine.Hexo, zoneNow))
        assertEquals("2026-12-04T12:00:00+08:00", PublishSchedule.immediateDate("  ", SiteEngine.Astro, zoneNow))
        assertEquals("2020-05-06 07:08:09", PublishSchedule.immediateDate("2020-05-06 07:08:09", SiteEngine.Hexo, zoneNow))

        val rendered = PostCodec.render(
            PostDocument(title = "等到那天", date = "2099-06-01 08:30:00", blocks = listOf(Block.Paragraph("正文"))),
        )
        assertTrue(rendered.contains("date: 2099-06-01 08:30:00"))
        assertEquals("2099-06-01 08:30:00", PostCodec.parse(rendered).date)
        assertTrue(HexoPaths.isDraftPath("source/_drafts/等到那天.md", "source/_posts"))
        assertFalse(HexoPaths.isDraftPath("source/_posts/等到那天.md", "source/_posts"))
    }

    @Test
    fun confirmationExplainsTheLimitAndTheMissingTemplate() {
        val missing = PublishSchedule.confirmation("2099年6月1日 08:30（北京时间）", SiteEngine.Hexo, workflowInstalled = false)
        assertTrue(missing.contains("站点生成时需要跳过未来日期的文章"))
        assertTrue(missing.contains("你自己的 GitHub Actions"))
        assertTrue(missing.contains("一提交就出现在站点上"))
        assertTrue(missing.contains("没有云端排期"))
        assertTrue(missing.contains("不能单独保证文章会在所选时间出现在公开站点上"))
        assertTrue(missing.contains("deploy/schedule.yml"))
        assertTrue(missing.contains("GitHub Secrets"))
        assertTrue(missing.contains("不会自动提交"))
        val installed = PublishSchedule.confirmation("明天", SiteEngine.Hexo, workflowInstalled = true)
        assertFalse(installed.contains("还没有安装"))
        assertTrue(installed.contains("不能单独保证文章会在所选时间出现在公开站点上"))
        assertTrue(
            PublishSchedule.confirmation("明天", SiteEngine.Astro, workflowInstalled = false).contains("deploy/schedule-astro.yml"),
        )
    }

    @Test
    fun scheduleTemplatesOnlyUseSecretPlaceholders() {
        listOf("deploy/schedule.yml", "deploy/schedule-astro.yml").forEach { name ->
            val text = template(name)
            assertTrue(text.contains("secrets."))
            assertTrue(text.contains("不会自动"))
            assertFalse(text.contains("-----BEGIN"))
            assertFalse(Regex("""gh[pousr]_[A-Za-z0-9]{20,}""").containsMatchIn(text))
            assertFalse(text.contains("github_pat_"))
            assertFalse(Regex("""(?<![\w.])(?:\d{1,3}\.){3}\d{1,3}(?![\w.])""").containsMatchIn(text))
        }
    }

    @Test
    fun scheduledPublishWritesTheFutureDateIntoPostsAndNotAWorkflow() {
        val transport = RepoTransport()
        val blog = service(transport, autoBuild = true)
        val report = blog.publish(
            PostDocument(title = "等到那天", date = "2099-06-01 08:30:00", blocks = listOf(Block.Paragraph("正文"))),
            scheduled = true,
        )

        assertEquals("source/_posts/等到那天.md", report.path)
        assertEquals(listOf("source/_posts/等到那天.md"), transport.writes)
        assertTrue(transport.writes.none { ".github/workflows" in it })
        assertTrue(transport.deletes.isEmpty())
        assertEquals("2099-06-01 08:30:00", PostCodec.parse(transport.writeBodies.single()).date)
        assertTrue(report.detail.contains("不能单独保证文章会在所选时间出现在公开站点上"))
        assertTrue(report.detail.contains("deploy/schedule.yml"))
        assertTrue(report.detail.contains("不会自动提交"))
        assertFailsWith<BlogException> {
            blog.publish(
                PostDocument(title = "过去", date = "2020-01-01 00:00:00", blocks = listOf(Block.Paragraph("正文"))),
                scheduled = true,
            )
        }
    }

    @Test
    fun rescheduleKeepsThePostAndUpdatesTheFrontMatterDate() {
        val path = "source/_posts/等到那天.md"
        val transport = RepoTransport(mapOf(path to markdown("等到那天", "2099-01-02 08:30:00")))
        val blog = service(transport)
        val loaded = blog.load(path)

        val report = blog.reschedule(loaded, "2099-06-01 10:45:00")

        assertEquals(path, report.path)
        assertEquals(listOf(path), transport.writes)
        assertTrue(transport.deletes.isEmpty())
        assertTrue(transport.writes.none { ".github/workflows" in it })
        assertEquals("2099-06-01 10:45:00", PostCodec.parse(transport.writeBodies.single()).date)
        assertTrue(report.detail.contains("站点生成时需要跳过未来日期的文章"))
    }

    @Test
    fun cancelScheduleMovesTheArticleBackToDrafts() {
        val path = "source/_posts/等到那天.md"
        val transport = RepoTransport(mapOf(path to markdown("等到那天", "2099-01-02 08:30:00")))
        val blog = service(transport)
        val loaded = blog.load(path)

        val report = blog.cancelSchedule(loaded)

        assertTrue(report.path.startsWith("source/_drafts/"))
        assertEquals(listOf(path), transport.deletes)
        assertEquals(listOf(report.path), transport.writes)
        assertTrue(transport.writes.none { ".github/workflows" in it })
        assertEquals("2099-01-02 08:30:00", PostCodec.parse(transport.writeBodies.single()).date)
        assertTrue(report.detail.contains("移回草稿"))
        assertTrue(report.detail.contains("不会因此上线"))
    }

    @Test
    fun publishNowRewritesTheDateAndStaysInPosts() {
        val path = "source/_posts/等到那天.md"
        val transport = RepoTransport(mapOf(path to markdown("等到那天", "2099-01-02 08:30:00")))
        val blog = service(transport)
        val loaded = blog.load(path)

        val report = blog.publishNow(loaded, "2024-03-04 05:06:07")

        assertEquals(path, report.path)
        assertTrue(transport.deletes.isEmpty())
        assertEquals("2024-03-04 05:06:07", PostCodec.parse(transport.writeBodies.single()).date)
        assertFalse(PublishSchedule.isFuture(PostCodec.parse(transport.writeBodies.single()).date, zoneNow))
        assertFailsWith<BlogException> { blog.publishNow(loaded, "2099-01-02 08:30:00") }
    }

    @Test
    fun splitPullsFuturePostsOutOfThePublishedList() {
        val future = summary("source/_posts/later.md", "2099-01-02 08:30:00")
        val past = summary("source/_posts/live.md", "2020-01-01 00:00:00")
        val split = PublishSchedule.split(listOf(past, future), zoneNow)
        assertEquals(listOf(future.path), split.scheduled.map { it.path })
        assertEquals(listOf(past.path), split.published.map { it.path })
    }

    private fun summary(path: String, date: String) =
        PostSummary(path, "sha", path.substringAfterLast('/'), date, emptyList(), emptyList())

    private fun service(transport: RepoTransport, autoBuild: Boolean = false) = BlogService(
        GitHubClient(transport, "token"),
        BlogSettings(
            owner = "example-owner",
            repo = "example-blog",
            branch = "main",
            postsPath = "source/_posts",
            token = "token",
            autoBuild = autoBuild,
        ),
    )

    private fun markdown(title: String, date: String) = "---\ntitle: $title\ndate: $date\n---\n正文\n"

    private fun template(name: String): String {
        val file = listOf(File(name), File("../$name")).firstOrNull { it.isFile }
            ?: error("找不到 $name")
        return file.readText()
    }
}

private class RepoTransport(initial: Map<String, String> = emptyMap()) : HttpTransport {
    val writes = mutableListOf<String>()
    val writeBodies = mutableListOf<String>()
    val deletes = mutableListOf<String>()
    private val files = initial.toMutableMap()
    private val shas = initial.keys.associateWith { "sha" }.toMutableMap()

    override fun execute(request: HttpRequest): HttpResponse {
        val path = URLDecoder.decode(request.url.substringAfter("/contents/").substringBefore("?"), Charsets.UTF_8)
        return when (request.method) {
            "PUT" -> {
                val markdown = decodePut(request.body)
                writes += path
                writeBodies += markdown
                files[path] = markdown
                shas[path] = "written"
                HttpResponse(201, """{"content":{"sha":"written"}}""".toByteArray())
            }
            "DELETE" -> {
                deletes += path
                files.remove(path)
                shas.remove(path)
                HttpResponse(200, ByteArray(0))
            }
            "POST" -> HttpResponse(204, ByteArray(0))
            else -> files[path]?.let { fileResponse(it, shas[path] ?: "sha") }
                ?: directoryIfListed(path)
                ?: HttpResponse(404, """{"message":"Not Found"}""".toByteArray())
        }
    }

    private fun directoryIfListed(path: String): HttpResponse? {
        val children = files.keys.filter { it.substringBeforeLast('/', "") == path }
        if (children.isEmpty() && !path.endsWith("_posts") && !path.endsWith("_drafts")) return null
        val json = children.joinToString(",", "[", "]") { child ->
            val name = child.substringAfterLast('/')
            """{"name":"$name","path":"$child","sha":"${shas[child] ?: "sha"}","type":"file"}"""
        }
        return HttpResponse(200, json.toByteArray())
    }

    private fun fileResponse(text: String, sha: String): HttpResponse {
        val encoded = Base64.getEncoder().encodeToString(text.toByteArray())
        return HttpResponse(200, """{"sha":"$sha","encoding":"base64","content":"$encoded"}""".toByteArray())
    }

    private fun decodePut(body: String?): String {
        val content = Json.parseToJsonElement(body!!).jsonObject.getValue("content").jsonPrimitive.content
        return Base64.getDecoder().decode(content).decodeToString()
    }
}
