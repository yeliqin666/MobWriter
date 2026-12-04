package dev.mobwriter.app.ui

import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollAction
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpRequest
import dev.mobwriter.app.core.github.HttpResponse
import dev.mobwriter.app.core.github.HttpTransport
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.ImageCompressTier
import dev.mobwriter.app.core.model.ImageHostSettings
import dev.mobwriter.app.core.model.ImageStore
import dev.mobwriter.app.core.model.PostDocument
import dev.mobwriter.app.core.model.PostSummary
import dev.mobwriter.app.data.DraftStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xxhdpi")
class MainShellTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun bottomBarHasHomeAndProfileOnly() {
        val tab = mutableStateOf(MainTab.Home)
        rule.setContent {
            val current by tab
            MobWriterTheme {
                MainNavigationBar(current) { tab.value = it }
            }
        }
        // 悬浮胶囊的文字标签带展开动画，按 Tab 角色找两项更可靠
        val tabs = rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        tabs.assertCountEquals(2)
        tabs[1].performClick()
        rule.runOnIdle { assertEquals(MainTab.Me, tab.value) }
        tabs[0].performClick()
        rule.runOnIdle { assertEquals(MainTab.Home, tab.value) }
    }

    @Test
    fun profileHoldsTheSettingsInPlace() {
        var account = false
        var look = false
        rule.setContent {
            MobWriterTheme {
                MeScreen(onOpenAccount = { account = true }, onOpenAppearance = { look = true }) {
                    MainNavigationBar(MainTab.Me) {}
                }
            }
        }
        // 设置项直接铺在「我的」里，没有单独的「设置」入口
        rule.onNodeWithText("设置").assertDoesNotExist()
        rule.onNodeWithText("切换账号").assertIsDisplayed()
        rule.onNodeWithText("外观").assertIsDisplayed()
        rule.onNodeWithText("界面 标准 · 文章 标准 · 墨哺").assertIsDisplayed()
        val accountTop = rule.onNodeWithText("账户信息").fetchSemanticsNode().boundsInRoot.top
        val appearanceTop = rule.onNodeWithText("外观").fetchSemanticsNode().boundsInRoot.top
        assertTrue(accountTop < appearanceTop)
        rule.onNodeWithText("账户信息").performClick()
        rule.onNodeWithText("外观").performClick()
        rule.runOnIdle {
            assertTrue(account)
            assertTrue(look)
        }
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("检查更新"))
        rule.onNodeWithText("检查更新").assertIsDisplayed()
        rule.onNodeWithText("GitHub 令牌").assertDoesNotExist()
    }

    @Test
    fun accountFormShowsEveryRepositoryField() {
        rule.setContent {
            MobWriterTheme {
                SetupScreen(
                    initial = BlogSettings(owner = "example-owner", repo = "example-app", token = "token"),
                    onSave = {},
                    onClose = {},
                )
            }
        }
        rule.onAllNodesWithText("账户信息").onFirst().assertIsDisplayed()
        rule.onNodeWithText("检查更新").assertDoesNotExist()
        rule.onNodeWithText("外观").assertDoesNotExist()
        rule.onNodeWithText("GitHub 令牌").assertIsDisplayed()
        rule.onNodeWithText("仓库所有者").assertIsDisplayed()
        rule.onNodeWithText("仓库名").assertIsDisplayed()
        rule.onNodeWithText("分支").assertIsDisplayed()
        rule.onNodeWithText("文章目录").assertIsDisplayed()
        rule.onNodeWithText("example-owner").assertIsDisplayed()
        rule.onNodeWithText("example-app").assertIsDisplayed()
        rule.onNodeWithText("图片放在哪").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("跟文章放在一起").assertIsDisplayed()
        rule.onNodeWithText("站点图片目录").assertIsDisplayed()
        rule.onNodeWithText("最长边 1920，WebP 质量 80。定位和设备信息会去掉，旋转会保留。")
            .performScrollTo()
            .assertIsDisplayed()
        rule.onNodeWithText("插图压缩").assertIsDisplayed()
        rule.onNodeWithText("清晰").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("标准").assertIsDisplayed()
        rule.onNodeWithText("省空间").assertIsDisplayed()
        rule.onNodeWithText("图片存放").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("博客仓库").assertExists()
        rule.onNodeWithText("S3 兼容").assertExists()
        rule.onNodeWithText("图片仓库").assertExists()
        rule.onNodeWithText("接口地址").assertDoesNotExist()
        rule.onNodeWithText("公开地址模板").assertDoesNotExist()
        rule.onNodeWithText("图片仓库令牌").assertDoesNotExist()
        rule.onNodeWithText("公开镜像可能有延迟", substring = true).assertDoesNotExist()
        rule.onNodeWithText("发布后触发自动构建").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("工作流文件名").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun addAccountOpensTheFormWithoutTheUpdateRow() {
        rule.setContent {
            MobWriterTheme {
                SetupScreen(
                    initial = BlogSettings(),
                    onSave = {},
                    onClose = {},
                    title = "添加账号",
                )
            }
        }
        rule.onAllNodesWithText("添加账号").onFirst().assertIsDisplayed()
        rule.onNodeWithText("博客网址").assertIsDisplayed()
        rule.onNodeWithText("手动填写仓库").performClick()
        rule.onNodeWithText("GitHub 令牌").assertIsDisplayed()
        rule.onNodeWithText("仓库所有者").assertIsDisplayed()
        rule.onNodeWithText("仓库名").assertIsDisplayed()
        rule.onNodeWithText("分支").assertIsDisplayed()
        rule.onNodeWithText("文章目录").assertIsDisplayed()
        rule.onNodeWithText("图片放在哪").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("插图压缩").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("发布后触发自动构建").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("工作流文件名").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("检查更新").assertDoesNotExist()
        rule.onNodeWithText("外观").assertDoesNotExist()
    }

    @Test
    fun accountFormSavesTheChosenImageTier() {
        var saved: BlogSettings? = null
        rule.setContent {
            MobWriterTheme {
                SetupScreen(
                    initial = BlogSettings(
                        owner = "example-owner",
                        repo = "example-app",
                        token = "token",
                        imageCompress = ImageCompressTier.Clear,
                    ),
                    onSave = { saved = it },
                    onClose = {},
                )
            }
        }
        rule.onNodeWithText("最长边 2560，WebP 质量 90。定位和设备信息会去掉，旋转会保留。")
            .performScrollTo()
            .assertIsDisplayed()
        rule.onNodeWithText("省空间").performScrollTo().performClick()
        rule.onNodeWithText("最长边 1280，WebP 质量 60。定位和设备信息会去掉，旋转会保留。").assertIsDisplayed()
        rule.onNodeWithContentDescription("保存").performClick()
        rule.runOnIdle {
            assertEquals(ImageCompressTier.Compact, saved?.imageCompress)
            assertEquals(1280, saved?.imageCompress?.maxEdge)
            assertEquals(60, saved?.imageCompress?.webpQuality)
            assertEquals("example-owner", saved?.owner)
            assertEquals("example-app", saved?.repo)
        }
    }

    @Test
    fun imageHostFieldsFollowTheChosenStoreAndHideSecrets() {
        var saved: BlogSettings? = null
        rule.setContent {
            MobWriterTheme {
                SetupScreen(
                    initial = BlogSettings(
                        owner = "example-owner",
                        repo = "example-app",
                        token = "token",
                        imageHost = ImageHostSettings(
                            store = ImageStore.S3,
                            endpoint = "https://storage.example",
                            region = "lab",
                            bucket = "photos",
                            objectPrefix = "blog",
                            accessKey = "test-access-key-991",
                            secretKey = "test-secret-key-991",
                            publicPrefix = "https://public.example/files",
                        ),
                    ),
                    onSave = { saved = it },
                    onClose = {},
                )
            }
        }
        rule.onNodeWithText("test-secret-key-991").assertDoesNotExist()
        rule.onNodeWithText("test-access-key-991").assertDoesNotExist()
        rule.onNodeWithText("接口地址").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("公开访问前缀").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("公开地址模板").assertDoesNotExist()
        rule.onNodeWithContentDescription("保存").performClick()
        rule.runOnIdle {
            assertEquals(ImageStore.S3, saved?.imageHost?.store)
            assertEquals("test-secret-key-991", saved?.imageHost?.secretKey)
            assertEquals("test-access-key-991", saved?.imageHost?.accessKey)
            assertEquals("https://storage.example", saved?.imageHost?.endpoint)
        }
        rule.onNodeWithText("图片仓库").performScrollTo().performClick()
        rule.onNodeWithText("公开地址模板").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("接口地址").assertDoesNotExist()
        rule.onNodeWithText("博客仓库").performScrollTo().performClick()
        rule.onNodeWithText("接口地址").assertDoesNotExist()
        rule.onNodeWithText("公开地址模板").assertDoesNotExist()
        rule.onNodeWithContentDescription("保存").performClick()
        rule.runOnIdle {
            assertEquals(ImageStore.Repository, saved?.imageHost?.store)
            assertEquals("", saved?.imageHost?.secretKey)
            assertEquals("", saved?.imageHost?.accessKey)
            assertEquals("", saved?.imageHost?.githubToken)
        }
    }

    @Test
    fun githubImageHostKeepsASeparateTokenAndWarnsAboutDelay() {
        var saved: BlogSettings? = null
        rule.setContent {
            MobWriterTheme {
                SetupScreen(
                    initial = BlogSettings(
                        owner = "example-owner",
                        repo = "example-app",
                        token = "login-token-aaa",
                        imageHost = ImageHostSettings(
                            store = ImageStore.GitHub,
                            githubOwner = "img-owner",
                            githubRepo = "img-repo",
                            publicTemplate = "https://images.example/{path}",
                            githubToken = "image-token-bbb",
                        ),
                    ),
                    onSave = { saved = it },
                    onClose = {},
                )
            }
        }
        rule.onNodeWithText("image-token-bbb").assertDoesNotExist()
        rule.onNodeWithText("login-token-aaa").assertDoesNotExist()
        rule.onNodeWithText("图片仓库令牌").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("公开镜像可能有延迟", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("保存").performClick()
        rule.runOnIdle {
            assertEquals(ImageStore.GitHub, saved?.imageHost?.store)
            assertEquals("image-token-bbb", saved?.imageHost?.githubToken)
            assertEquals("login-token-aaa", saved?.token)
        }
    }

    @Test
    fun homeKeepsTheArticleListDraftsAndWriter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val drafts = DraftStore(context)
        drafts.save("n-local", PostDocument(title = "未完成的草稿"))
        var writing = false
        var openedDraft = false
        rule.setContent {
            MobWriterTheme {
                PostListScreen(
                    blog = BlogService(
                        GitHubClient(EmptyDirectory(), "token"),
                        BlogSettings(owner = "example-owner", repo = "example-app", token = "token"),
                    ),
                    drafts = drafts,
                    onOpen = {},
                    onSearch = {},
                    onNew = { writing = true },
                    onOpenDraft = { openedDraft = true },
                    onCatalog = { _, _ -> },
                    bottomBar = { MainNavigationBar(MainTab.Home) {} },
                )
            }
        }
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodes(androidx.compose.ui.test.hasText("未完成的草稿")).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("草稿").assertIsDisplayed()
        rule.onNodeWithText("未完成的草稿").performClick()
        rule.runOnIdle { assertTrue(openedDraft) }
        rule.onAllNodesWithText("设置").assertCountEquals(0)
        rule.onNodeWithContentDescription("写文章").performClick()
        rule.runOnIdle { assertTrue(writing) }
        rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).assertCountEquals(2)
    }

    @Test
    fun articleTagsCombineAndCanBeRemovedOrCleared() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val drafts = DraftStore(context, "tag-test")
        val settings = BlogSettings(owner = "example-owner", repo = "example-app", token = "token")
        val first = PostSummary("source/_posts/first.md", "first-sha", "图像笔记", "2025-11-20", listOf("渲染", "图像"), emptyList())
        val second = PostSummary("source/_posts/second.md", "second-sha", "渲染笔记", "2025-11-19", listOf("渲染"), emptyList())
        val posts = listOf(first, second)
        drafts.saveCatalog("${settings.owner}/${settings.repo}@${settings.branch}:${settings.postsPath}", posts)
        val entries = posts.joinToString(",", "[", "]") {
            """{"name":"${it.path.substringAfterLast('/')}","type":"file","path":"${it.path}","sha":"${it.sha}"}"""
        }
        val blog = BlogService(GitHubClient({ HttpResponse(200, entries.toByteArray()) }, "token"), settings)
        rule.setContent {
            MobWriterTheme {
                PostListScreen(blog, drafts, onOpen = {}, onSearch = {}, onNew = {}, onOpenDraft = {}, bottomBar = {})
            }
        }
        rule.waitUntil(timeoutMillis = 5_000) {
            rule.onAllNodesWithText("图像笔记").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onAllNodesWithText("#渲染").onFirst().performClick()
        rule.onNodeWithText("#图像").performClick()
        rule.onNodeWithText("图像笔记").assertIsDisplayed()
        rule.onNodeWithText("渲染笔记").assertDoesNotExist()
        rule.onNode(SemanticsMatcher("remove render tag") {
            it.config.getOrNull(SemanticsActions.OnClick)?.label == "移除标签 渲染"
        }).performClick()
        rule.onNodeWithText("清空标签").performClick()
        rule.onNodeWithText("清空标签").assertDoesNotExist()
        rule.onNodeWithText("渲染笔记").assertIsDisplayed()
    }
}

private class EmptyDirectory : HttpTransport {
    override fun execute(request: HttpRequest): HttpResponse = HttpResponse(200, "[]".toByteArray())
}
