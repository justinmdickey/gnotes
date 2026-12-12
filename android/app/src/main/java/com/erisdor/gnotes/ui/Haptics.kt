package com.erisdor.gnotes.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * The phone's own haptic feedback behind the app's "Haptic feedback" switch. Compose sends these through
 * View.performHapticFeedback, so the system's touch-feedback setting still decides whether anything vibrates
 * (no forced vibration, no VIBRATE permission). Provided once at the root, so every existing call is switched too.
 */
@Immutable
class GatedHaptics(private val inner: HapticFeedback, private val enabled: () -> Boolean) : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
        if (enabled()) inner.performHapticFeedback(hapticFeedbackType)
    }
}

@Composable
fun ProvideHaptics(prefs: UiPrefs, content: @Composable () -> Unit) {
    val base = LocalHapticFeedback.current
    val gated = remember(base, prefs) { GatedHaptics(base) { prefs.haptics.value } }
    CompositionLocalProvider(LocalHapticFeedback provides gated, content = content)
}

/** The few moments the app marks, so call sites say what happened rather than which effect. */
class Haptics(private val h: HapticFeedback) {
    /** A press-and-hold that opened a menu. */
    fun hold() = h.performHapticFeedback(HapticFeedbackType.LongPress)

    /** A tick box or switch changed. */
    fun toggle(on: Boolean) = h.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)

    /** A swipe or tap that did its thing: pinned, trashed, deleted for good. */
    fun confirm() = h.performHapticFeedback(HapticFeedbackType.Confirm)

    /** A pull that reached the refresh point. */
    fun pull() = h.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
}

@Composable
fun rememberHaptics(): Haptics {
    val h = LocalHapticFeedback.current
    return remember(h) { Haptics(h) }
}
