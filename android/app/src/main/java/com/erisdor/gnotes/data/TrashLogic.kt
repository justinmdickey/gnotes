package com.erisdor.gnotes.data

/** Trash arithmetic: how long until the server removes an item for good. Timestamps are epoch milliseconds. */
object TrashLogic {
    private const val DAY = 24L * 60 * 60 * 1000

    fun daysLeft(purgeAt: Long, now: Long): Int = ((purgeAt - now + DAY - 1) / DAY).toInt().coerceAtLeast(0)

    fun label(purgeAt: Long, now: Long): String = when (val d = daysLeft(purgeAt, now)) {
        0 -> "Removed today"; 1 -> "1 day left"; else -> "$d days left"
    }
}
