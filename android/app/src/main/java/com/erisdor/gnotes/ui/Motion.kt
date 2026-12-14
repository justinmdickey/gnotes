package com.erisdor.gnotes.ui

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** How one screen replaces another: Material's shared axis for going deeper and back, a fade through between places. */
object ScreenMotion {
    private const val MS = GnotesTokens.Motion.slideMs
    private const val FADE_OUT = 90

    /** [direction] 1 = deeper, -1 = back, 0 = another place. */
    fun spec(direction: Int): ContentTransform {
        if (direction == 0) return fadeIn(tween(210, delayMillis = FADE_OUT, easing = LinearOutSlowInEasing)) togetherWith fadeOut(tween(FADE_OUT))
        val slide = tween<androidx.compose.ui.unit.IntOffset>(MS, easing = GnotesTokens.Motion.easeOut)
        return (slideInHorizontally(slide) { direction * it / 6 } + fadeIn(tween(MS - FADE_OUT, delayMillis = FADE_OUT, easing = LinearOutSlowInEasing))) togetherWith
            (slideOutHorizontally(slide) { -direction * it / 6 } + fadeOut(tween(FADE_OUT)))
    }
}

/**
 * The colour behind the status bar and behind the gesture bar. The root pads once for the system bars (nothing below adds
 * insets); the screen on top says what colour those strips are so the header and the tab bar reach the screen edges.
 */
class BarTint {
    var top by mutableStateOf<Color?>(null)
    var bottom by mutableStateOf<Color?>(null)
}

val LocalBarTint = staticCompositionLocalOf { BarTint() }

/** Motion for list rows when items are added, removed or moved: fade in/out quickly, slide placement smoothly. */
fun LazyItemScope.rowMotion(): Modifier = Modifier.animateItem(
    fadeInSpec = tween(GnotesTokens.Motion.fastMs),
    placementSpec = tween(GnotesTokens.Motion.slideMs, easing = GnotesTokens.Motion.easeOut),
    fadeOutSpec = tween(GnotesTokens.Motion.fastMs),
)
