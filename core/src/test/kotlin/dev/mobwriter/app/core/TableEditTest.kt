package dev.mobwriter.app.core

import dev.mobwriter.app.core.markdown.PostCodec
import dev.mobwriter.app.core.markdown.TableEdit
import dev.mobwriter.app.core.markdown.escapeTableCell
import dev.mobwriter.app.core.markdown.parseBlocks
import dev.mobwriter.app.core.markdown.serializeBlocks
import dev.mobwriter.app.core.markdown.tableDisplayWidth
import dev.mobwriter.app.core.model.Align
import dev.mobwriter.app.core.model.Block
import dev.mobwriter.app.core.model.PostDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.Node
import org.commonmark.parser.Parser

class TableEditTest {
    @Test
    fun parsesAlignmentsAndRoundTripsANeatTable() {
        val source = """
            | 名 | 值 | 注 |
            | :--- | ---: | :---: |
            | 速度 | 1 | 居中 |
        """.trimIndent()
        val table = parseBlocks(source).single() as Block.Table
        assertEquals(listOf("名", "值", "注"), table.header)
        assertEquals(listOf(Align.Left, Align.Right, Align.Center), table.aligns)
        assertEquals(listOf(listOf("速度", "1", "居中")), table.rows)
        assertTrue(table.headerRow)

        val rendered = serializeBlocks(listOf(table))
        assertEquals(
            """
            | 名   |   值 |  注   |
            | ---- | ---: | :---: |
            | 速度 |    1 | 居中  |
            """.trimIndent() + "\n",
            rendered,
        )
        assertEquals(table, parseBlocks(rendered).single())
        assertTrue(rendered.lines().filter { it.isNotEmpty() }.map { tableDisplayWidth(it) }.distinct().size == 1)
        assertGfm(rendered)
    }

    @Test
    fun padsAsciiColumnsAndKeepsCenterAlignment() {
        val table = Block.Table(
            header = listOf("a", "bb", "c"),
            aligns = listOf(Align.Left, Align.Right, Align.Center),
            rows = listOf(listOf("cc", "d", "ee")),
        )
        val rendered = serializeBlocks(listOf(table))
        assertEquals(
            """
            | a   |   bb |   c   |
            | --- | ---: | :---: |
            | cc  |    d |  ee   |
            """.trimIndent() + "\n",
            rendered,
        )
        assertEquals(1, rendered.trimEnd().lines().map { it.length }.distinct().size)
        val wide = Block.Table(
            header = listOf("甲", "乙", "丙"),
            aligns = listOf(Align.Left, Align.Center, Align.Right),
            rows = listOf(listOf("一", "二二", "三")),
        )
        val pretty = serializeBlocks(listOf(wide))
        assertEquals(
            """
            | 甲  |  乙   |   丙 |
            | --- | :---: | ---: |
            | 一  | 二二  |   三 |
            """.trimIndent() + "\n",
            pretty,
        )
        assertEquals(wide, parseBlocks(pretty).single())
        assertGfm(pretty)
    }

    @Test
    fun headerToggleStillWritesTheExistingHeader() {
        val table = Block.Table(
            header = listOf("名", "值"),
            aligns = listOf(Align.Left, Align.Right),
            rows = listOf(listOf("速度", "1")),
        )
        val hidden = TableEdit.toggleHeader(table)
        assertFalse(hidden.headerRow)
        assertEquals(table.header, hidden.header)
        assertEquals(table.rows, hidden.rows)
        assertEquals(table.aligns, hidden.aligns)
        assertEquals(serializeBlocks(listOf(table)), serializeBlocks(listOf(hidden)))

        val again = parseBlocks(serializeBlocks(listOf(hidden))).single() as Block.Table
        assertEquals(listOf("名", "值"), again.header)
        assertEquals(listOf(listOf("速度", "1")), again.rows)
        assertEquals(listOf(Align.Left, Align.Right), again.aligns)
        assertTrue(again.headerRow)
        assertEquals(table, TableEdit.toggleHeader(hidden))
        assertGfm(serializeBlocks(listOf(hidden)))
    }

    @Test
    fun blankHeaderRowIsPreserved() {
        val source = """
            |  |  |
            | --- | --- |
            | a | b |
        """.trimIndent()
        val table = parseBlocks(source).single() as Block.Table
        assertTrue(table.headerRow)
        assertEquals(listOf("", ""), table.header)
        assertEquals(listOf(listOf("a", "b")), table.rows)
        val again = parseBlocks(serializeBlocks(listOf(table))).single() as Block.Table
        assertEquals(table.header, again.header)
        assertEquals(table.rows, again.rows)
        assertTrue(again.headerRow)
        val onlyHeader = parseBlocks("|  |  |\n| --- | --- |").single() as Block.Table
        assertTrue(onlyHeader.headerRow)
        assertEquals(listOf("", ""), onlyHeader.header)
        assertEquals(onlyHeader, parseBlocks(serializeBlocks(listOf(onlyHeader))).single())
    }

    @Test
    fun escapedPipesAndBackslashesStayInsideCells() {
        val source = """
            | a \| b | c\\d |
            | --- | --- |
            | e | f |
        """.trimIndent()
        val table = parseBlocks(source).single() as Block.Table
        assertEquals(listOf("a | b", "c\\d"), table.header)
        val again = parseBlocks(serializeBlocks(listOf(table))).single()
        assertEquals(table, again)
        assertEquals("a\\|b", escapeTableCell("a|b"))
    }

    @Test
    fun aPipeLineWithoutASeparatorStaysAParagraph() {
        val blocks = parseBlocks("| just a line |\n\nnext")
        assertIs<Block.Paragraph>(blocks[0])
        assertTrue(blocks.none { it is Block.Table })
    }

    @Test
    fun addsRemovesAndReordersRowsAndColumns() {
        val table = Block.Table(
            header = listOf("A", "B"),
            aligns = listOf(Align.Left, Align.Right),
            rows = listOf(listOf("1", "2"), listOf("3", "4")),
        )

        val inserted = TableEdit.addRow(table, at = 1)
        assertEquals(listOf("A", "B"), inserted.header)
        assertEquals(listOf(listOf("", ""), listOf("1", "2"), listOf("3", "4")), inserted.rows)

        val withoutHeader = TableEdit.removeRow(table, 0)
        assertEquals(listOf("1", "2"), withoutHeader.header)
        assertEquals(listOf(listOf("3", "4")), withoutHeader.rows)
        assertEquals(listOf(Align.Left, Align.Right), withoutHeader.aligns)

        val movedRow = TableEdit.moveRow(table, 0, 2)
        assertEquals(listOf("1", "2"), movedRow.header)
        assertEquals(listOf(listOf("3", "4"), listOf("A", "B")), movedRow.rows)

        val movedColumn = TableEdit.moveColumn(table, 1, 0)
        assertEquals(listOf("B", "A"), movedColumn.header)
        assertEquals(listOf(Align.Right, Align.Left), movedColumn.aligns)
        assertEquals(listOf(listOf("2", "1"), listOf("4", "3")), movedColumn.rows)

        val addedColumn = TableEdit.addColumn(table, at = 0)
        assertEquals(listOf("", "A", "B"), addedColumn.header)
        assertEquals(listOf(Align.Left, Align.Left, Align.Right), addedColumn.aligns)
        assertEquals(listOf(listOf("", "1", "2"), listOf("", "3", "4")), addedColumn.rows)

        val removedColumn = TableEdit.removeColumn(table, 1)
        assertEquals(listOf("A"), removedColumn.header)
        assertEquals(listOf(Align.Left), removedColumn.aligns)
        assertEquals(listOf(listOf("1"), listOf("3")), removedColumn.rows)

        val headerOnly = Block.Table(listOf("A", "B"), listOf(Align.Left, Align.Right), emptyList())
        assertEquals(headerOnly, TableEdit.removeRow(headerOnly, 0))
        val lone = Block.Table(listOf("A"), listOf(Align.Left), emptyList())
        assertEquals(lone, TableEdit.removeRow(lone, 0))
        assertEquals(lone, TableEdit.removeColumn(lone, 0))
    }

    @Test
    fun setAlignAndCellEditsKeepTheGridRectangular() {
        val table = Block.Table(
            header = listOf("A"),
            aligns = listOf(Align.Left),
            rows = listOf(listOf("1")),
        )
        val centered = TableEdit.setAlign(table, 0, Align.Center)
        assertEquals(listOf(Align.Center), centered.aligns)
        assertEquals(Align.Right, TableEdit.cycleAlign(centered, 0).aligns.single())
        assertEquals(table, TableEdit.setAlign(table, 3, Align.Right))

        val edited = TableEdit.setCell(table, 1, 0, "改")
        assertEquals("改", edited.rows.single().single())
        val grown = TableEdit.addColumn(table)
        val filled = TableEdit.setCell(grown, 0, 1, "B")
        assertEquals(listOf("A", "B"), filled.header)
        assertEquals(listOf("1", ""), filled.rows.single())
    }

    @Test
    fun cellIndexRoundTripsIntoTheEditedCell() {
        val table = Block.Table(
            header = listOf("A", "B"),
            aligns = listOf(Align.Left, Align.Left),
            rows = listOf(listOf("1", "2")),
        )
        val item = TableEdit.cellItem(1, 1)
        assertEquals(1, TableEdit.cellRow(item))
        assertEquals(1, TableEdit.cellColumn(item))
        assertEquals("2", TableEdit.cellText(table, item))
        assertEquals(null, TableEdit.cellText(table, TableEdit.cellItem(4, 0)))
        val formula = "${'$'}x^2${'$'}"
        val edited = TableEdit.withCellText(table, item, formula)
        assertEquals(formula, TableEdit.cellText(edited, item))
        assertEquals(listOf("A", "B"), edited.header)
        assertEquals(table, TableEdit.withCellText(table, -1, "nope"))
    }

    @Test
    fun createUsesTheRequestedSizeIncludingTheHeader() {
        val table = TableEdit.create(3, 2)
        assertTrue(table.headerRow)
        assertEquals(listOf("", ""), table.header)
        assertEquals(2, table.rows.size)
        assertEquals(2, TableEdit.columnCount(table))
        assertEquals(List(2) { Align.Left }, table.aligns)
        val minimal = TableEdit.create(0, 0)
        assertEquals(1, minimal.header.size)
        assertTrue(minimal.rows.isEmpty())
        val rendered = serializeBlocks(listOf(table))
        assertFalse(rendered.contains("\u200B"))
        assertEquals(table, parseBlocks(rendered).single())
        assertGfm(rendered)
        val hidden = TableEdit.toggleHeader(table)
        assertEquals(table.header, hidden.header)
        assertEquals(table.rows, hidden.rows)
        assertEquals(rendered, serializeBlocks(listOf(hidden)))
        assertEquals(table, parseBlocks(serializeBlocks(listOf(hidden))).single())
        val document = PostCodec.parse(PostCodec.render(PostDocument(blocks = listOf(table))))
        assertEquals(table, document.blocks.single())
    }

    private fun assertGfm(markdown: String) {
        val parser = Parser.builder().extensions(listOf(TablesExtension.create())).build()
        assertTrue(hasTable(parser.parse(markdown)), markdown)
    }

    private fun hasTable(node: Node): Boolean {
        var current = node.firstChild
        while (current != null) {
            if (current is TableBlock || hasTable(current)) return true
            current = current.next
        }
        return false
    }
}
