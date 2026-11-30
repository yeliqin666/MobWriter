package dev.mobwriter.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkupFieldTest {
    @Test
    fun htmlIsRenderedInTheEditorAndHighlightedInSource() {
        val raw = AnnotatedString("前<u>底线</u>后")
        val styles = MarkdownVisualTransformation(Color.Red, Color.Green, Color.Gray, Color.White)

        val rendered = styles.filter(raw)
        assertEquals("前底线后", rendered.text.text)
        assertEquals(TextDecoration.Underline, rendered.text.spanStyles.single().item.textDecoration)

        val source = SourceMarkupTransformation(Color.Gray, styles).filter(raw)
        assertEquals(raw.text, source.text.text)
        assertSame(OffsetMapping.Identity, source.offsetMapping)
        assertEquals(
            listOf("<u>", "</u>"),
            source.text.spanStyles.filter { it.item.color == Color.Green }.map { raw.text.substring(it.start, it.end) },
        )
        assertTrue(source.text.spanStyles.any { it.item.textDecoration == TextDecoration.Underline && it.start == 4 && it.end == 6 })
    }
}
