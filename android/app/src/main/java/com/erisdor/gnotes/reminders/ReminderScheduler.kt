package com.erisdor.gnotes.reminders

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Sets one inexact alarm per reminder (no exact-alarm permission: a reminder may arrive a few minutes late in Doze).
 * It remembers which keys it set so alarms for tasks that were ticked, moved or deleted elsewhere are cancelled.
 */
class ReminderScheduler(private val context: Context) {
    private val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val prefs = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)

    fun sync(reminders: List<Reminder>) {
        ensureChannel(context)
        val wanted = reminders.associateBy { it.key }
        for (old in prefs.getStringSet(KEYS, emptySet()).orEmpty()) if (old !in wanted) alarms.cancel(intentFor(old, null, ReminderReceiver.ACTION_FIRE))
        for (r in reminders) set(r, r.atMillis)
        prefs.edit().putStringSet(KEYS, wanted.keys.toSet()).apply()
    }

    fun snooze(r: Reminder, now: Long) = set(r, now + ReminderPlanner.SNOOZE_MS)

    fun cancelAll() {
        for (k in prefs.getStringSet(KEYS, emptySet()).orEmpty()) alarms.cancel(intentFor(k, null, ReminderReceiver.ACTION_FIRE))
        prefs.edit().remove(KEYS).apply()
    }

    private fun set(r: Reminder, at: Long) = alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intentFor(r.key, r, ReminderReceiver.ACTION_FIRE))

    private fun intentFor(key: String, r: Reminder?, action: String): PendingIntent {
        val i = Intent(context, ReminderReceiver::class.java).setAction(action).setData(android.net.Uri.parse("gnotes-reminder:$key"))
        if (r != null) i.putExtra("key", r.key).putExtra("note", r.note).putExtra("line", r.line).putExtra("text", r.text).putExtra("title", r.title)
        return PendingIntent.getBroadcast(context, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        private const val KEYS = "keys"
        const val CHANNEL = "reminders"

        fun ensureChannel(c: Context) {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Task reminders", NotificationManager.IMPORTANCE_HIGH).apply { description = "Tasks with a time, when they are due" })
            }
        }
    }
}
