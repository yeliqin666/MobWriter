package dev.mobwriter.app.core

import dev.mobwriter.app.core.blog.BlogService
import dev.mobwriter.app.core.blog.HexoPaths
import dev.mobwriter.app.core.github.GitHubClient
import dev.mobwriter.app.core.github.HttpRequest
import dev.mobwriter.app.core.github.HttpResponse
import dev.mobwriter.app.core.github.HttpTransport
import dev.mobwriter.app.core.markdown.PostCodec
import dev.mobwriter.app.core.markdown.parseBlocks
import dev.mobwriter.app.core.markdown.serializeBlocks
import dev.mobwriter.app.core.model.Block
import dev.mobwriter.app.core.model.BlogSettings
import dev.mobwriter.app.core.model.PostDocument
import dev.mobwriter.app.core.model.SiteEngine
import java.net.URLDecoder
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MdxTest {
    @Test
    fun listsMdxNextToMarkdownAndDropsTheSuffixFromABlankTitle() {
        val seen = mutableListOf<HttpRequest>()
        val transport = HttpTransport { request ->
            seen += request
            when {
                request.url.contains("/contents/src/content/blog/hello.md") ->
                    file("---\ntitle: 你好\ndate: 2026-02-02\n---\n")
                request.url.contains("/contents/src/content/blog/note.mdx") ->
                    file("这篇没有标题\n")
                request.url.contains("/contents/src/content/_drafts/draft.mdx") ->
                    file("---\ntitle: 草稿\n---\n")
                request.url.contains("/contents/src/content/blog?") ||
                    request.url.endsWith("/contents/src/content/blog") -> HttpResponse(
                    200,
                    """[{"name":"hello.md","path":"src/content/blog/hello.md","sha":"a","type":"file"},
                        {"name":"note.mdx","path":"src/content/blog/note.mdx","sha":"b","type":"file"},
                        {"name":"skip.txt","path":"src/content/blog/skip.txt","sha":"c","type":"file"}]""".toByteArray(),
                )
                request.url.contains("/contents/src/content/_drafts") -> HttpResponse(
                    200,
                    """[{"name":"draft.mdx","path":"src/content/_drafts/draft.mdx","sha":"d","type":"file"},
                        {"name":"notes.txt","path":"src/content/_drafts/notes.txt","sha":"e","type":"file"}]""".toByteArray(),
                )
                else -> HttpResponse(404, """{"message":"Not Found"}""".toByteArray())
            }
        }
        val posts = BlogService(GitHubClient(transport, "token"), astro()).listPosts()
        val drafts = BlogService(
            GitHubClient(transport, "token"),
            astro().copy(postsPath = "src/content/_drafts"),
        ).listPosts()

        assertEquals(setOf("src/content/blog/hello.md", "src/content/blog/note.mdx"), posts.map { it.path }.toSet())
        assertEquals("你好", posts.first { it.path.endsWith(".md") }.title)
        assertEquals("note", posts.first { it.path.endsWith(".mdx") }.title)
        assertEquals(listOf("草稿"), drafts.map { it.title })
        assertTrue(seen.none { it.url.contains("skip.txt") || it.url.contains("notes.txt") })
    }

    @Test
    fun hexoListingSkipsMdx() {
        val seen = mutableListOf<HttpRequest>()
        val transport = HttpTransport { request ->
            seen += request
            when {
                request.url.contains("/contents/source/_posts/hello.md") ->
                    file("---\ntitle: 你好\n---\n")
                request.url.contains("/contents/source/_posts?") ||
                    request.url.endsWith("/contents/source/_posts") -> HttpResponse(
                    200,
                    """[{"name":"hello.md","path":"source/_posts/hello.md","sha":"a","type":"file"},
                        {"name":"note.mdx","path":"source/_posts/note.mdx","sha":"b","type":"file"}]""".toByteArray(),
                )
                else -> HttpResponse(404, """{"message":"Not Found"}""".toByteArray())
            }
        }
        val posts = BlogService(
            GitHubClient(transport, "token"),
            BlogSettings(owner = "example-owner", repo = "example-blog", branch = "main", token = "token"),
        ).listPosts()

        assertEquals(listOf("source/_posts/hello.md"), posts.map { it.path })
        assertEquals(listOf("你好"), posts.map { it.title })
        assertTrue(seen.none { it.url.contains("note.mdx") })
    }

    @Test
    fun savingKeepsMdxSuffixAndCollisionsStayMdx() {
        assertEquals("笔-记.md", HexoPaths.fileNameForTitle("笔 记"))
        assertEquals("笔-记.md", HexoPaths.fileNameFor("笔 记", ""))
        assertEquals("custom.mdx", HexoPaths.fileNameFor("标题", "custom.mdx", ".mdx"))
        assertEquals("custom.md", HexoPaths.fileNameFor("标题", "custom.mdx"))

        val kept = publish(
            astro(),
            PostDocument(path = "src/content/blog/标题.mdx", sha = "old-sha", title = "改过的标题", blocks = listOf(Block.Paragraph("正文"))),
        )
        assertEquals(listOf("src/content/blog/标题.mdx"), kept.writes)

        val moved = publish(
            astro(),
            PostDocument(path = "src/content/_drafts/标题.mdx", sha = "draft-sha", title = "标题", slug = "custom", blocks = listOf(Block.Paragraph("正文"))),
        )
        assertEquals(listOf("src/content/blog/custom.mdx"), moved.writes)

        val collision = publish(
            astro(),
            PostDocument(path = "src/content/_drafts/标题.mdx", sha = "draft-sha", title = "标题", blocks = listOf(Block.Paragraph("正文"))),
            existing = setOf("src/content/blog/标题.mdx"),
        )
        assertEquals(listOf("src/content/blog/标题-2.mdx"), collision.writes)

        val freshAstro = publish(astro(), PostDocument(title = "新文章", blocks = listOf(Block.Paragraph("正文"))))
        assertEquals(listOf("src/content/blog/新文章.md"), freshAstro.writes)

        val chosen = publish(
            astro(),
            PostDocument(title = "新文章", blocks = listOf(Block.Paragraph("正文"))),
            asMdx = true,
        )
        assertEquals(listOf("src/content/blog/新文章.mdx"), chosen.writes)

        val hexoChosen = publish(
            BlogSettings(owner = "example-owner", repo = "example-blog", branch = "main", token = "token", autoBuild = false),
            PostDocument(title = "新文章", blocks = listOf(Block.Paragraph("正文"))),
            asMdx = true,
        )
        assertEquals(listOf("source/_posts/新文章.md"), hexoChosen.writes)

        val hexoCollision = publish(
            BlogSettings(owner = "example-owner", repo = "example-blog", branch = "main", token = "token", autoBuild = false),
            PostDocument(path = "source/_drafts/标题.mdx", sha = "draft-sha", title = "标题", blocks = listOf(Block.Paragraph("正文"))),
            existing = setOf("source/_posts/标题.md"),
        )
        assertEquals(listOf("source/_posts/标题-2.md"), hexoCollision.writes)

        val freshHexo = publish(
            BlogSettings(owner = "example-owner", repo = "example-blog", branch = "main", token = "token", autoBuild = false),
            PostDocument(title = "新文章", blocks = listOf(Block.Paragraph("正文"))),
        )
        assertEquals(listOf("source/_posts/新文章.md"), freshHexo.writes)
    }

    @Test
    fun leadingImportsAndExportsStayRawIncludingMultiline() {
        val source = """
            import Foo from './Foo'
            import {
              Bar,
              Baz,
            } from './bar'

            export const items = [
              1,
              2,
            ]

            export default <Card>
            # 不是标题
            - 不是列表
            </Card>

            正文
        """.trimIndent() + "\n"
        val blocks = parseBlocks(source, mdx = true)
        assertEquals(listOf("raw", "p"), blocks.map { kind(it) })
        val raw = (blocks[0] as Block.Raw).text
        assertTrue(raw.startsWith("import Foo from './Foo'"))
        assertTrue(raw.contains("import {\n  Bar,\n  Baz,\n} from './bar'"))
        assertTrue(raw.contains("export const items = [\n  1,\n  2,\n]"))
        assertTrue(raw.contains("export default <Card>\n# 不是标题\n- 不是列表\n</Card>"))
        assertEquals("正文", (blocks[1] as Block.Paragraph).text)
        assertEquals(blocks, parseBlocks(serializeBlocks(blocks).removeSuffix("\n"), mdx = true))
        val document = PostCodec.parse("---\ntitle: 组件\n---\n$source", path = "src/content/blog/组件.mdx")
        assertEquals("组件", document.title)
        assertEquals(blocks, document.blocks)
        assertTrue(PostCodec.parse(source, path = "source/_posts/组件.md").blocks.none { it is Block.Raw })
    }

    @Test
    fun standaloneJsxAndExpressionsBypassMarkdownRules() {
        val source = """
            <Note title={a > b}>

            # 不是标题
            > 不是引用
            - 不是列表

            </Note>

            <>
            片段
            </>

            <Icons.Star />

            {frontmatter.title}

            {
              items.map((item) => item)
            }

            - 真列表
        """.trimIndent() + "\n"
        val blocks = parseBlocks(source, mdx = true)
        assertEquals(listOf("raw", "raw", "raw", "raw", "raw", "ul"), blocks.map { kind(it) })
        assertTrue((blocks[0] as Block.Raw).text.contains("# 不是标题"))
        assertTrue((blocks[0] as Block.Raw).text.contains("> 不是引用"))
        assertTrue((blocks[0] as Block.Raw).text.contains("- 不是列表"))
        assertEquals("<>\n片段\n</>", (blocks[1] as Block.Raw).text)
        assertEquals("<Icons.Star />", (blocks[2] as Block.Raw).text)
        assertEquals("{frontmatter.title}", (blocks[3] as Block.Raw).text)
        assertTrue((blocks[4] as Block.Raw).text.contains("items.map"))
        assertEquals(listOf("真列表"), (blocks[5] as Block.BulletList).items)
        assertEquals(blocks, parseBlocks(serializeBlocks(blocks), mdx = true))
        assertTrue(parseBlocks(source).any { it is Block.Heading })
    }

    @Test
    fun paragraphsWithComponentTagsStayVerbatim() {
        val source = "段落里有 <Callout>原文</Callout> 不能改尖括号。\n下一行仍是同一段 <Icon />。"
        val block = parseBlocks(source, mdx = true).single()
        val raw = assertIs<Block.Raw>(block)
        assertEquals(source, raw.text)
        val rendered = serializeBlocks(listOf(raw))
        assertTrue(rendered.contains("<Callout>原文</Callout>"))
        assertTrue(rendered.contains("<Icon />"))
        assertEquals(listOf(raw), parseBlocks(rendered, mdx = true))
        assertIs<Block.Paragraph>(parseBlocks(source).single())
        assertIs<Block.Paragraph>(PostCodec.parse(source, path = "source/_posts/note.md").blocks.single())

        val html = parseBlocks("<U class='sample'>重点</U> 和 <mark>提示</mark>", mdx = true).single()
        assertIs<Block.Paragraph>(html)
        assertIs<Block.Paragraph>(parseBlocks("泛型写成 List<String>，不是组件。", mdx = true).single())
        val later = parseBlocks("先写一句。\n\nimport Foo from './Foo'\n", mdx = true).map { kind(it) }
        assertEquals(listOf("p", "p"), later)
        val fenced = parseBlocks("```mdx\nimport x from 'y'\n<Note />\n```\n", mdx = true).single()
        val code = assertIs<Block.Code>(fenced)
        assertTrue(code.code.contains("<Note />"))
    }

    @Test
    fun hexoTemplateTagsStayOrdinaryParagraphs() {
        val source = """
            {% asset_img a.jpg 配图 %}

            {{ title }}

            正文
        """.trimIndent() + "\n"
        val blocks = PostCodec.parse(source, path = "source/_posts/note.md").blocks
        assertTrue(blocks.none { it is Block.Raw })
        assertEquals(
            listOf("{% asset_img a.jpg 配图 %}", "{{ title }}", "正文"),
            blocks.filterIsInstance<Block.Paragraph>().map { it.text },
        )
    }

    private fun kind(block: Block): String = when (block) {
        is Block.Raw -> "raw"
        is Block.Paragraph -> "p"
        is Block.BulletList -> "ul"
        is Block.Heading -> "h"
        is Block.Quote -> "q"
        else -> block::class.simpleName.orEmpty()
    }

    private fun astro() = BlogSettings(
        owner = "example-owner",
        repo = "example-blog",
        branch = "main",
        postsPath = "src/content/blog",
        engine = SiteEngine.Astro,
        token = "token",
        autoBuild = false,
    )

    private fun publish(
        settings: BlogSettings,
        document: PostDocument,
        existing: Set<String> = emptySet(),
        asMdx: Boolean = false,
    ): PublishingTransport {
        val transport = PublishingTransport(existing)
        BlogService(GitHubClient(transport, "token"), settings).publish(document, asMdx = asMdx)
        return transport
    }

    private fun file(text: String): HttpResponse {
        val encoded = Base64.getEncoder().encodeToString(text.toByteArray())
        return HttpResponse(200, """{"sha":"new","encoding":"base64","content":"$encoded"}""".toByteArray())
    }
}

private class PublishingTransport(existing: Set<String>) : HttpTransport {
    val writes = mutableListOf<String>()
    private val files = existing.associateWith { "---\ntitle: 已有\n---\n" }.toMutableMap()

    override fun execute(request: HttpRequest): HttpResponse {
        val path = URLDecoder.decode(request.url.substringAfter("/contents/").substringBefore("?"), Charsets.UTF_8)
        if (request.method == "PUT") {
            writes += path
            return HttpResponse(201, """{"content":{"sha":"written"}}""".toByteArray())
        }
        val text = files[path] ?: return HttpResponse(404, """{"message":"Not Found"}""".toByteArray())
        val encoded = Base64.getEncoder().encodeToString(text.toByteArray())
        return HttpResponse(200, """{"sha":"exists","encoding":"base64","content":"$encoded"}""".toByteArray())
    }
}
