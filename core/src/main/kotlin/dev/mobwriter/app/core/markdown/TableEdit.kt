package dev.mobwriter.app.core.markdown

import dev.mobwriter.app.core.model.Align
import dev.mobwriter.app.core.model.Block

/**
 * 表格的行列操作。可见行从 0 起算，第 0 行始终是表头。
 * 表头开关只改变第一行的画法，不改这一行的文字，写回时表头还在。
 * 列不够的格子按空字符串补齐，删到最后一行或最后一列时保持不动。
 */
object TableEdit {
    /** 把可见行、列收成一个下标，给正文那套选区用。列数不会到这个跨度。 */
    const val CELL_STRIDE = 1024

    fun cellItem(row: Int, column: Int): Int = row * CELL_STRIDE + column

    fun cellRow(item: Int): Int = item / CELL_STRIDE

    fun cellColumn(item: Int): Int = item % CELL_STRIDE

    fun cellText(table: Block.Table, item: Int): String? {
        val row = cellRow(item)
        val column = cellColumn(item)
        val rows = visibleRows(table)
        if (row !in rows.indices || column !in 0 until columnCount(table)) return null
        return rows[row][column]
    }

    fun withCellText(table: Block.Table, item: Int, text: String): Block.Table {
        val row = cellRow(item)
        val column = cellColumn(item)
        if (cellText(table, item) == null) return table
        return setCell(table, row, column, text.replace('\n', ' ').replace('\r', ' '))
    }

    fun columnCount(table: Block.Table): Int = maxOf(
        table.header.size,
        table.rows.maxOfOrNull { it.size } ?: 0,
        table.aligns.size,
        1,
    )

    fun visibleRows(table: Block.Table): List<List<String>> {
        val width = columnCount(table)
        fun pad(cells: List<String>) = List(width) { cells.getOrElse(it) { "" } }
        return listOf(pad(table.header)) + table.rows.map(::pad)
    }

    /** [rows] 含表头。至少 1 行 1 列。 */
    fun create(rows: Int, columns: Int): Block.Table {
        val width = columns.coerceIn(1, 12)
        val height = rows.coerceIn(1, 20)
        val blank = List(width) { "" }
        return Block.Table(
            header = blank,
            aligns = List(width) { Align.Left },
            rows = List(height - 1) { blank },
            headerRow = true,
        )
    }

    fun setCell(table: Block.Table, row: Int, column: Int, text: String): Block.Table {
        val width = columnCount(table)
        val rows = visibleRows(table).map { it.toMutableList() }.toMutableList()
        if (row !in rows.indices || column !in 0 until width) return table
        if (rows[row][column] == text) return table
        rows[row][column] = text
        return write(table, rows, normalizedAligns(table), table.headerRow)
    }

    fun addRow(table: Block.Table, at: Int = visibleRows(table).size): Block.Table {
        val rows = visibleRows(table).map { it.toMutableList() }.toMutableList()
        val index = at.coerceIn(0, rows.size)
        rows.add(index, MutableList(columnCount(table)) { "" })
        return write(table, rows, normalizedAligns(table), table.headerRow)
    }

    fun removeRow(table: Block.Table, index: Int): Block.Table {
        val rows = visibleRows(table).map { it.toMutableList() }.toMutableList()
        if (rows.size <= 1 || index !in rows.indices) return table
        rows.removeAt(index)
        return write(table, rows, normalizedAligns(table), table.headerRow)
    }

    fun moveRow(table: Block.Table, from: Int, to: Int): Block.Table {
        val rows = visibleRows(table).map { it.toMutableList() }.toMutableList()
        if (from !in rows.indices || to !in rows.indices || from == to) return table
        val row = rows.removeAt(from)
        rows.add(to, row)
        return write(table, rows, normalizedAligns(table), table.headerRow)
    }

    fun addColumn(table: Block.Table, at: Int = columnCount(table)): Block.Table {
        val width = columnCount(table)
        val index = at.coerceIn(0, width)
        val aligns = normalizedAligns(table).toMutableList()
        aligns.add(index, Align.Left)
        val rows = visibleRows(table).map { row ->
            row.toMutableList().also { it.add(index, "") }
        }
        return write(table, rows, aligns, table.headerRow)
    }

    fun removeColumn(table: Block.Table, index: Int): Block.Table {
        val width = columnCount(table)
        if (width <= 1 || index !in 0 until width) return table
        val aligns = normalizedAligns(table).toMutableList()
        aligns.removeAt(index)
        val rows = visibleRows(table).map { row ->
            row.toMutableList().also { it.removeAt(index) }
        }
        return write(table, rows, aligns, table.headerRow)
    }

    fun moveColumn(table: Block.Table, from: Int, to: Int): Block.Table {
        val width = columnCount(table)
        if (from !in 0 until width || to !in 0 until width || from == to) return table
        val aligns = normalizedAligns(table).toMutableList()
        aligns.add(to, aligns.removeAt(from))
        val rows = visibleRows(table).map { row ->
            row.toMutableList().also { it.add(to, it.removeAt(from)) }
        }
        return write(table, rows, aligns, table.headerRow)
    }

    fun setAlign(table: Block.Table, column: Int, align: Align): Block.Table {
        val width = columnCount(table)
        if (column !in 0 until width) return table
        val aligns = normalizedAligns(table).toMutableList()
        if (aligns[column] == align) return table
        aligns[column] = align
        return write(table, visibleRows(table), aligns, table.headerRow)
    }

    fun cycleAlign(table: Block.Table, column: Int): Block.Table {
        val current = normalizedAligns(table).getOrElse(column) { return table }
        val next = when (current) {
            Align.Left -> Align.Center
            Align.Center -> Align.Right
            Align.Right -> Align.Left
        }
        return setAlign(table, column, next)
    }

    fun toggleHeader(table: Block.Table): Block.Table = table.copy(headerRow = !table.headerRow)

    private fun normalizedAligns(table: Block.Table): List<Align> {
        val width = columnCount(table)
        return List(width) { table.aligns.getOrElse(it) { Align.Left } }
    }

    private fun write(
        table: Block.Table,
        rows: List<List<String>>,
        aligns: List<Align>,
        headerRow: Boolean,
    ): Block.Table {
        val width = maxOf(rows.maxOfOrNull { it.size } ?: 0, aligns.size, 1)
        val padded = rows.map { cells -> List(width) { cells.getOrElse(it) { "" } } }
        val aligned = List(width) { aligns.getOrElse(it) { Align.Left } }
        val header = padded.firstOrNull() ?: List(width) { "" }
        val body = if (padded.isEmpty()) emptyList() else padded.drop(1)
        return table.copy(header = header, aligns = aligned, rows = body, headerRow = headerRow)
    }
}
