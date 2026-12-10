package com.erisdor.gnotes.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erisdor.gnotes.data.RichText

/**
 * The rich editor: draws a note's Markdown with its marks hidden. The field's value stays the untouched Markdown string; all this does is
 * choose what is painted and how offsets map, using [RichText] (tested for byte-identical round trips). Looks come from [NoteStyle], the
 * same source the reading view uses. What a text field cannot paint (round tick boxes, the quote bar, the rule, the code card) is a
 * transparent placeholder glyph here and is drawn behind the text by [noteMarks].
 */
class RichStyle(private val c: GnotesColors, private val due: (String) -> String = { it }) : VisualTransformation {
    private val ns = NoteStyle(c)

    override fun filter(text: AnnotatedString): TransformedText {
        val m = RichText.build(text.text, due)
        val d = StringBuilder(m.display)
        // Every box is a blank, box-sized placeholder: the circle is drawn over it by [noteMarks].
        for (b in m.boxes) d.setCharAt(b.ds, PLACEHOLDER)
        val out = buildAnnotatedString {
            append(d.toString())
            for (s in m.spans) addStyle(styleOf(s), s.start, s.end)
            for (b in m.boxes) addStyle(SpanStyle(letterSpacing = BOX_SPACING, fontWeight = FontWeight.Normal, textDecoration = TextDecoration.None), b.ds, b.ds + 1)
        }
        return TransformedText(out, object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = m.toDisplay(offset.coerceIn(0, text.length))
            override fun transformedToOriginal(offset: Int) = m.toOriginal(offset.coerceIn(0, m.display.length))
        })
    }

    private fun styleOf(s: RichText.Span): SpanStyle = when (s.kind) {
        RichText.Kind.Bold -> ns.bold
        RichText.Kind.Italic -> ns.italic
        RichText.Kind.Strike -> ns.strike
        RichText.Kind.Code -> ns.code
        RichText.Kind.Link, RichText.Kind.Wiki -> ns.link
        RichText.Kind.Tag -> ns.tag
        RichText.Kind.Due -> ns.due.copy(color = ns.accent, background = c.accentSoft)
        RichText.Kind.Heading -> MdType.heading(s.level).let { SpanStyle(fontWeight = it.fontWeight, fontSize = it.fontSize, color = ns.headingColor(s.level)) }
        // The reading view sets the first line like any other paragraph, so the editor does too.
        RichText.Kind.Title -> SpanStyle()
        RichText.Kind.Quote -> ns.quote
        RichText.Kind.Done -> ns.done
        RichText.Kind.Dim -> ns.marker
        RichText.Kind.Number -> ns.number
        RichText.Kind.Bar, RichText.Kind.Rule -> SpanStyle(color = Color.Transparent)
        RichText.Kind.Mono -> SpanStyle(fontFamily = FontFamily.Monospace, fontSize = MdType.code.fontSize)
        RichText.Kind.CodeBlock -> SpanStyle(fontFamily = FontFamily.Monospace, fontSize = MdType.code.fontSize)
        RichText.Kind.Table -> SpanStyle(fontFamily = FontFamily.Monospace, fontSize = MdType.code.fontSize, color = ns.dim)
    }

    companion object {
        /** An em space: as wide as its font size, so a box takes the room of the drawn circle. */
        const val PLACEHOLDER = ' '
        /** Added after the placeholder so box + two spaces take about the 31 dp the reading view gives its tick box. */
        val BOX_SPACING = 6.sp
    }
}

/** Paints, behind the editor's text, what the reading view draws as shapes: round tick boxes, quote bars, rules and code cards. */
fun Modifier.noteMarks(layout: () -> TextLayoutResult?, model: RichText.Model, c: GnotesColors): Modifier = drawBehind {
    val l = layout() ?: return@drawBehind
    val len = l.layoutInput.text.length
    fun line(off: Int) = l.getLineForOffset(off.coerceIn(0, maxOf(0, len - 1)))
    // Code cards: consecutive code lines (fences included) are one rounded card, like the reading view's.
    val code = model.spans.filter { it.kind == RichText.Kind.CodeBlock }.sortedBy { it.start }
    var gs = -1; var ge = -1
    fun card() {
        if (gs < 0) return
        val top = l.getLineTop(line(gs)); val bottom = l.getLineBottom(line(ge - 1))
        val bleed = NoteShape.codeBleed.toPx()
        drawRoundRect(c.codeBg, Offset(-bleed, top), Size(size.width + 2 * bleed, bottom - top), CornerRadius(NoteShape.codeRadius.toPx()))
    }
    for (s in code) {
        if (gs >= 0 && model.display.substring(ge, s.start).all { it == '\n' }) ge = s.end
        else { card(); gs = s.start; ge = s.end }
    }
    card()
    for (s in model.spans) when (s.kind) {
        RichText.Kind.Rule -> {
            val ln = line(s.start); val y = (l.getLineTop(ln) + l.getLineBottom(ln)) / 2f
            drawLine(c.border, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        RichText.Kind.Bar -> {
            val ln = line(s.start); val r = l.getBoundingBox(s.start)
            drawRoundRect(c.border, Offset(r.left, l.getLineTop(ln)), Size(NoteShape.quoteBar.toPx(), l.getLineBottom(ln) - l.getLineTop(ln)), CornerRadius(2.dp.toPx()))
        }
        else -> {}
    }
    for (b in model.boxes) {
        val ln = line(b.ds); val r = l.getBoundingBox(b.ds)
        val d = NoteShape.checkbox.toPx()
        val cx = r.left + d / 2f; val cy = (l.getLineTop(ln) + l.getLineBottom(ln)) / 2f + 4.dp.toPx()   // the text sits a little below the line box centre
        if (b.done) {
            drawCircle(c.accentBg, d / 2f, Offset(cx, cy))
            val k = d * 0.5f; val x0 = cx - k / 2f; val y0 = cy - k / 2f
            drawLine(c.accentFg, Offset(x0 + k * 0.08f, y0 + k * 0.55f), Offset(x0 + k * 0.4f, y0 + k * 0.88f), 2.dp.toPx(), StrokeCap.Round)
            drawLine(c.accentFg, Offset(x0 + k * 0.4f, y0 + k * 0.88f), Offset(x0 + k * 1.0f, y0 + k * 0.15f), 2.dp.toPx(), StrokeCap.Round)
        } else drawCircle(c.dimFg, d / 2f - 0.75.dp.toPx(), Offset(cx, cy), style = Stroke(1.5.dp.toPx()))
    }
}
