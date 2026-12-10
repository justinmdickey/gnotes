package com.erisdor.gnotes.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.erisdor.gnotes.MainActivity
import com.erisdor.gnotes.R
import com.erisdor.gnotes.data.LaunchActions

/** The long-press menu on the launcher icon. Built in code so it follows the debug build's own package name. */
object Shortcuts {
    fun publish(context: Context) {
        fun one(id: String, label: String, action: String) = ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(label)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(Intent(context, MainActivity::class.java).setAction(action))
            .build()
        runCatching {
            ShortcutManagerCompat.setDynamicShortcuts(context, listOf(one("new_note", "New note", LaunchActions.NEW_NOTE), one("today", "Today", LaunchActions.TODAY)))
        }
    }
}
