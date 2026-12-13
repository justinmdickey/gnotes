package com.erisdor.gnotes.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * The web app's icon set (web/src/lib/icons.ts), stroked paths on a 16px grid, 1.5 round strokes, inside 2.5-13.5.
 * Generated from that file's `stroked` table so Android and web draw the same shapes; look icons up with [GIcon].
 */
object GIcon {
    private val cache = HashMap<String, ImageVector>()

    operator fun get(name: String): ImageVector = cache.getOrPut(name) {
        val d = PATHS[name] ?: error("no icon named $name")
        val nodes = PathParser().parsePathString(d).toNodes()
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 16f, 16f)
        if (name in FILLED) b.addPath(pathData = nodes, fill = SolidColor(Color.Black))
        else b.addPath(pathData = nodes, fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.5f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        b.build()
    }

    val names: Set<String> get() = PATHS.keys

    /** The icons the web file marks `filled`: drawn solid, not stroked. */
    private val FILLED = setOf("person", "star_filled")

    private val PATHS = mapOf(
        "person" to "M8 2.25a2.75 2.75 0 1 1 0 5.5 2.75 2.75 0 0 1 0-5.5zM2.75 13.25c0-2.9 2.35-4.5 5.25-4.5s5.25 1.6 5.25 4.5a.75.75 0 0 1-.75.75h-9a.75.75 0 0 1-.75-.75z",
        "plus" to "M8 3v10M3 8h10",
        "back" to "M10.25 3 5.25 8l5 5",
        "share" to "M5.75 6.5H3.5v7h9v-7h-2.25M8 2.5v7.5M5.75 4.75 8 2.5l2.25 2.25",
        "download" to "M5.75 6.5H3.5v7h9v-7h-2.25M8 2.5V10M5.75 7.75 8 10l2.25-2.25",
        "trash" to "M3 4.5h10M6.5 4.5V3h3v1.5M4.5 4.5l.7 8.5h5.6l.7-8.5",
        "folder" to "M2.25 3.25h4l1.5 1.75h6v7.75H2.25z",
        "note" to "M4 2.5h5.5l2.5 2.5v8.5H4zM9.5 2.5V5H12",
        "file" to "M4 2.5h5.5l2.5 2.5v8.5H4zM9.5 2.5V5H12M6 9h4M6 11.5h3",
        "pdf" to "M4 2.5h5.5l2.5 2.5v8.5H4zM9.5 2.5V5H12M6.5 11.5V7.5a1.75 1.75 0 0 1 3.5 0v.5a1.75 1.75 0 0 1-1.75 1.75H6.5",
        "people" to "M6 7a2 2 0 1 0 0-4 2 2 0 0 0 0 4zM2.5 13c0-2 1.5-3.5 3.5-3.5s3.5 1.5 3.5 3.5M10.5 7a1.7 1.7 0 1 0 0-3.4M11.5 9.5c1.3.3 2 1.6 2 3.5",
        "logout" to "M9.5 3h-6v10h6M7 8h6.5M11 5.5 13.5 8 11 10.5",
        "more" to "M7.6 3.5h.8M7.6 8h.8M7.6 12.5h.8",
        "newfolder" to "M2.25 3.25h4l1.5 1.75h6v7.75H2.25zM8 7.25v3.5M6.25 9h3.5",
        "person_add" to "M6.5 7a2.25 2.25 0 1 0 0-4.5 2.25 2.25 0 0 0 0 4.5zM2.5 13.5c0-2.3 1.8-4 4-4 .9 0 1.7.25 2.35.7M11.5 9v4.5M9.25 11.25h4.5",
        "link" to "M7 9a2.5 2.5 0 0 0 3.5 0l2-2a2.5 2.5 0 0 0-3.5-3.5l-.7.7M9 7a2.5 2.5 0 0 0-3.5 0l-2 2A2.5 2.5 0 0 0 7 12.5l.7-.7",
        "compose" to "M13 8.5v4.5H3V3h4.5M7 9l.4-2L12 2.4 13.6 4 9 8.6z",
        "search" to "M7 11.5a4.5 4.5 0 1 0 0-9 4.5 4.5 0 0 0 0 9zM10.3 10.3 13.5 13.5",
        "checklist" to "M2.5 4.5l1 1 2-2M2.5 10.5l1 1 2-2M8 4.5h5.5M8 10.5h5.5",
        "bullets" to "M3.5 4.5h.01M3.5 8h.01M3.5 11.5h.01M6.5 4.5h7M6.5 8h7M6.5 11.5h7",
        "numbers" to "M2.5 3.5h1v3M2.5 9.5h2l-2 2.5h2M6.5 4.5h7M6.5 8h7M6.5 11.5h7",
        "quote" to "M3 3.5v9M6 5h7M6 8h7M6 11h5",
        "code" to "M5.5 4.5 2 8l3.5 3.5M10.5 4.5 14 8l-3.5 3.5",
        "textformat" to "M2 12.5 5 4l3 8.5M3 10h4M10.5 8.5c.5-.7 1.2-1 2-1 1 0 1.5.6 1.5 1.5v3.5M14 10.5c-2.5-.5-4 .2-4 1.2 0 .6.5 1 1.2 1 1.3 0 2.3-.8 2.8-1.7",
        "table" to "M2.5 3.5h11v9h-11zM2.5 6.5h11M2.5 9.5h11M7 6.5v6",
        "board" to "M2.5 3.5h11v9h-11zM5.5 6v4M8 6v2M10.5 6v3",
        "close" to "M3.75 3.75l8.5 8.5M12.25 3.75l-8.5 8.5",
        "check" to "M3 8.5l3.25 3.25L13 4.75",
        "next" to "M5.75 3l5 5-5 5",
        "expand" to "M3 6l5 5 5-5",
        "clock" to "M8 2.5a5.5 5.5 0 1 0 0 11 5.5 5.5 0 0 0 0-11zM8 5v3.25l2.25 1.5",
        "tag" to "M6.25 2.5 5.25 13.5M10.75 2.5 9.75 13.5M3 5.75h10M3 10.25h10",
        "calendar" to "M2.5 4h11v9.5h-11zM2.5 7h11M5.5 2.5v3M10.5 2.5v3",
        "bell" to "M4.5 11.5V7a3.5 3.5 0 0 1 7 0v4.5M3 11.5h10M6.75 13.5h2.5M8 2.5v1",
        "repeat" to "M3.5 7v-.5a2 2 0 0 1 2-2h7M10.5 2.5l2 2-2 2M12.5 9v.5a2 2 0 0 1-2 2h-7M5.5 13.5l-2-2 2-2",
        "timer" to "M8 4.25a4.75 4.75 0 1 0 0 9.5 4.75 4.75 0 0 0 0-9.5zM6.5 2.5h3M8 6.75V9",
        "home" to "M2.5 7.5 8 3l5.5 4.5M4 6.5v6.5h8V6.5",
        "move" to "M2.25 3.25h4l1.5 1.75h6v7.75H2.25zM5.75 9h4.5M8.75 7.25 10.5 9l-1.75 1.75",
        "key" to "M5.25 13.5a2.75 2.75 0 1 1 0-5.5 2.75 2.75 0 0 1 0 5.5zM7.2 8.8 13.5 2.5M11.25 4.75l1.75 1.75M9.5 6.5l1.25 1.25",
        "rename" to "M3 13l.5-2.5 7-7 2 2-7 7zM9.5 4.5l2 2",
        "shield" to "M8 2.5l5 2v3.5c0 3-2.2 5-5 5.5-2.8-.5-5-2.5-5-5.5V4.5z",
        "camera" to "M2.5 5.5h2.5l1-1.5h4l1 1.5h2.5v7.5h-11zM8 11a2 2 0 1 0 0-4 2 2 0 0 0 0 4z",
        "mic" to "M8 2.5a2 2 0 0 0-2 2V8a2 2 0 1 0 4 0V4.5a2 2 0 0 0-2-2zM4 7.5a4 4 0 0 0 8 0M8 11.5v2",
        "sparkle" to "M8 2.5c.4 2.9 2.6 5.1 5.5 5.5-2.9.4-5.1 2.6-5.5 5.5-.4-2.9-2.6-5.1-5.5-5.5 2.9-.4 5.1-2.6 5.5-5.5z",
        "newchat" to "M4.5 3h7a2 2 0 0 1 2 2v4a2 2 0 0 1-2 2H7.5l-3 2.5V11a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2zM8 5v4M6 7h4",
        "send" to "M8 13.5V2.5M3.5 7 8 2.5 12.5 7",
        "broom" to "M13.5 2.5 9 7M6 6.5 9.5 10M6.5 7c-1.5 1.5-3 2.5-4 3l3.5 3.5c.5-1 1.5-2.5 3-4M4.75 11.25 7 9",
        "collapse" to "M5 3l3 3 3-3M5 13l3-3 3 3",
        "chevron_up" to "M4 10l4-4 4 4",
        "emoji" to "M8 2.5a5.5 5.5 0 1 0 0 11 5.5 5.5 0 0 0 0-11zM6 6.75h.01M10 6.75h.01M5.75 9.5c.5.9 1.3 1.4 2.25 1.4s1.75-.5 2.25-1.4",
        // Android-only, drawn in the same style: the format bar's indent, outdent and code block buttons.
        "indent" to "M3 3.5h10M7 6.5h6M7 9.5h6M3 12.5h10M3 6l2.5 1.75L3 9.5z",
        "outdent" to "M3 3.5h10M7 6.5h6M7 9.5h6M3 12.5h10M5.5 6 3 7.75 5.5 9.5z",
        "codeblock" to "M2.5 3.5h11v9h-11zM6.5 6.5 5 8l1.5 1.5M9.5 6.5 11 8 9.5 9.5",
        "grip" to "M5.6 4h.8M9.6 4h.8M5.6 8h.8M9.6 8h.8M5.6 12h.8M9.6 12h.8",
        "keyboardhide" to "M2.5 3h11v6.5h-11zM5 5.25h.01M8 5.25h.01M11 5.25h.01M5.5 7.5h5M6 11.75l2 2 2-2",
        "offline" to "M5.25 12h6a2.2 2.2 0 0 0 .2-4.4 3.5 3.5 0 0 0-6.7-.9A2.7 2.7 0 0 0 5.25 12zM3 3l10 10",
        "undo" to "M5.5 3.5 3 6l2.5 2.5M3 6h6.5a3.5 3.5 0 0 1 0 7H6",
        "pin" to "M5.5 2.5h5M6.5 2.5v3L4.5 8.5h7L9.5 5.5v-3M8 8.5V13.5",
        "redo" to "M10.5 3.5 13 6l-2.5 2.5M13 6H6.5a3.5 3.5 0 0 0 0 7H10",
        "bold" to "M4.5 3h4a2.5 2.5 0 0 1 0 5h-4zM4.5 8h4.8a2.5 2.5 0 0 1 0 5H4.5z",
        "italic" to "M7 3h5M4 13h5M9.5 3l-3 10",
        "strikethrough" to "M3 8h10M11 4.8C10.5 3.7 9.4 3 8 3 6.3 3 5 4 5 5.3c0 .9.5 1.6 1.4 2M5 11c.5 1.2 1.6 2 3 2 1.8 0 3-1 3-2.4 0-.6-.2-1.1-.6-1.6",
        // Note type icons and the property kinds (web/src/lib/icons.ts).
        "book" to "M4 2.5h8v11H4zM6.5 2.5v11",
        "recipe" to "M3 7.5h10a5 5 0 0 1-10 0zM6 5c0-1 1-1 1-2M9.5 5c0-1 1-1 1-2",
        "car" to "M8 2.5a5.5 5.5 0 1 0 0 11 5.5 5.5 0 0 0 0-11zM8 6.5a1.5 1.5 0 1 0 0 3 1.5 1.5 0 0 0 0-3zM8 2.8v3.7M2.6 9.6l3.2-.6M13.4 9.6 10.2 9",
        "plant" to "M8 13.5V8M8 8c0-3 2-4.5 4.5-4.5C12.5 6 11 8 8 8zM8 10.5C8 8.5 6.5 7.5 3.5 7.5c0 2.5 1.5 3 4.5 3z",
        "person_type" to "M8 2.25a2.75 2.75 0 1 1 0 5.5 2.75 2.75 0 0 1 0-5.5zM2.75 13.25c0-2.9 2.35-4.5 5.25-4.5s5.25 1.6 5.25 4.5z",
        "place" to "M8 13.5s4.5-4 4.5-7.25a4.5 4.5 0 0 0-9 0C3.5 9.5 8 13.5 8 13.5zM8 7.75a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3z",
        "project" to "M2.5 3.5h11v9h-11zM2.5 6.5h11M5.5 9.5h2",
        "money" to "M8 2.5a5.5 5.5 0 1 0 0 11 5.5 5.5 0 0 0 0-11zM9.75 6.25C9.4 5.7 8.8 5.5 8 5.5c-1 0-1.75.5-1.75 1.25S7 7.75 8 8s1.75.5 1.75 1.25S9 10.5 8 10.5c-.8 0-1.4-.3-1.75-.85M8 4.25V5.5M8 10.5v1.25",
        "health" to "M8 13.5S2.5 10 2.5 6a2.75 2.75 0 0 1 5.5-.5A2.75 2.75 0 0 1 13.5 6c0 4-5.5 7.5-5.5 7.5z",
        "star" to "M8 2.5l1.7 3.5 3.8.5-2.8 2.7.7 3.8L8 11.2 4.6 13l.7-3.8L2.5 6.5l3.8-.5z",
        "star_filled" to "M8 2.5l1.7 3.5 3.8.5-2.8 2.7.7 3.8L8 11.2 4.6 13l.7-3.8L2.5 6.5l3.8-.5z",
        "kind_text" to "M3 4.5h10M3 8h10M3 11.5h6",
        "kind_number" to "M4 5.5l1.5-1.5v8M9 5.5a1.75 1.75 0 1 1 3.2 1L9 12h3.5",
        "kind_daterange" to "M2.5 4h11v9.5h-11zM2.5 7h11M5.5 2.5v3M10.5 2.5v3M5 10.3h5.2M8.9 8.9l1.4 1.4-1.4 1.4",
        "kind_choice" to "M8 2.5a5.5 5.5 0 1 0 0 11 5.5 5.5 0 0 0 0-11zM8 6.5a1.5 1.5 0 1 0 0 3 1.5 1.5 0 0 0 0-3z",
    )
}
