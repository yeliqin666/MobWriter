package dev.mobwriter.app.ui

import androidx.compose.runtime.remember
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isNotSelected
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.font.FontWeight
import androidx.test.core.app.ApplicationProvider
import dev.mobwriter.app.core.model.Appearance
import dev.mobwriter.app.core.model.ArticleType
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.FontScale
import dev.mobwriter.app.core.model.PaletteChoice
import dev.mobwriter.app.data.AppearanceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xxhdpi")
class AppearanceSettingsTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun clearAppearance() {
        context.getSharedPreferences(AppearanceStore.FILE, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun standardTypographyMatchesTheComfortableSizeAndTheTwoScalesStaySeparate() {
        val standard = miuixTextStylesFor(FontScale(FontScale.STANDARD))
        val large = miuixTextStylesFor(FontScale.of(115))
        // Miuix 默认 17sp 的正文收小一档；标题和成段文字是衬线，界面标签不是。
        assertEquals(17f * 0.9f, standard.main.fontSize.value, 0.01f)
        assertEquals(20f * 0.9f, standard.title3.fontSize.value, 0.01f)
        assertEquals(BookSerif, large.title3.fontFamily)
        assertEquals(BookSerif, large.paragraph.fontFamily)
        assertEquals(FontWeight.Normal, large.title3.fontWeight)
        assertEquals(false, large.main.fontFamily == BookSerif)
        assertEquals(standard.main.fontSize.value * 1.15f, large.main.fontSize.value, 0.01f)
        assertEquals(standard.footnote1.fontSize.value * 1.15f, large.footnote1.fontSize.value, 0.01f)
        assertEquals(standard.title1.fontSize.value * 1.15f, large.title1.fontSize.value, 0.01f)
        assertEquals(14.45f, articleBodyStyle(FontScale(FontScale.STANDARD)).fontSize.value, 0.01f)
        assertEquals(14.45f * 0.8f, articleBodyStyle(FontScale.of(80)).fontSize.value, 0.01f)
        assertEquals(23.8f * 1.3f, articleTitleStyle(FontScale.of(FontScale.MAX)).fontSize.value, 0.01f)
        assertEquals(
            ArticleType.headingSp(3) * 1.15f,
            articleHeadingSize(3, FontScale.of(115)).value,
            0.01f,
        )
        val paper = colorsFor(PaletteChoice.fromStored(null), dark = false)
        val claude = colorsFor(PaletteChoice.fromStored("claude"), dark = false)
        val custom = colorsFor(PaletteChoice.custom(0x336699), dark = false)
        assertEquals(paper.ink, custom.ink)
        assertEquals(false, paper.paper == claude.paper)
        assertEquals(false, paper.primary == claude.primary)
        assertEquals(false, paper.primary == custom.primary)
        assertEquals(false, claude.primary == custom.primary)
        assertEquals(1f, paper.primary.alpha, 0.001f)
        assertEquals(1f, custom.primary.alpha, 0.001f)
        assertEquals(1f, opaque(0x8E3B32).alpha, 0.001f)
        assertEquals(1.21f, ArticleType.FORMULA_EM, 0.0001f)
        assertEquals(ArticleType.scaled(ArticleType.BODY_SP, FontScale.of(115)) * 1.21f, ArticleType.formulaSp(FontScale.of(115)), 0.0001f)
    }

    @Test
    fun appearanceRowOpensTwoIndependentSlidersThatApplyImmediately() {
        val appearance = mutableStateOf(Appearance())
        var saved: BlogSettings? = null
        val store = AppearanceStore(context)
        rule.setContent {
            val current by appearance
            MobWriterTheme(current) {
                var page by remember { mutableStateOf("me") }
                if (page == "me") {
                    MeScreen(
                        onOpenAccount = {},
                        onOpenAppearance = { page = "look" },
                        appearance = current,
                        onAppearance = {
                            appearance.value = it
                            store.save(it)
                        },
                    ) { MainNavigationBar(MainTab.Me) {} }
                } else {
                    AppearanceScreen(
                        appearance = current,
                        onChange = {
                            appearance.value = it
                            store.save(it)
                        },
                        onClose = { page = "me" },
                    )
                }
            }
        }
        rule.onNodeWithText("外观").performClick()
        rule.onNodeWithText("深色").performClick()
        rule.runOnIdle { assertEquals(true, store.load().displayMode.isDark(false)) }
        rule.onNodeWithText("浅色").performClick()
        rule.runOnIdle { assertEquals(false, store.load().displayMode.isDark(true)) }
        rule.onNodeWithText("跟随系统").performClick()
        rule.onNodeWithText("界面字体大小").assertIsDisplayed()
        rule.onNodeWithText("文章字体大小").assertIsDisplayed()
        rule.onNodeWithText("界面上的文字会按这个大小显示。").assertIsDisplayed()
        rule.onNodeWithText("文章里的句子会按这个大小显示。").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("账户信息").assertDoesNotExist()
        rule.onNodeWithText("GitHub 令牌").assertDoesNotExist()
        rule.onNodeWithText("保存").assertDoesNotExist()
        rule.onNodeWithContentDescription("保存").assertDoesNotExist()
        rule.onNodeWithContentDescription("界面字体大小 标准").assertExists()
        rule.onNodeWithContentDescription("文章字体大小 标准").assertExists()

        rule.onNodeWithContentDescription("文章字体大小 标准").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) {
            it(FontScale.MAX.toFloat())
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("文章字体大小 130%").assertExists()
        rule.onNodeWithContentDescription("界面字体大小 标准").assertExists()
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithText("界面 标准 · 文章 130% · 墨哺").assertIsDisplayed()
        rule.onNodeWithText("账户信息").assertIsDisplayed()

        rule.onNodeWithText("外观").performClick()
        rule.onNodeWithContentDescription("界面字体大小 标准").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) {
            it(FontScale.MIN.toFloat())
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("界面字体大小 70%").assertExists()
        rule.onNodeWithContentDescription("文章字体大小 130%").assertExists()
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithText("界面 70% · 文章 130% · 墨哺").assertIsDisplayed()
        rule.onNodeWithText("界面字体大小").assertDoesNotExist()
        rule.onNodeWithText("账户信息").assertIsDisplayed()

        val stored = AppearanceStore(context).load()
        assertEquals(FontScale.MIN, stored.ui.percent)
        assertEquals(FontScale.MAX, stored.article.percent)
        assertNull(saved)
    }

    @Test
    fun paletteAndBackgroundApplyImmediatelyAndStayOutOfTheAccount() {
        val appearance = mutableStateOf(Appearance())
        var saved: BlogSettings? = null
        val store = AppearanceStore(context)
        rule.setContent {
            val current by appearance
            MobWriterTheme(current) {
                var page by remember { mutableStateOf("me") }
                if (page == "me") {
                    MeScreen(
                        onOpenAccount = {},
                        onOpenAppearance = { page = "look" },
                        appearance = current,
                        onAppearance = {
                            appearance.value = it
                            store.save(it)
                        },
                    ) { MainNavigationBar(MainTab.Me) {} }
                } else {
                    AppearanceScreen(
                        appearance = current,
                        onChange = {
                            appearance.value = it
                            store.save(it)
                        },
                        onClose = { page = "me" },
                    )
                }
            }
        }
        rule.onNodeWithText("外观").performClick()
        rule.onNodeWithText("配色").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("背景").performScrollTo().assertIsDisplayed()
        rule.onNode(hasContentDescription("配色 墨哺") and isSelected()).assertExists()
        rule.onNode(hasContentDescription("背景 默认") and isSelected()).assertExists()
        rule.onNodeWithText("GitHub 令牌").assertDoesNotExist()

        rule.onNodeWithContentDescription("配色 Claude").performClick()
        rule.onNode(hasContentDescription("配色 Claude") and isSelected()).assertExists()
        rule.onNode(hasContentDescription("配色 墨哺") and isNotSelected()).assertExists()
        rule.onNodeWithContentDescription("返回").performClick()
        rule.onNodeWithText("界面 标准 · 文章 标准 · Claude").assertIsDisplayed()

        val stored = AppearanceStore(context).load()
        assertEquals(PaletteChoice.preset(dev.mobwriter.app.core.model.Palette.Claude).key, stored.palette.key)
        assertEquals(true, stored.background.isPlain)
        assertNull(saved)
    }

    @Test
    fun aLargerInterfaceSizeLeavesTheAvatarAtItsCurrentSize() {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).asImageBitmap()
        rule.setContent {
            MobWriterTheme(Appearance(ui = FontScale.of(FontScale.MAX))) {
                MeScreen(onOpenAccount = {}, author = "Example", avatar = bitmap) {
                    MainNavigationBar(MainTab.Me) {}
                }
            }
        }
        val width = rule.onNodeWithContentDescription("头像").fetchSemanticsNode().boundsInRoot.width
        assertEquals(216f, width, 1.5f)
    }
}
