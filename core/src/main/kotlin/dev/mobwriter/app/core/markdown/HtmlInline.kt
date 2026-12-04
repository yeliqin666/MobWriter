package dev.mobwriter.app.core.markdown

import java.net.URI

internal data class HtmlInlineTag(
    val name: String,
    val afterOpen: Int,
    val close: Int,
    val afterClose: Int,
    val href: String? = null,
)

internal object HtmlInline {
    val styles = mapOf(
        "u" to InlineKind.Underline,
        "ins" to InlineKind.Underline,
        "b" to InlineKind.Bold,
        "strong" to InlineKind.Bold,
        "i" to InlineKind.Italic,
        "em" to InlineKind.Italic,
        "s" to InlineKind.Strike,
        "strike" to InlineKind.Strike,
        "del" to InlineKind.Strike,
        "code" to InlineKind.Code,
        "kbd" to InlineKind.Code,
        "mark" to InlineKind.Highlight,
        "small" to InlineKind.Small,
        "sub" to InlineKind.Subscript,
        "sup" to InlineKind.Superscript,
    )
    val containers = setOf("p", "div")
    private val paired = styles.keys + containers + "a"
    private val known = paired + "br"

    /** 编辑器已经当成 HTML 的标签，不当作 MDX 组件。 */
    fun isKnownTag(name: String): Boolean = name.lowercase() in known
    private val tags = Regex("""<(/?)([a-zA-Z][a-zA-Z0-9]*)(?=[\s/>])((?:[^<>"']++|"[^"]*+"|'[^']*+')*+)>""")
    private val codeClosing = mapOf(
        "code" to Regex("""</code\s*>""", RegexOption.IGNORE_CASE),
        "kbd" to Regex("""</kbd\s*>""", RegexOption.IGNORE_CASE),
    )
    private val attributes = Regex("""\s+([^\s=/>]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?""")
    private val entities = Regex("""&(?:#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|amp|lt|gt|quot|apos|nbsp);""")

    fun tagsIn(source: String, skipCode: (Int) -> Int): Map<Int, HtmlInlineTag> {
        if ('<' !in source) return emptyMap()
        val result = mutableMapOf<Int, HtmlInlineTag>()
        val openings = ArrayDeque<Opening>()
        var index = 0
        while (index < source.length) {
            if (source[index] == '\\') {
                index += 2
                continue
            }
            if (source[index] == '`') {
                index = skipCode(index)
                continue
            }
            val match = if (source[index] == '<') tags.matchAt(source, index) else null
            if (match == null) {
                index++
                continue
            }
            val name = match.groupValues[2].lowercase()
            val after = match.range.last + 1
            val closing = match.groupValues[1].isNotEmpty()
            val body = match.groupValues[3]
            val open = openings.lastOrNull()
            if (closing && body.isBlank() && open?.name == name) {
                openings.removeLast()
                if (openings.size < 64) {
                    result[open.start] = HtmlInlineTag(name, open.after, index, after, open.href)
                }
            } else if (!closing) {
                if (name == "br") result[index] = HtmlInlineTag(name, after, after, after)
                else if (name in paired && !body.trimEnd().endsWith("/")) {
                    val closeCode = codeClosing[name]
                    if (closeCode == null) {
                        openings.addLast(Opening(name, index, after, if (name == "a") href(body) else null))
                    } else {
                        val close = closeCode.find(source, after)
                        if (close != null) {
                            result[index] = HtmlInlineTag(name, after, close.range.first, close.range.last + 1)
                            index = close.range.last + 1
                            continue
                        }
                    }
                }
            }
            index = after
        }
        return result
    }

    fun entityAt(source: String, index: Int, end: Int): Pair<String, Int>? {
        val match = entities.matchAt(source, index) ?: return null
        val after = match.range.last + 1
        if (after > end) return null
        val decoded = when (val entity = match.value.substring(1, match.value.lastIndex)) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> "\u00a0"
            else -> {
                val hex = entity.getOrNull(1)?.equals('x', ignoreCase = true) == true
                val codePoint = entity.drop(if (hex) 2 else 1).toIntOrNull(if (hex) 16 else 10)
                    ?: return null
                if (codePoint !in 1..0x10FFFF || codePoint in 0xD800..0xDFFF) return null
                String(Character.toChars(codePoint))
            }
        }
        return decoded to after
    }

    private fun href(source: String): String? {
        val attribute = attributes.findAll(source).firstOrNull { it.groupValues[1].equals("href", ignoreCase = true) }
            ?: return null
        val raw = attribute.groupValues.drop(2).firstOrNull(String::isNotEmpty) ?: return null
        val value = buildString {
            var index = 0
            while (index < raw.length) {
                val entity = if (raw[index] == '&') entityAt(raw, index, raw.length) else null
                if (entity == null) append(raw[index++])
                else {
                    append(entity.first)
                    index = entity.second
                }
            }
        }
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        return value.takeIf { uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() }
    }

    private data class Opening(val name: String, val start: Int, val after: Int, val href: String?)
}
