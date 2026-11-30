package dev.mobwriter.app.core

import dev.mobwriter.app.core.blog.ArticleHtml
import dev.mobwriter.app.core.blog.PublishedSite
import dev.mobwriter.app.core.model.Block
import kotlin.test.*

class PublishedSiteTest {
    @Test fun importReadsTheArticleNotTheMenusAndKeepsEditableMermaid() {
        val blocks = ArticleHtml.blocks("""<nav>菜单</nav><article data-mobwriter-body>
            <h2>实验</h2><p><strong>结果</strong>见<u>下图</u></p>
            <pre class="mermaid">flowchart LR
A--&gt;B</pre><img src="../images/chart.png" alt="图"></article>""", "https://example.org/blog/hello/")
        assertEquals(listOf(Block.Heading(2,"实验"), Block.Paragraph("**结果**见<u>下图</u>"),
            Block.Code("mermaid","flowchart LR\nA-->B"), Block.Image("图","https://example.org/blog/images/chart.png")), blocks)
    }

    @Test fun rejectsAnArticleOutsideTheBoundSubpath() {
        val root = PublishedSite.siteRoot("https://example.org/blog")
        assertNull(PublishedSite.articleUrl(root, "../private/"))
        assertNull(PublishedSite.articleUrl(root, "//example.net/blog/post/"))
        assertEquals("https://example.org/blog/hello/", PublishedSite.articleUrl(root, "hello/").toString())
    }
}
