package com.erisdor.gnotes.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import com.erisdor.gnotes.data.RichText

/**
 * The rich editor: draws a note's Markdown with its marks hidden. The field's value stays the untouched Markdown string; all this does is
 * choose what is painted and how offsets map, using [RichText] (tested for byte-identical round trips).
 */
class RichStyle(private val dim: Color, private val accent: Color, private val due: (String) -> String = { it }) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val m = RichText.build(text.text, due)
        val d = StringBuilder(m.display)
        // A ticked box is the same width as an open one, so only the glyph differs.
        for (b in m.boxes) if (b.done) d.setCharAt(b.ds, '☑')
        val out = buildAnnotatedString {
            append(d.toString())
            for (s in m.spans) addStyle(styleOf(s), s.start, s.end)
            for (b in m.boxes) addStyle(SpanStyle(color = if (b.done) accent else dim, fontWeight = FontWeight.Normal, textDecoration = TextDecoration.None), b.ds, b.ds + 1)
        }
        return TransformedText(out, object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = m.toDisplay(offset.coerceIn(0, text.length))
            override fun transformedToOriginal(offset: Int) = m.toOriginal(offset.coerceIn(0, m.display.length))
        })
    }

    private fun styleOf(s: RichText.Span): SpanStyle = when (s.kind) {
        RichText.Kind.Bold -> SpanStyle(fontWeight = MdType.bold)
        RichText.Kind.Italic -> SpanStyle(fontStyle = FontStyle.Italic)
        RichText.Kind.Strike -> SpanStyle(textDecoration = TextDecoration.LineThrough)
        RichText.Kind.Code -> SpanStyle(fontFamily = FontFamily.Monospace, fontSize = MdType.inlineCode, background = dim.copy(alpha = 0.12f))
        RichText.Kind.Link, RichText.Kind.Wiki, RichText.Kind.Tag, RichText.Kind.Due -> SpanStyle(color = accent)
        RichText.Kind.Heading -> MdType.heading(s.level).let { SpanStyle(fontWeight = it.fontWeight, fontSize = it.fontSize) }
        RichText.Kind.Title -> MdType.heading(1).let { SpanStyle(fontWeight = it.fontWeight, fontSize = it.fontSize) }
        RichText.Kind.Quote -> SpanStyle(color = dim, fontStyle = FontStyle.Italic)
        RichText.Kind.Done -> SpanStyle(color = dim, textDecoration = TextDecoration.LineThrough)
        RichText.Kind.Dim -> SpanStyle(color = dim)
        RichText.Kind.Mono -> SpanStyle(fontFamily = FontFamily.Monospace, fontSize = MdType.code.fontSize)
        RichText.Kind.CodeBlock -> SpanStyle(fontFamily = FontFamily.Monospace, fontSize = MdType.code.fontSize, background = dim.copy(alpha = 0.10f))
        RichText.Kind.Table -> SpanStyle(fontFamily = FontFamily.Monospace, fontSize = MdType.code.fontSize, color = dim)
    }
}
