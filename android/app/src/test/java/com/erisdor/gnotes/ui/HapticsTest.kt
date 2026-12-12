package com.erisdor.gnotes.ui

import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import org.junit.Assert.assertEquals
import org.junit.Test

class HapticsTest {
    private class Rec : HapticFeedback {
        val sent = mutableListOf<HapticFeedbackType>()
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { sent += hapticFeedbackType }
    }

    @Test fun nothingIsSentWhenTheSwitchIsOff() {
        val rec = Rec(); var on = false
        val h = GatedHaptics(rec) { on }
        h.performHapticFeedback(HapticFeedbackType.LongPress)
        assertEquals(0, rec.sent.size)
        on = true
        h.performHapticFeedback(HapticFeedbackType.LongPress)
        assertEquals(listOf(HapticFeedbackType.LongPress), rec.sent)
    }

    @Test fun momentsMapToTheRightEffects() {
        val rec = Rec(); val h = Haptics(rec)
        h.hold(); h.toggle(true); h.toggle(false); h.confirm(); h.pull()
        assertEquals(
            listOf(HapticFeedbackType.LongPress, HapticFeedbackType.ToggleOn, HapticFeedbackType.ToggleOff, HapticFeedbackType.Confirm, HapticFeedbackType.GestureThresholdActivate),
            rec.sent,
        )
    }
}
