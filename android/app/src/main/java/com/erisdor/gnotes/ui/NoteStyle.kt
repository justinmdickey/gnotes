package com.erisdor.gnotes.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The one place a note's inline looks are decided. The reading view ([inline] in MarkdownView.kt) and the rich editor ([RichStyle]) both
 * ask this for their span styles, so a change to how a tag, a bit of code or a due label looks changes both. The text sizes live in
 * [MdType] and the checkbox, bar and rule drawing in [NoteDraw]; the values come from the design tokens.
 */
class NoteStyle(val c: GnotesColors) {
    val fg get() = c.fg
    val dim get() = c.dimFg
    val accent get() = c.accent

    val bold = SpanStyle(fontWeight = MdType.bold)
    val italic = SpanStyle(fontStyle = FontStyle.Italic)
    val strike = SpanStyle(textDecoration = TextDecoration.LineThrough)
    val code = SpanStyle(fontFamily = FontFamily.Monospace, fontSize = MdType.inlineCode, background = c.codeBg)
    val link = SpanStyle(color = c.accent)
    val tag = SpanStyle(color = c.accent, background = c.accentSoft)
    /** Done task text. */
    val done = SpanStyle(color = c.dimFg, textDecoration = TextDecoration.LineThrough)
    /** Quote text: dim and upright. */
    val quote = SpanStyle(color = c.dimFg)
    /** List markers: dim; numbers a little heavier. */
    val marker = SpanStyle(color = c.dimFg)
    val number = SpanStyle(color = c.dimFg, fontWeight = MdType.bold)
    /** Level 5 and 6 headings are quieter. */
    fun headingColor(level: Int): Color = if (level > 4) c.dimFg else c.fg
    /** A due label: small and bold, on a wash chosen by how late it is (the wash is drawn as a pill by the reading view). */
    fun dueInk(tone: com.erisdor.gnotes.data.TasksLogic.Tone): Color = when (tone) {
        com.erisdor.gnotes.data.TasksLogic.Tone.Late -> c.destructive
        com.erisdor.gnotes.data.TasksLogic.Tone.Today -> c.accent
        else -> c.fg
    }
    fun dueWash(tone: com.erisdor.gnotes.data.TasksLogic.Tone): Color = when (tone) {
        com.erisdor.gnotes.data.TasksLogic.Tone.Late -> c.destructiveBg.copy(alpha = 0.16f)
        com.erisdor.gnotes.data.TasksLogic.Tone.Today -> c.accentSoft
        else -> c.buttonBg
    }
    val due get() = SpanStyle(fontWeight = MdType.bold, fontSize = MdType.pill)
}

/** Measures of the shapes a note draws itself, shared by the reading view and the editor's drawn layer. */
object NoteShape {
    val checkbox: Dp = GnotesTokens.Markdown.checkbox
    val quoteBar: Dp = 3.dp
    val codeRadius: Dp = GnotesTokens.Radius.base
    /** How far the code card reaches past the text on each side in the editor (the reading view pads its text by 14 dp). */
    val codeBleed: Dp = 8.dp
}
