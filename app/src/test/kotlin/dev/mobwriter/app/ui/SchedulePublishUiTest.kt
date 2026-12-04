package dev.mobwriter.app.ui

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.PublishSchedule
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpRequest
import dev.mobwriter.app.core.github.HttpResponse
import dev.mobwriter.app.core.github.HttpTransport
import dev.mobwriter.app.core.markdown.PostCodec
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.SiteEngine
import dev.mobwriter.app.data.DraftStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.URLDecoder
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xxhdpi")
class SchedulePublishUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun immediatePublishDoesNotAskAndBlankDateIsWrittenAsNow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val transport = RepoTransport()
        val blog = blog(transport)
        val viewModel = EditorViewModel(blog, DraftStore(context, "immediate"), "new-now", null)
        showEditor(viewModel, blog)
        rule.runOnIdle {
            viewModel.title = "马上发表"
            viewModel.date = ""
        }
        rule.onNodeWithContentDescription("发布").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { transport.writes.isNotEmpty() }
        rule.onNodeWithText("确认定时发布", substring = true).assertDoesNotExist()
        rule.onNodeWithText("确认排期").assertDoesNotExist()
        val written = PostCodec.parse(transport.writeBodies.single())
        assertEquals("source/_posts/马上发表.md", transport.writes.single())
        assertTrue(written.date.matches(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}""")))
        assertFalse(PublishSchedule.isFuture(written.date))
        assertTrue(transport.writes.none { ".github/workflows" in it })
    }

    @Test
    fun articleInfoEditsTheDateAndImmediatePublishKeepsIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val transport = RepoTransport()
        val blog = blog(transport)
        val viewModel = EditorViewModel(blog, DraftStore(context, "date-edit"), "new-date", null)
        showEditor(viewModel, blog)
        rule.runOnIdle { viewModel.title = "改过日期" }
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("文章信息").performClick()
        rule.onNodeWithText("留空则立即发布时写入现在的北京时间。定时发布请用菜单里的「定时发布」。", substring = true)
            .assertIsDisplayed()
        rule.onNodeWithText(viewModel.date).performTextReplacement("2020-05-06 07:08:09")
        rule.onNodeWithText("2020年5月6日 07:08（北京时间）").assertIsDisplayed()
        rule.runOnIdle { viewModel.publish(asDraft = false) }
        rule.waitUntil(timeoutMillis = 5_000) { transport.writes.isNotEmpty() }
        assertEquals("2020-05-06 07:08:09", PostCodec.parse(transport.writeBodies.single()).date)
    }

    @Test
    fun schedulePublishesOnlyAfterConfirmation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val transport = RepoTransport()
        val blog = blog(transport)
        val viewModel = EditorViewModel(blog, DraftStore(context, "schedule"), "new-schedule", null)
        showEditor(viewModel, blog)
        rule.runOnIdle { viewModel.title = "新文章" }
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("定时发布").performClick()
        val today = LocalDate.now(PublishSchedule.zone).toString()
        rule.onNodeWithText(today).performTextReplacement("2099-06-01")
        val clock = ZonedDateTime.now(PublishSchedule.zone).let { "%02d:%02d".format(it.hour, it.minute) }
        rule.onNodeWithText(clock).performTextReplacement("08:30")
        rule.onNodeWithText("下一步").performClick()
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodesWithText("不能单独保证文章会在所选时间出现在公开站点上", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(transport.writes.isEmpty())
        rule.onNodeWithText("站点生成时需要跳过未来日期的文章", substring = true).assertIsDisplayed()
        rule.onNodeWithText("你自己的 GitHub Actions", substring = true).assertIsDisplayed()
        rule.onNodeWithText("一提交就出现在站点上", substring = true).assertIsDisplayed()
        rule.onNodeWithText("没有云端排期", substring = true).assertIsDisplayed()
        rule.onNodeWithText("deploy/schedule.yml", substring = true).assertIsDisplayed()
        rule.onNodeWithText("不会自动提交", substring = true).assertIsDisplayed()
        rule.onNodeWithText("确认排期").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { transport.writes.isNotEmpty() }
        assertEquals(listOf("source/_posts/新文章.md"), transport.writes)
        assertEquals("2099-06-01 08:30:00", PostCodec.parse(transport.writeBodies.single()).date)
        assertTrue(transport.writes.none { ".github/workflows" in it })
    }

    @Test
    fun immediatePublishOfAScheduledPostNeedsItsOwnConfirmation() {
        val path = "source/_posts/等到那天.md"
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val transport = RepoTransport(mapOf(path to markdown("等到那天", "2099-01-02 08:30:00")))
        val blog = blog(transport)
        val viewModel = EditorViewModel(blog, DraftStore(context, "publish-now"), DraftStore.keyForRemote(path), path)
        showEditor(viewModel, blog)
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("立即发布").performClick()
        rule.onNodeWithText(PublishSchedule.publishNowConfirmation(), substring = true).assertIsDisplayed()
        assertTrue(transport.writes.isEmpty())
        rule.onNodeWithText("确认立即发布").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { transport.writes.isNotEmpty() }
        val written = PostCodec.parse(transport.writeBodies.single())
        assertEquals(path, transport.writes.single())
        assertFalse(written.date.contains("2099"))
        assertFalse(PublishSchedule.isFuture(written.date))
    }

    @Test
    fun cancelScheduleFromTheEditorMovesThePostToDrafts() {
        val path = "source/_posts/等到那天.md"
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val transport = RepoTransport(mapOf(path to markdown("等到那天", "2099-01-02 08:30:00")))
        val blog = blog(transport)
        val viewModel = EditorViewModel(blog, DraftStore(context, "cancel"), DraftStore.keyForRemote(path), path)
        showEditor(viewModel, blog)
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("取消排期").performClick()
        rule.onNodeWithText(PublishSchedule.cancelConfirmation(), substring = true).assertIsDisplayed()
        assertTrue(transport.writes.isEmpty())
        assertTrue(transport.deletes.isEmpty())
        rule.onNodeWithText("移回草稿").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { transport.deletes.isNotEmpty() }
        assertEquals(listOf(path), transport.deletes)
        assertTrue(transport.writes.single().startsWith("source/_drafts/"))
        assertTrue(transport.writes.none { ".github/workflows" in it })
    }

    @Test
    fun homeListsScheduledPostsAndCanRescheduleCancelOrPublishNow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val later = "source/_posts/等到那天.md"
        val live = "source/_posts/已经发布.md"
        val transport = RepoTransport(
            mapOf(
                later to markdown("等到那天", "2099-01-02 08:30:00"),
                live to markdown("已经发布", "2020-01-01 00:00:00"),
            ),
        )
        val blog = blog(transport)
        val drafts = DraftStore(context, "home-schedule")
        rule.setContent {
            MobWriterTheme {
                PostListScreen(
                    blog = blog,
                    drafts = drafts,
                    onOpen = {},
                    onSearch = {},
                    onNew = {},
                    onOpenDraft = {},
                    bottomBar = {},
                )
            }
        }
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodesWithText("已排期").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("将于 2099年1月2日 08:30（北京时间） 上线").assertIsDisplayed()
        rule.onNodeWithText("已经发布").assertIsDisplayed()
        rule.onAllNodesWithText("等到那天").assertCountEquals(1)

        rule.onNodeWithText("改期").performClick()
        rule.onNodeWithText("08:30").performTextReplacement("10:45")
        rule.onNodeWithText("下一步").performClick()
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodesWithText("确认改期？", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(transport.writes.isEmpty())
        rule.onNodeWithText("不能单独保证文章会在所选时间出现在公开站点上", substring = true).assertIsDisplayed()
        rule.onNodeWithText("确认排期").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { transport.writeBodies.any { "2099-01-02 10:45:00" in it } }
        assertEquals(later, transport.writes.single())
        assertTrue(transport.deletes.isEmpty())

        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodesWithText("将于 2099年1月2日 10:45（北京时间） 上线").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("取消排期").performClick()
        rule.onNodeWithText("移回草稿").assertIsDisplayed()
        val writesBeforeCancel = transport.writes.size
        rule.onNodeWithText("移回草稿").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { transport.deletes.isNotEmpty() }
        assertEquals(listOf(later), transport.deletes)
        assertTrue(transport.writes.last().startsWith("source/_drafts/"))
        assertTrue(transport.writes.size > writesBeforeCancel)
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodesWithText("草稿 · 未发布").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("已排期").assertDoesNotExist()
        rule.onNodeWithText("等到那天").assertIsDisplayed()
    }

    private fun showEditor(viewModel: EditorViewModel, blog: BlogService) {
        rule.setContent {
            MobWriterTheme {
                EditorScreen(viewModel, blog, emptyList(), emptyList(), onBack = {}, onPickImage = {})
            }
        }
        rule.waitUntil(timeoutMillis = 5_000) { !viewModel.loading }
    }

    private fun blog(transport: RepoTransport) = BlogService(
        GitHubClient(transport, "token"),
        BlogSettings(
            owner = "example-owner",
            repo = "example-blog",
            branch = "main",
            postsPath = "source/_posts",
            engine = SiteEngine.Hexo,
            token = "token",
            autoBuild = false,
        ),
    )

    private fun markdown(title: String, date: String) = "---\ntitle: $title\ndate: $date\n---\n正文\n"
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
                shas[path] = "written-${writes.size}"
                HttpResponse(201, """{"content":{"sha":"${shas[path]}"}}""".toByteArray())
            }
            "DELETE" -> {
                deletes += path
                files.remove(path)
                shas.remove(path)
                HttpResponse(200, ByteArray(0))
            }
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
