package com.kotobalens.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/**
 * The small bit of Markdown the AI writes in its answers (summaries): headings, bullet and numbered lists,
 * **bold** and *italic*. Shown as formatted text, so the stars and hashes never appear on screen.
 */
object Md {
    sealed class Block {
        class Heading(val text: String) : Block()
        class Para(val text: String) : Block()
        class Item(val marker: String, val text: String, val depth: Int) : Block()
    }

    private val bullet = Regex("""^(\s*)[*\-+•]\s+(.*)$""")
    private val numbered = Regex("""^(\s*)(\d+[.)])\s+(.*)$""")
    private val heading = Regex("""^\s*#{1,6}\s+(.*?)\s*#*\s*$""")
    /** A line that is only bold, like "**Things to remember:**", reads as a heading. */
    private val boldLine = Regex("""^\s*(?:\*\*([^*]+)\*\*|__([^_]+)__)\s*$""")

    fun blocks(md: String): List<Block> {
        val out = ArrayList<Block>()
        val para = StringBuilder()
        fun flush() { if (para.isNotBlank()) out.add(Block.Para(para.toString().trim())); para.clear() }
        for (raw in md.replace("\r\n", "\n").lines()) {
            val line = raw.trimEnd()
            if (line.isBlank()) { flush(); continue }
            val h = heading.matchEntire(line) ?: boldLine.matchEntire(line)
            val bl = bullet.matchEntire(line)
            val num = numbered.matchEntire(line)
            val prev = out.lastOrNull()
            when {
                h != null -> { flush(); out.add(Block.Heading(h.groupValues.drop(1).first { it.isNotEmpty() })) }
                bl != null -> { flush(); out.add(Block.Item("•", bl.groupValues[2], bl.groupValues[1].length / 2)) }
                num != null -> { flush(); out.add(Block.Item(num.groupValues[2], num.groupValues[3], num.groupValues[1].length / 2)) }
                // A wrapped list item continues on the next, indented line
                para.isEmpty() && prev is Block.Item && raw.startsWith(" ") ->
                    out[out.size - 1] = Block.Item(prev.marker, prev.text + " " + line.trim(), prev.depth)
                else -> { if (para.isNotEmpty()) para.append(' '); para.append(line.trim()) }
            }
        }
        flush()
        return out
    }

    /** **bold**, __bold__, *italic*, _italic_ and `code` (shown plain) inside a line. */
    fun inline(text: String): AnnotatedString = buildAnnotatedString {
        var i = 0
        fun closing(marker: String, from: Int): Int {
            val j = text.indexOf(marker, from)
            return if (j > from && !text[j - 1].isWhitespace()) j else -1
        }
        while (i < text.length) {
            val c = text[i]
            val two = if (i + 1 < text.length) text.substring(i, i + 2) else ""
            if ((two == "**" || two == "__") && i + 2 < text.length && !text[i + 2].isWhitespace()) {
                val end = closing(two, i + 2)
                if (end > 0) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(inline(text.substring(i + 2, end))) }
                    i = end + 2; continue
                }
            }
            // A single * or _ is italic only when it opens a word (not "2*3" or "snake_case")
            if ((c == '*' || c == '_') && i + 1 < text.length && !text[i + 1].isWhitespace() &&
                (i == 0 || !text[i - 1].isLetterOrDigit())) {
                val end = closing(c.toString(), i + 1)
                if (end > 0 && (end + 1 >= text.length || !text[end + 1].isLetterOrDigit())) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(inline(text.substring(i + 1, end))) }
                    i = end + 1; continue
                }
            }
            if (c == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) { append(text.substring(i + 1, end)); i = end + 1; continue }
            }
            append(c); i++
        }
    }
}

/** Markdown text from the AI, shown formatted. */
@Composable
fun MarkdownText(md: String, modifier: Modifier = Modifier) {
    val blocks = remember(md) { Md.blocks(md) }
    val body = MaterialTheme.typography.bodyMedium
    Column(modifier) {
        blocks.forEachIndexed { i, b ->
            val gap = if (i == 0) 0.dp else when (b) {
                is Md.Block.Item -> if (blocks[i - 1] is Md.Block.Item) K.s4 else K.s8
                is Md.Block.Heading -> K.s16
                else -> K.s12
            }
            when (b) {
                is Md.Block.Heading -> Text(Md.inline(b.text), style = MaterialTheme.typography.titleSmall, color = K.Text,
                    modifier = Modifier.padding(top = gap))
                is Md.Block.Para -> Text(Md.inline(b.text), style = body, color = K.Text, modifier = Modifier.padding(top = gap))
                is Md.Block.Item -> Row(Modifier.padding(top = gap, start = (b.depth * 16).dp)) {
                    Text(b.marker, style = body, color = K.TextMuted, modifier = Modifier.width(if (b.marker == "•") 16.dp else 24.dp))
                    Text(Md.inline(b.text), style = body, color = K.Text, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}
