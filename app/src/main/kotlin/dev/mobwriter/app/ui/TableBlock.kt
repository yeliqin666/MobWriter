package dev.mobwriter.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.automirrored.outlined.FormatAlignRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material.icons.outlined.FormatAlignCenter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mobwriter.app.core.markdown.TableEdit
import dev.mobwriter.app.core.model.Align
import dev.mobwriter.app.core.model.Block
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val TableCellWidth = 148.dp
private val TableHandle = 40.dp

@Composable
internal fun MarkdownTable(
    table: Block.Table,
    style: TextStyle,
    editing: Boolean,
    onAddRow: () -> Unit = {},
    onRemoveRow: (Int) -> Unit = {},
    onMoveRow: (Int, Int) -> Unit = { _, _ -> },
    onAddColumn: () -> Unit = {},
    onRemoveColumn: (Int) -> Unit = {},
    onMoveColumn: (Int, Int) -> Unit = { _, _ -> },
    onAlign: (Int) -> Unit = {},
    onToggleHeader: () -> Unit = {},
    onEditCell: (Int, Int) -> Unit = { _, _ -> },
    onCellValue: (Int, Int, TextFieldValue) -> Unit = { _, _, _ -> },
    active: Boolean = false,
    revision: Int = 0,
    selectionStart: Int = 0,
    selectionEnd: Int = 0,
    formulas: FormulaBoard? = null,
    onLink: (String) -> Unit = {},
) {
    val rows = TableEdit.visibleRows(table)
    val columns = TableEdit.columnCount(table)
    val aligns = List(columns) { table.aligns.getOrElse(it) { Align.Left } }
    val scroll = rememberScrollState()
    var editingCell by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var draggingRow by remember { mutableStateOf<Int?>(null) }
    var draggingColumn by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(active) {
        if (!active) editingCell = null
    }
    val tools = editing && editingCell != null
    val divider = MiuixTheme.colorScheme.dividerLine
    Column(Modifier.fillMaxWidth()) {
        if (tools) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                HeaderSwitch(table.headerRow, onToggleHeader)
                TableTextButton("加一行", onAddRow)
                TableTextButton("加一列", onAddColumn)
            }
        }
        Box(Modifier.fillMaxWidth().horizontalScroll(scroll)) {
            Column {
                if (tools) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(TableHandle * 2))
                        repeat(columns) { column ->
                            Row(
                                Modifier.width(TableCellWidth),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                DragHandle(
                                    index = column,
                                    vertical = false,
                                    count = columns,
                                    label = "按住拖动这一列",
                                    onMove = onMoveColumn,
                                    onActive = { draggingColumn = it },
                                )
                                TableIconButton(alignLabel(aligns[column]), true, { onAlign(column) }, alignIcon(aligns[column]))
                                TableIconButton("删除这一列", columns > 1, { onRemoveColumn(column) }, Icons.Outlined.Close)
                            }
                        }
                    }
                }
                rows.forEachIndexed { rowIndex, cells ->
                    val header = table.headerRow && rowIndex == 0
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (tools) {
                            DragHandle(
                                index = rowIndex,
                                vertical = true,
                                count = rows.size,
                                label = "按住拖动这一行",
                                onMove = onMoveRow,
                                onActive = { draggingRow = it },
                            )
                            TableIconButton("删除这一行", rows.size > 1, { onRemoveRow(rowIndex) }, Icons.Outlined.Close)
                        }
                        cells.forEachIndexed { column, text ->
                            val dragged = draggingRow == rowIndex || draggingColumn == column
                            val ground = when {
                                dragged -> Cinnabar.copy(alpha = 0.08f)
                                header -> FormulaGround
                                else -> Color.Transparent
                            }
                            val open = editing && editingCell == rowIndex to column
                            TableCell(
                                text = text,
                                style = style,
                                align = aligns[column],
                                header = header,
                                interactive = editing,
                                open = open,
                                ground = ground,
                                divider = divider,
                                formulas = formulas,
                                onLink = onLink,
                                revision = revision,
                                selectionStart = selectionStart,
                                selectionEnd = selectionEnd,
                                onEdit = {
                                    editingCell = rowIndex to column
                                    onEditCell(rowIndex, column)
                                },
                                onText = { onCellValue(rowIndex, column, it) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TableInsertSheet(onDismiss: () -> Unit, onInsert: (Int, Int) -> Unit) {
    var rows by remember { mutableIntStateOf(3) }
    var columns by remember { mutableIntStateOf(3) }
    InkSheet(
        onDismiss = onDismiss,
        title = "插入表格",
        primary = "插入",
        onPrimary = { onInsert(rows, columns) },
    ) {
        Text("${rows} 行 × ${columns} 列", color = Ink, fontSize = uiSp(15f))
        Text("点选行数和列数，含表头", color = Muted, fontSize = uiSp(13f))
        TableSizePicker(rows, columns) { nextRows, nextColumns ->
            rows = nextRows
            columns = nextColumns
        }
    }
}

@Composable
private fun TableSizePicker(selectedRows: Int, selectedColumns: Int, onSelect: (Int, Int) -> Unit) {
    Column {
        for (row in 1..8) {
            Row {
                for (column in 1..6) {
                    val selected = row <= selectedRows && column <= selectedColumns
                    Box(
                        Modifier
                            .padding(3.dp)
                            .size(28.dp)
                            .background(
                                if (selected) Cinnabar.copy(alpha = 0.16f) else Color.Transparent,
                                RoundedCornerShape(4.dp),
                            )
                            .border(
                                1.dp,
                                if (selected) Cinnabar else Muted.copy(alpha = 0.35f),
                                RoundedCornerShape(4.dp),
                            )
                            .clickable(role = Role.Button, onClick = { onSelect(row, column) })
                            .semantics { contentDescription = "${row}行${column}列" },
                    )
                }
            }
        }
    }
}

@Composable
private fun HeaderSwitch(on: Boolean, onToggle: () -> Unit) {
    Text(
        "表头",
        color = if (on) Cinnabar else Muted,
        fontSize = uiSp(13f),
        modifier = Modifier
            .padding(end = 4.dp)
            .background(
                if (on) Cinnabar.copy(alpha = 0.12f) else Color.Transparent,
                RoundedCornerShape(8.dp),
            )
            .clickable(role = Role.Button, onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .semantics { contentDescription = if (on) "关闭表头" else "打开表头" },
    )
}

@Composable
private fun TableTextButton(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = Ink,
        fontSize = uiSp(13f),
        modifier = Modifier
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun TableIconButton(label: String, enabled: Boolean, onClick: () -> Unit, icon: ImageVector) {
    Box(
        Modifier
            .size(TableHandle)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (enabled) Muted else Muted.copy(alpha = 0.35f),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun DragHandle(
    index: Int,
    vertical: Boolean,
    count: Int,
    label: String,
    onMove: (Int, Int) -> Unit,
    onActive: (Int?) -> Unit,
) {
    val indexState = rememberUpdatedState(index)
    val countState = rememberUpdatedState(count)
    val onMoveState = rememberUpdatedState(onMove)
    val onActiveState = rememberUpdatedState(onActive)
    val threshold = with(LocalDensity.current) { 28.dp.toPx() }
    Box(
        // 长按后再拖，避免和页面纵向滚动、表格横向滚动抢手势。
        Modifier
            .size(TableHandle)
            .pointerInput(vertical) {
                var from = 0
                var delta = 0f
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        from = indexState.value
                        delta = 0f
                        onActiveState.value(from)
                    },
                    onDragEnd = { onActiveState.value(null) },
                    onDragCancel = { onActiveState.value(null) },
                    onDrag = { change, drag ->
                        change.consume()
                        delta += if (vertical) drag.y else drag.x
                        val step = when {
                            delta > threshold -> 1
                            delta < -threshold -> -1
                            else -> 0
                        }
                        if (step == 0) return@detectDragGesturesAfterLongPress
                        val to = from + step
                        if (to !in 0 until countState.value) {
                            delta = delta.coerceIn(-threshold, threshold)
                            return@detectDragGesturesAfterLongPress
                        }
                        onMoveState.value(from, to)
                        from = to
                        delta -= step * threshold
                        onActiveState.value(from)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.DragIndicator, contentDescription = label, tint = Muted, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun TableCell(
    text: String,
    style: TextStyle,
    align: Align,
    header: Boolean,
    interactive: Boolean,
    open: Boolean,
    ground: Color,
    divider: Color,
    formulas: FormulaBoard?,
    onLink: (String) -> Unit,
    revision: Int,
    selectionStart: Int,
    selectionEnd: Int,
    onEdit: () -> Unit,
    onText: (TextFieldValue) -> Unit,
) {
    val textAlign = when (align) {
        Align.Left -> TextAlign.Start
        Align.Center -> TextAlign.Center
        Align.Right -> TextAlign.End
    }
    val cellStyle = style.copy(
        textAlign = textAlign,
        fontWeight = if (header) FontWeight.Medium else FontWeight.Normal,
        color = Ink,
    )
    Box(
        Modifier
            .width(TableCellWidth)
            .heightIn(min = 44.dp)
            .border(0.5.dp, divider)
            .background(ground)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val tap = if (interactive) Modifier.tapToEdit(onEdit) else Modifier
        if (open && formulas != null) {
            FocusedTableCell(text, cellStyle, formulas, revision, selectionStart, selectionEnd, onText)
        } else if (text.isEmpty()) {
            Box(Modifier.fillMaxWidth().heightIn(min = 22.dp).then(tap))
        } else if (formulas != null) {
            InlineRich(text, cellStyle, formulas, onLink, Modifier.fillMaxWidth().then(tap))
        } else {
            Text(
                text,
                style = cellStyle,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().then(tap),
            )
        }
    }
}

@Composable
private fun FocusedTableCell(
    text: String,
    style: TextStyle,
    formulas: FormulaBoard,
    revision: Int,
    selectionStart: Int,
    selectionEnd: Int,
    onText: (TextFieldValue) -> Unit,
) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { requester.requestFocus() } }
    var field by remember {
        mutableStateOf(TextFieldValue(text, TextRange(selectionStart.coerceIn(0, text.length), selectionEnd.coerceIn(0, text.length))))
    }
    if (field.text != text) {
        val start = selectionStart.coerceIn(0, text.length)
        val end = selectionEnd.coerceIn(start, text.length)
        field = TextFieldValue(text, TextRange(start, end))
    }
    LaunchedEffect(revision) {
        val start = selectionStart.coerceIn(0, text.length)
        val end = selectionEnd.coerceIn(start, text.length)
        field = TextFieldValue(text, TextRange(start, end))
    }
    val accent = Cinnabar
    val secondary = Moss
    val quiet = Muted
    val ground = FormulaGround
    Column(Modifier.fillMaxWidth()) {
        BasicTextField(
            value = field,
            onValueChange = { next ->
                val sanitized = next.text.replace('\n', ' ').replace('\r', ' ')
                val updated = if (sanitized == next.text) next else next.copy(text = sanitized)
                field = updated
                onText(updated)
            },
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(Cinnabar),
            visualTransformation = remember(accent, secondary, quiet, ground) {
                MarkdownVisualTransformation(accent, secondary, quiet, ground)
            },
            modifier = Modifier.fillMaxWidth().focusRequester(requester),
        )
        if (text.contains('$')) {
            InlineRich(text, style, formulas, {}, Modifier.fillMaxWidth().padding(top = 4.dp))
        }
    }
}

private fun alignIcon(align: Align): ImageVector = when (align) {
    Align.Left -> Icons.AutoMirrored.Outlined.FormatAlignLeft
    Align.Center -> Icons.Outlined.FormatAlignCenter
    Align.Right -> Icons.AutoMirrored.Outlined.FormatAlignRight
}

private fun alignLabel(align: Align): String = when (align) {
    Align.Left -> "左对齐"
    Align.Center -> "居中"
    Align.Right -> "右对齐"
}

@Composable
private fun uiSp(base: Float): TextUnit = (base * LocalAppearance.current.ui.scale).sp
