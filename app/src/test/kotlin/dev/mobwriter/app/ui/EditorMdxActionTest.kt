package dev.mobwriter.app.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpRequest
import dev.mobwriter.app.core.github.HttpResponse
import dev.mobwriter.app.core.github.HttpTransport
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.SiteEngine
import dev.mobwriter.app.data.DraftStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.URLDecoder

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xxhdpi")
class EditorMdxActionTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun astroMenuSavesANewPostAsMdx() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val writes = mutableListOf<String>()
        val blog = blog(SiteEngine.Astro, "src/content/blog", writes)
        val viewModel = EditorViewModel(blog, DraftStore(context, "astro-mdx"), "new-astro", null)
        rule.setContent {
            MobWriterTheme {
                EditorScreen(viewModel, blog, emptyList(), emptyList(), onBack = {}, onPickImage = {})
            }
        }
        rule.waitUntil(timeoutMillis = 5_000) { !viewModel.loading }
        rule.runOnIdle { viewModel.title = "新文章" }
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("保存为 MDX").assertIsDisplayed()
        rule.onNodeWithText("保存为 MDX").performClick()
        rule.waitUntil(timeoutMillis = 5_000) { writes.isNotEmpty() }
        assertEquals(listOf("src/content/blog/新文章.mdx"), writes)
    }

    @Test
    fun hexoMenuHasNoMdxSaveAction() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        File(context.filesDir, "drafts").deleteRecursively()
        val blog = blog(SiteEngine.Hexo, "source/_posts", mutableListOf())
        val viewModel = EditorViewModel(blog, DraftStore(context, "hexo-md"), "new-hexo", null)
        rule.setContent {
            MobWriterTheme {
                EditorScreen(viewModel, blog, emptyList(), emptyList(), onBack = {}, onPickImage = {})
            }
        }
        rule.waitUntil(timeoutMillis = 5_000) { !viewModel.loading }
        rule.onNodeWithContentDescription("更多").performClick()
        rule.onNodeWithText("存草稿").assertIsDisplayed()
        rule.onNodeWithText("保存为 MDX").assertDoesNotExist()
    }

    private fun blog(engine: SiteEngine, postsPath: String, writes: MutableList<String>): BlogService {
        val transport = HttpTransport { request ->
            if (request.method == "PUT") {
                writes += decodedPath(request)
                HttpResponse(201, """{"content":{"sha":"written"}}""".toByteArray())
            } else {
                HttpResponse(404, """{"message":"Not Found"}""".toByteArray())
            }
        }
        return BlogService(
            GitHubClient(transport, "token"),
            BlogSettings(
                owner = "example-owner",
                repo = "example-blog",
                branch = "main",
                postsPath = postsPath,
                engine = engine,
                token = "token",
                autoBuild = false,
            ),
        )
    }

    private fun decodedPath(request: HttpRequest): String =
        URLDecoder.decode(request.url.substringAfter("/contents/").substringBefore("?"), Charsets.UTF_8)
}
