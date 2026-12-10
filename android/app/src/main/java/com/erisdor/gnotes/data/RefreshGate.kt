package com.erisdor.gnotes.data

/** Lets a refresh through at most once per [minGapMs]; the clock is injected so it can be tested. */
class RefreshGate(private val minGapMs: Long = 30_000, private val now: () -> Long = System::currentTimeMillis) {
    private var last = Long.MIN_VALUE

    /** True when enough time has passed since the last allowed refresh (and counts this one). */
    @Synchronized fun tryAcquire(): Boolean {
        val t = now()
        if (last != Long.MIN_VALUE && t - last in 0 until minGapMs) return false
        last = t
        return true
    }

    /** Counts a refresh made some other way (opening the screen), so the next foreground event does not repeat it. */
    @Synchronized fun mark() { last = now() }
}
