package com.erisdor.gnotes.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Colours come from the theme: no Color.Black/White or 0xFF literals in screen code. */
class NoHardcodedColorTest {
    private val root = listOf("app/src/main/java", "src/main/java").map { File(it, "com/erisdor/gnotes") }.first { it.exists() }
    // Theme definitions, the generated tokens, and vector artwork (which strokes in a placeholder colour that is tinted at draw time).
    private val exempt = setOf("Theme.kt", "Tokens.kt", "AccentColor.kt", "Icons.kt", "WebIcons.kt", "NotebookTreeView.kt", "GnotesWidget.kt")
    private val bad = Regex("""Color\.(Black|White)\b|Color\(0x[0-9A-Fa-f]{6,8}\)|0xFF[0-9A-Fa-f]{6}""")

    @Test fun noLiteralsOutsideThemeFiles() {
        val hits = root.walkTopDown().filter { it.extension == "kt" && it.name !in exempt }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, l -> if (!l.trimStart().startsWith("//") && bad.containsMatchIn(l)) "${f.name}:${i + 1}: ${l.trim()}" else null }
        }.toList()
        assertTrue("Literal colours:\n" + hits.joinToString("\n"), hits.isEmpty())
    }
}
