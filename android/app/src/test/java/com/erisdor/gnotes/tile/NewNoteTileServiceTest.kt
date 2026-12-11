package com.erisdor.gnotes.tile

import android.content.Context
import android.content.pm.PackageManager
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import com.erisdor.gnotes.MainActivity
import com.erisdor.gnotes.data.LaunchActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class NewNoteTileServiceTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test fun intentMatchesLauncherShortcut() {
        val i = newNoteIntent(ctx)
        assertEquals(LaunchActions.NEW_NOTE, i.action)
        assertEquals(MainActivity::class.java.name, i.component?.className)
        assertTrue(i.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test fun pendingIntentStartsActivity() {
        val p = newNotePendingIntent(ctx)
        val s = shadowOf(p)
        assertTrue(s.isActivity)
        assertEquals(LaunchActions.NEW_NOTE, s.savedIntent.action)
    }

    @Test fun manifestRegistersTileService() {
        val info = ctx.packageManager.getServiceInfo(
            ComponentName(ctx, NewNoteTileService::class.java), PackageManager.GET_META_DATA)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", info.permission)
        assertTrue(info.exported)
    }
}