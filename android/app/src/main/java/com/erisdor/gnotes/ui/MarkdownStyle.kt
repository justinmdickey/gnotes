package com.erisdor.gnotes.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import com.erisdor.gnotes.data.TasksLogic
import com.erisdor.gnotes.data.CollapseMap

/** Light Markdown marking while typing: headings big and bold, `code` fences monospace, list/checkbox marks dim. Text length never changes. */
class MarkdownStyle(private val dim: Color, private val accent: Color) : VisualTransformation {
    /** Attachment links are drawn as their labels only; the note text keeps them. */
    override fun filter(text: AnnotatedString): TransformedText {
        val styled = annotate(text.text)
        val map = CollapseMap.of(text.text)
        if (map.spans.isEmpty()) return TransformedText(styled, OffsetMapping.Identity)
        val out = buildAnnotatedString {
            var at = 0
            for (c in map.spans) {
                append(styled.subSequence(at, c.start))
                pushStyle(SpanStyle(color = accent, fontWeight = FontWeight.Medium, textDecoration = TextDecoration.Underline)); append(c.label); pop()
                at = c.end
            }
            append(styled.subSequence(at, styled.length))
        }
        return TransformedText(out, object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = map.toDisplay(offset)
            override fun transformedToOriginal(offset: Int) = map.toOriginal(offset)
        })
    }

    fun annotate(text: String): AnnotatedString = buildAnnotatedString {
        append(text)
        var pos = 0
        var fenced = false
        for (line in text.split("\n")) {
            val end = pos + line.length
            if (line.trimStart().startsWith("```")) {
                fenced = !fenced
                addStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = dim), pos, end)
            } else if (fenced) {
                addStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = MdType.code.fontSize), pos, end)
            } else {
                val level = headingLevel(line)
                if (level > 0) {
                    val h = MdType.heading(level)
                    addStyle(SpanStyle(fontWeight = h.fontWeight, fontSize = h.fontSize), pos, end)
                    addStyle(SpanStyle(color = dim, fontWeight = FontWeight.Normal), pos, pos + level)
                } else if (line.trimStart().startsWith(">")) {
                    addStyle(SpanStyle(color = dim, fontStyle = FontStyle.Italic), pos, end)
                } else {
                    val mark = listMark(line)
                    if (mark > 0) addStyle(SpanStyle(color = accent, fontWeight = FontWeight.Bold), pos, pos + mark)
                    if (DONE.containsMatchIn(line)) addStyle(SpanStyle(color = dim, textDecoration = TextDecoration.LineThrough), pos + mark, end)
                }
                inline(line, pos)
            }
            pos = end + 1
        }
    }

    /** Spans for the marks inside one line: bold, italic, strike, code, `[[links]]`, web addresses, `#tags` and `@dates`. */
    private fun AnnotatedString.Builder.inline(line: String, pos: Int) {
        // The marks themselves (`**`, `*`, `~~`, backticks) are drawn dim so the words stand out.
        fun span(re: Regex, st: SpanStyle, mark: Int = 0) {
            for (m in re.findAll(line)) {
                val a = pos + m.range.first; val b = pos + m.range.last + 1
                addStyle(st, a, b)
                if (mark > 0 && b - a > 2 * mark) { addStyle(SpanStyle(color = dim, fontWeight = FontWeight.Normal), a, a + mark); addStyle(SpanStyle(color = dim, fontWeight = FontWeight.Normal), b - mark, b) }
            }
        }
        span(BOLD, SpanStyle(fontWeight = FontWeight.Bold), 2)
        span(ITALIC, SpanStyle(fontStyle = FontStyle.Italic), 1)
        span(STRIKE, SpanStyle(textDecoration = TextDecoration.LineThrough), 2)
        span(CODE, SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, background = dim.copy(alpha = 0.12f)), 1)
        span(WIKI, SpanStyle(color = accent))
        span(URL, SpanStyle(color = accent, textDecoration = TextDecoration.Underline))
        span(TAG, SpanStyle(color = accent))
        TasksLogic.findWhen(line)?.let { addStyle(SpanStyle(color = accent), pos + it.from, pos + it.to) }
    }

    companion object {
        private val DONE = Regex("^\\s*[-*] \\[[xX]] ")
        private val BOLD = Regex("\\*\\*[^*\\n]+\\*\\*")
        private val ITALIC = Regex("(?<![*\\w])\\*[^*\\s][^*\\n]*\\*(?![*\\w])")
        private val STRIKE = Regex("~~[^~\\n]+~~")
        private val CODE = Regex("`[^`\\n]+`")
        private val WIKI = Regex("\\[\\[[^\\]\\n]+]]")
        private val URL = Regex("https?://[^\\s<>)\\]]+")
        private val TAG = Regex("(?<![\\p{L}\\p{N}_/])#\\p{L}[\\p{L}\\p{N}_/-]*")

        /** 1..6 for `# ` … `###### `, else 0. */
        fun headingLevel(line: String): Int {
            val n = line.takeWhile { it == '#' }.length
            return if (n in 1..6 && line.length > n && line[n] == ' ') n else 0
        }

        /** Length of a leading `- `, `* `, `- [ ] ` or `- [x] ` mark (with indent), else 0. */
        fun listMark(line: String): Int {
            val indent = line.takeWhile { it == ' ' }.length
            val rest = line.substring(indent)
            if (!(rest.startsWith("- ") || rest.startsWith("* "))) return 0
            val box = Regex("^[-*] \\[[ xX]] ").find(rest)
            return indent + (box?.value?.length ?: 2)
        }
    }
}
