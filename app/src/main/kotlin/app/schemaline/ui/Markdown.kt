package app.schemaline.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** A paragraph of Markdown. [level] is the size of a heading or the depth of a list. */
class Paragraph(val sort: Sort, val text: String, val level: Int = 0) {
    enum class Sort { TEXT, HEADING, ITEM, QUOTE, CODE, LINE }
}

private val HEADING = Regex("^(#{1,6})\\s+(.*?)\\s*#*$")
private val ITEM = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)$")

// shortcut: tables, pictures and HTML in text cells stay as they are written; add them when somebody's notebooks need them.
/** Takes Markdown apart into the paragraphs that notes are usually made of. */
fun paragraphs(markdown: String): List<Paragraph> {
    val found = ArrayList<Paragraph>()
    val open = ArrayList<String>()
    fun close() {
        if (open.isNotEmpty()) found += Paragraph(Paragraph.Sort.TEXT, open.joinToString("\n"))
        open.clear()
    }
    val lines = markdown.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i++]
        val fence = line.trimStart().takeWhile { it == '`' }
        val heading = HEADING.find(line)
        val item = ITEM.find(line)
        when {
            fence.length >= 3 -> {
                close()
                val end = (i until lines.size).find { lines[it].trim().startsWith(fence) } ?: lines.size
                found += Paragraph(Paragraph.Sort.CODE, lines.subList(i, end).joinToString("\n"))
                i = end + 1
            }
            line.isBlank() -> close()
            line.trim().let { it.length >= 3 && (it.all { c -> c == '-' } || it.all { c -> c == '*' }) } -> { close(); found += Paragraph(Paragraph.Sort.LINE, "") }
            heading != null -> { close(); found += Paragraph(Paragraph.Sort.HEADING, heading.groupValues[2], heading.groupValues[1].length) }
            item != null -> {
                close()
                val (space, sign, text) = item.destructured
                found += Paragraph(Paragraph.Sort.ITEM, (if (sign[0].isDigit()) "$sign " else "•  ") + text, space.length / 2)
            }
            line.startsWith(">") -> { close(); found += Paragraph(Paragraph.Sort.QUOTE, line.drop(1).trim()) }
            else -> open += line.trimEnd()
        }
    }
    close()
    return found
}

private val INLINE = Regex("`([^`]+)`|\\*\\*(.+?)\\*\\*|__(.+?)__|\\*([^*\\s](?:[^*]*[^*\\s])?)\\*|\\b_([^_]+)_\\b|~~(.+?)~~|\\[([^]]+)]\\((https?://[^)\\s]+)\\)|(https?://[^\\s<>)]+)")

private fun inline(text: String, link: Color, back: Color): AnnotatedString = buildAnnotatedString {
    fun write(text: String) {
        var at = 0
        for (m in INLINE.findAll(text)) {
            append(text, at, m.range.first)
            at = m.range.last + 1
            val (code, bold, bold2, slanted, slanted2, struck, name, address, bare) = m.destructured
            when {
                code.isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = back)) { append(code) }
                bold.isNotEmpty() || bold2.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { write(bold + bold2) }
                slanted.isNotEmpty() || slanted2.isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { write(slanted + slanted2) }
                struck.isNotEmpty() -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { write(struck) }
                else -> withLink(LinkAnnotation.Url(address + bare, TextLinkStyles(SpanStyle(color = link, textDecoration = TextDecoration.Underline)))) { append(name.ifEmpty { bare }) }
            }
        }
        append(text, at, text.length)
    }
    write(text)
}

@Composable
fun Markdown(text: String, modifier: Modifier = Modifier) = Column(modifier, Arrangement.spacedBy(6.dp)) {
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    for (p in remember(text) { paragraphs(text) }) {
        val inline = remember(p, colors) { if (p.sort == Paragraph.Sort.CODE) AnnotatedString(p.text) else inline(p.text, colors.primary, colors.surfaceContainerHighest) }
        when (p.sort) {
            Paragraph.Sort.HEADING -> Text(inline, Modifier.padding(top = 4.dp).semantics { heading() }, style = when (p.level) { 1 -> type.headlineSmall; 2 -> type.titleLarge; else -> type.titleMedium })
            Paragraph.Sort.TEXT -> Text(inline, style = type.bodyLarge)
            Paragraph.Sort.ITEM -> Text(inline, Modifier.padding(start = (8 + 16 * p.level).dp), style = type.bodyLarge)
            Paragraph.Sort.QUOTE -> Row { Text(inline, Modifier.background(colors.surfaceContainerHigh).padding(12.dp, 4.dp), colors.onSurfaceVariant, style = type.bodyLarge) }
            Paragraph.Sort.CODE -> Text(coloured(p.text), Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.surfaceContainerHigh).horizontalScroll(rememberScrollState()).padding(12.dp, 8.dp), fontFamily = FontFamily.Monospace, style = type.bodyMedium)
            Paragraph.Sort.LINE -> HorizontalDivider(Modifier.padding(vertical = 6.dp))
        }
    }
}
