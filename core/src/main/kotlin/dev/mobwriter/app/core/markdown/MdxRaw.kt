package dev.mobwriter.app.core.markdown

/**
 * 把 MDX 专有片段收成原文：开头的 import / export、独占一行或多行的 JSX，
 * 以及段落里的组件标签。这些文本按原样写回，不经过标题、列表和引用规则。
 */
internal data class MdxSpan(val text: String, val nextLine: Int)

private val importHead = Regex(
    """^import\s+(?:type\s+)?(?:['"]|\*|\{|[A-Za-z_$][\w$]*)""",
)
private val exportHead = Regex(
    """^export\s+(?:default\b|async\b|const\b|let\b|var\b|function\b|class\b|abstract\b|declare\b|interface\b|enum\b|type\b|\*\s|\{)""",
)
private val sideEffectImport = Regex(
    """^import\s+(?:type\s+)?['"][^'"]+['"]\s*;?\s*(?://[^\n]*)?\s*$""",
)
private val fromClause = Regex(
    """\bfrom\s+['"][^'"]+['"](?:\s+(?:assert|with)\s+\{[\s\S]*\})?\s*;?\s*(?://[^\n]*)?\s*$""",
)
private val componentMention = Regex("""</?([A-Z][A-Za-z0-9_$]*)""")

internal fun containsMdxComponent(text: String): Boolean =
    componentMention.findAll(text).any { match ->
        val start = match.range.first
        val previous = if (start == 0) null else text[start - 1]
        val attachedToIdentifier = previous != null &&
            (previous == '_' || previous == '$' || (previous.isLetterOrDigit() && previous.code < 128))
        !attachedToIdentifier && isComponentName(match.groupValues[1])
    }

internal fun readLeadingModule(lines: List<String>, start: Int): MdxSpan? {
    var index = start
    var any = false
    while (index < lines.size) {
        if (lines[index].isBlank()) {
            var look = index + 1
            while (look < lines.size && lines[look].isBlank()) look++
            if (!any || look >= lines.size || readStatementEnd(lines, look) == null) break
            index = look
            continue
        }
        val next = readStatementEnd(lines, index) ?: break
        any = true
        index = next
    }
    if (!any) return null
    return MdxSpan(lines.subList(start, index).joinToString("\n"), index)
}

internal fun readStandaloneJsx(lines: List<String>, start: Int): MdxSpan? {
    if (start >= lines.size) return null
    val line = lines[start]
    val column = line.indexOfFirst { !it.isWhitespace() }
    if (column < 0) return null
    val cursor = LineCursor(lines, start, column)
    val recognized = when (line[column]) {
        '{' -> readBalanced(cursor)
        '<' -> readElement(cursor)
        else -> false
    }
    if (!recognized || !onlyTrailingSpace(cursor)) return null
    return spanFrom(lines, start, cursor)
}

private fun isModuleStatement(line: String): Boolean {
    val trimmed = line.trimStart()
    return importHead.containsMatchIn(trimmed) || exportHead.containsMatchIn(trimmed)
}

private fun readStatementEnd(lines: List<String>, start: Int): Int? {
    if (start >= lines.size || !isModuleStatement(lines[start])) return null
    val cursor = LineCursor(lines, start, 0)
    var brace = 0
    var paren = 0
    var bracket = 0
    var quote: Char? = null
    var escape = false
    var blockComment = false
    val templateResume = ArrayDeque<Int>()
    fun balanced() = quote == null && !blockComment && brace == 0 && paren == 0 && bracket == 0

    while (cursor.line - start <= 200) {
        val c = cursor.peek() ?: return null
        if (c == '\n') {
            val finished = cursor.line
            cursor.next()
            if (balanced()) {
                val text = lines.subList(start, finished + 1).joinToString("\n")
                if (moduleComplete(text)) return finished + 1
                val nextLine = finished + 1
                if (nextLine >= lines.size || !moduleContinues(lines[nextLine])) return null
            }
            continue
        }
        if (blockComment) {
            cursor.next()
            if (c == '*' && cursor.peek() == '/') {
                cursor.next()
                blockComment = false
            }
            continue
        }
        if (quote != null) {
            cursor.next()
            if (escape) {
                escape = false
                continue
            }
            if (c == '\\' && quote != '`') {
                escape = true
                continue
            }
            if (quote == '`' && c == '$' && cursor.peek() == '{') {
                cursor.next()
                brace++
                templateResume.addLast(brace - 1)
                quote = null
                continue
            }
            if (c == quote) quote = null
            continue
        }
        if (c == '/' && cursor.peekAhead(1) == '/') {
            while (cursor.peek().let { it != null && it != '\n' }) cursor.next()
            continue
        }
        if (c == '/' && cursor.peekAhead(1) == '*') {
            cursor.next()
            cursor.next()
            blockComment = true
            continue
        }
        if (c == '<') {
            val mark = cursor.mark()
            if (readElement(cursor)) continue
            cursor.reset(mark)
        }
        cursor.next()
        when (c) {
            '\'', '"', '`' -> quote = c
            '{' -> brace++
            '}' -> {
                if (brace > 0) brace--
                if (templateResume.lastOrNull() == brace) {
                    templateResume.removeLast()
                    quote = '`'
                }
            }
            '(' -> paren++
            ')' -> if (paren > 0) paren--
            '[' -> bracket++
            ']' -> if (bracket > 0) bracket--
        }
    }
    return null
}

private fun moduleComplete(text: String): Boolean {
    val compact = text.trim().trimEnd(';').trim()
    return when {
        compact.startsWith("import") -> sideEffectImport.matches(compact) || fromClause.containsMatchIn(compact)
        compact.startsWith("export") -> exportComplete(compact)
        else -> false
    }
}

private fun exportComplete(text: String): Boolean {
    if (Regex("""^export\s+default$""").matches(text)) return false
    if (text.isEmpty()) return false
    val end = text.takeLast(2)
    if (end == "=>" || end == "&&" || end == "||" || end == "++" || end == "--") return false
    return text.last() !in "=,({[:.?+-|&"
}

private fun moduleContinues(line: String): Boolean {
    val trimmed = line.trimStart()
    return trimmed.startsWith("from ") ||
        trimmed.startsWith("from\"") ||
        trimmed.startsWith("from'") ||
        trimmed.startsWith("assert ") ||
        trimmed.startsWith("with ") ||
        trimmed.startsWith(".") ||
        trimmed.startsWith("<") ||
        trimmed.startsWith("{") ||
        trimmed.startsWith("(") ||
        trimmed.startsWith("[")
}

private fun isComponentName(name: String): Boolean {
    if (name.isEmpty() || !name[0].isLetter() || !name[0].isUpperCase()) return false
    return !HtmlInline.isKnownTag(name)
}

private fun readElement(cursor: LineCursor): Boolean {
    val mark = cursor.mark()
    if (cursor.peek() != '<') return false
    cursor.next()
    if (cursor.peek() == '>') {
        cursor.next()
        return readChildren(cursor, "") || fail(cursor, mark)
    }
    if (cursor.peek() == '/' || cursor.peek() == null) return fail(cursor, mark)
    val name = readJsxName(cursor)
    if (name == null || !isComponentName(name.substringBefore('.'))) return fail(cursor, mark)
    val selfClosing = readTagTail(cursor) ?: return fail(cursor, mark)
    if (selfClosing) return true
    return readChildren(cursor, name) || fail(cursor, mark)
}

private fun fail(cursor: LineCursor, mark: Pair<Int, Int>): Boolean {
    cursor.reset(mark)
    return false
}

/** @return true when the tag is self-closing, false when it opened, null when it is not a tag. */
private fun readTagTail(cursor: LineCursor): Boolean? {
    var quote: Char? = null
    var escape = false
    while (true) {
        val c = cursor.peek() ?: return null
        if (quote != null) {
            cursor.next()
            if (escape) {
                escape = false
                continue
            }
            if (c == '\\' && quote != '`') {
                escape = true
                continue
            }
            if (quote == '`' && c == '$' && cursor.peek() == '{') {
                if (!readBalanced(cursor)) return null
                continue
            }
            if (c == quote) quote = null
            continue
        }
        when (c) {
            '\'', '"', '`' -> {
                quote = c
                cursor.next()
            }
            '{' -> if (!readBalanced(cursor)) return null
            '/' -> {
                val mark = cursor.mark()
                cursor.next()
                if (cursor.peek() == '>') {
                    cursor.next()
                    return true
                }
                cursor.reset(mark)
                cursor.next()
            }
            '>' -> {
                cursor.next()
                return false
            }
            else -> cursor.next()
        }
    }
}

private fun readChildren(cursor: LineCursor, name: String): Boolean {
    var guard = 0
    while (guard++ < 100_000) {
        when (val c = cursor.peek()) {
            null -> return false
            '{' -> if (!readBalanced(cursor)) return false
            '<' -> {
                val mark = cursor.mark()
                if (consumeClose(cursor, name)) return true
                cursor.reset(mark)
                if (!readElement(cursor)) cursor.next()
            }
            else -> cursor.next()
        }
    }
    return false
}

private fun consumeClose(cursor: LineCursor, name: String): Boolean {
    val mark = cursor.mark()
    if (cursor.peek() != '<') return false
    cursor.next()
    if (cursor.peek() != '/') {
        cursor.reset(mark)
        return false
    }
    cursor.next()
    if (name.isEmpty()) {
        skipSpace(cursor)
        if (cursor.peek() == '>') {
            cursor.next()
            return true
        }
        cursor.reset(mark)
        return false
    }
    val got = readJsxName(cursor)
    skipSpace(cursor)
    if (got == name && cursor.peek() == '>') {
        cursor.next()
        return true
    }
    cursor.reset(mark)
    return false
}

private fun readBalanced(cursor: LineCursor): Boolean {
    if (cursor.peek() != '{') return false
    val mark = cursor.mark()
    cursor.next()
    var depth = 1
    var quote: Char? = null
    var escape = false
    var blockComment = false
    val templateResume = ArrayDeque<Int>()
    var guard = 0
    while (depth > 0 && guard++ < 100_000) {
        val c = cursor.peek() ?: return fail(cursor, mark)
        if (c == '\n') {
            cursor.next()
            continue
        }
        if (blockComment) {
            cursor.next()
            if (c == '*' && cursor.peek() == '/') {
                cursor.next()
                blockComment = false
            }
            continue
        }
        if (quote != null) {
            cursor.next()
            if (escape) {
                escape = false
                continue
            }
            if (c == '\\' && quote != '`') {
                escape = true
                continue
            }
            if (quote == '`' && c == '$' && cursor.peek() == '{') {
                cursor.next()
                depth++
                templateResume.addLast(depth - 1)
                quote = null
                continue
            }
            if (c == quote) quote = null
            continue
        }
        if (c == '/' && cursor.peekAhead(1) == '/') {
            while (cursor.peek().let { it != null && it != '\n' }) cursor.next()
            continue
        }
        if (c == '/' && cursor.peekAhead(1) == '*') {
            cursor.next()
            cursor.next()
            blockComment = true
            continue
        }
        cursor.next()
        when (c) {
            '\'', '"', '`' -> quote = c
            '{' -> depth++
            '}' -> {
                depth--
                if (depth > 0 && templateResume.lastOrNull() == depth) {
                    templateResume.removeLast()
                    quote = '`'
                }
            }
        }
    }
    return if (depth == 0) true else fail(cursor, mark)
}

private fun readJsxName(cursor: LineCursor): String? {
    val head = readIdent(cursor) ?: return null
    val name = StringBuilder(head)
    while (cursor.peek() == '.') {
        val mark = cursor.mark()
        cursor.next()
        val part = readIdent(cursor)
        if (part == null) {
            cursor.reset(mark)
            break
        }
        name.append('.').append(part)
    }
    return name.toString()
}

private fun readIdent(cursor: LineCursor): String? {
    val first = cursor.peek() ?: return null
    if (!(first.isLetter() || first == '_' || first == '$')) return null
    val name = StringBuilder()
    while (true) {
        val c = cursor.peek() ?: break
        if (c.isLetterOrDigit() || c == '_' || c == '$') {
            name.append(c)
            cursor.next()
        } else {
            break
        }
    }
    return name.toString()
}

private fun skipSpace(cursor: LineCursor) {
    while (true) {
        when (cursor.peek()) {
            ' ', '\t', '\n', '\r' -> cursor.next()
            else -> return
        }
    }
}

private fun onlyTrailingSpace(cursor: LineCursor): Boolean {
    while (true) {
        when (cursor.peek()) {
            ' ', '\t', '\r' -> cursor.next()
            '\n', null -> return true
            else -> return false
        }
    }
}

private fun spanFrom(lines: List<String>, start: Int, cursor: LineCursor): MdxSpan? {
    val end = (if (cursor.column == 0) cursor.line else cursor.line + 1).coerceIn(start, lines.size)
    if (end <= start) return null
    return MdxSpan(lines.subList(start, end).joinToString("\n"), end)
}

private class LineCursor(private val lines: List<String>, var line: Int, var column: Int) {
    fun mark(): Pair<Int, Int> = line to column

    fun reset(mark: Pair<Int, Int>) {
        line = mark.first
        column = mark.second
    }

    fun peek(): Char? {
        if (line >= lines.size) return null
        if (column >= lines[line].length) return '\n'
        return lines[line][column]
    }

    fun peekAhead(offset: Int): Char? {
        var nextLine = line
        var nextColumn = column
        var left = offset
        while (left > 0) {
            if (nextLine >= lines.size) return null
            if (nextColumn >= lines[nextLine].length) {
                left--
                if (left == 0) return '\n'
                nextLine++
                nextColumn = 0
                continue
            }
            nextColumn++
            left--
        }
        if (nextLine >= lines.size) return null
        if (nextColumn >= lines[nextLine].length) return '\n'
        return lines[nextLine][nextColumn]
    }

    fun next(): Char? {
        val current = peek() ?: return null
        if (current == '\n') {
            line++
            column = 0
        } else {
            column++
        }
        return current
    }
}
