package com.erisdor.gnotes.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

// Two icons Material's core set lacks, drawn like web/src/lib/icons.ts: 16px grid, 1.5 round strokes inside 2.5-13.5.
private fun stroked(name: String, build: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) =
    ImageVector.Builder(name, 20.dp, 20.dp, 16f, 16f).apply {
        path(
            fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.5f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = build,
        )
    }.build()

val FolderIcon: ImageVector = stroked("folder") {
    moveTo(2.5f, 4.5f); lineTo(2.5f, 11.5f); curveTo(2.5f, 12.1f, 2.9f, 12.5f, 3.5f, 12.5f); lineTo(12.5f, 12.5f)
    curveTo(13.1f, 12.5f, 13.5f, 12.1f, 13.5f, 11.5f); lineTo(13.5f, 6.5f); curveTo(13.5f, 5.9f, 13.1f, 5.5f, 12.5f, 5.5f)
    lineTo(8f, 5.5f); lineTo(6.8f, 3.5f); lineTo(3.5f, 3.5f); curveTo(2.9f, 3.5f, 2.5f, 3.9f, 2.5f, 4.5f); close()
}

val NoteIcon: ImageVector = stroked("note") {
    moveTo(4.5f, 2.5f); lineTo(9.5f, 2.5f); lineTo(12.5f, 5.5f); lineTo(12.5f, 12.5f); curveTo(12.5f, 13f, 12.2f, 13.5f, 11.5f, 13.5f)
    lineTo(4.5f, 13.5f); curveTo(3.9f, 13.5f, 3.5f, 13.1f, 3.5f, 12.5f); lineTo(3.5f, 3.5f); curveTo(3.5f, 2.9f, 3.9f, 2.5f, 4.5f, 2.5f)
    moveTo(9.5f, 2.5f); lineTo(9.5f, 5.5f); lineTo(12.5f, 5.5f)
}

val ChevronIcon: ImageVector = stroked("chevron") {
    moveTo(6f, 3.5f); lineTo(10.5f, 8f); lineTo(6f, 12.5f)
}
