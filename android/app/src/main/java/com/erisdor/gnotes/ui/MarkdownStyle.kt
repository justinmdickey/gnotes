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

/** Light Markdown marking while typing: headings big and bold, `code` fences monospace, list/checkbox marks dim. Text length never changes. */
class MarkdownStyle(private val dim: Color, private val accent: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText =
        TransformedText(annotate(text.text), OffsetMapping.Identity)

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
                addStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp), pos, end)
            } else {
                val level = headingLevel(line)
                if (level > 0) {
                    val size = when (level) { 1 -> 22.sp; 2 -> 19.sp; else -> 17.sp }
                    addStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = size), pos, end)
                } else {
                    val mark = listMark(line)
                    if (mark > 0) addStyle(SpanStyle(color = accent, fontWeight = FontWeight.Bold), pos, pos + mark)
                }
            }
            pos = end + 1
        }
    }

    companion object {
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
