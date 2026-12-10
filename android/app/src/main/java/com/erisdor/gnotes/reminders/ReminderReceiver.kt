package com.erisdor.gnotes.reminders

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.erisdor.gnotes.App
import com.erisdor.gnotes.MainActivity
import com.erisdor.gnotes.SessionState
import com.erisdor.gnotes.model.TaskItem
import kotlinx.coroutines.launch

/** Shows a reminder when its alarm fires, and handles its Done and Snooze buttons. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val r = Reminder(
            intent.getStringExtra("key") ?: return, intent.getStringExtra("note").orEmpty(), intent.getIntExtra("line", 0),
            intent.getStringExtra("text").orEmpty(), intent.getStringExtra("title").orEmpty(), 0,
        )
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val id = r.key.hashCode()
        when (intent.action) {
            ACTION_FIRE -> show(context, nm, r, id)
            ACTION_SNOOZE -> { nm.cancel(id); ReminderScheduler(context).snooze(r, System.currentTimeMillis()) }
            ACTION_DONE -> {
                nm.cancel(id)
                val pending = goAsync()
                val container = (context.applicationContext as App).container
                container.appScope.launch {
                    try {
                        if (container.session.value !is SessionState.SignedIn) container.restore()
                        container.tasks.setDone(TaskItem(r.note, r.title, null, r.line, r.text), true)
                    } finally { pending.finish() }
                }
            }
        }
    }

    private fun show(c: Context, nm: NotificationManager, r: Reminder, id: Int) {
        ReminderScheduler.ensureChannel(c)
        fun action(a: String) = PendingIntent.getBroadcast(
            c, id, Intent(c, ReminderReceiver::class.java).setAction(a).setData(android.net.Uri.parse("gnotes-reminder:${r.key}:$a"))
                .putExtra("key", r.key).putExtra("note", r.note).putExtra("line", r.line).putExtra("text", r.text).putExtra("title", r.title),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(c, id, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(c, ReminderScheduler.CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm).setContentTitle(r.text).setContentText(r.title.ifBlank { null })
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setAutoCancel(true).setContentIntent(open)
            .addAction(0, "Done", action(ACTION_DONE)).addAction(0, "Snooze 10 min", action(ACTION_SNOOZE)).build()
        try { nm.notify(id, n) } catch (_: SecurityException) { /* notifications switched off */ }
    }

    companion object {
        const val ACTION_FIRE = "com.erisdor.gnotes.REMINDER_FIRE"
        const val ACTION_DONE = "com.erisdor.gnotes.REMINDER_DONE"
        const val ACTION_SNOOZE = "com.erisdor.gnotes.REMINDER_SNOOZE"
    }
}
