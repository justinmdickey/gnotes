package com.erisdor.gnotes.reminders

import android.content.Context
import androidx.work.*
import com.erisdor.gnotes.App
import com.erisdor.gnotes.SessionState
import java.util.concurrent.TimeUnit

/** Every 15 minutes (and after a reboot): fetch the tasks and set the alarms. Tasks ticked or retimed on the web are picked up here. */
class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as App).container
        if (container.session.value !is SessionState.SignedIn) container.restore()
        if (container.session.value !is SessionState.SignedIn) return Result.success()
        container.tasks.refresh()                        // its onLoaded hook syncs the alarms
        return if (container.tasks.state.value.error != null) Result.retry() else Result.success()
    }

    companion object {
        private const val NAME = "reminders"
        fun enqueue(c: Context) {
            val req = PeriodicWorkRequestBuilder<ReminderWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }
        fun cancel(c: Context) { WorkManager.getInstance(c).cancelUniqueWork(NAME) }
    }
}
