package com.erisdor.gnotes

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.glance.appwidget.updateAll
import com.erisdor.gnotes.data.LaunchActions
import com.erisdor.gnotes.ui.GnotesRoot
import com.erisdor.gnotes.ui.GnotesTheme
import com.erisdor.gnotes.ui.isDark

class MainActivity : ComponentActivity() {
    private val askLocalNetwork = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onStart() {
        super.onStart()
        (application as App).container.updates.apply { onAppForeground(); checkIfDue() }
    }

    override fun onStop() {
        (application as App).container.updates.onAppBackground()
        super.onStop()
    }

    private fun take(intent: Intent?) {
        intent ?: return
        val streams = if (intent.action == Intent.ACTION_SEND_MULTIPLE)
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty().map { it.toString() }
        else listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.toString())
        val a = LaunchActions.from(intent.action, intent.type, intent.getStringExtra(Intent.EXTRA_SUBJECT), if (intent.action == Intent.ACTION_VIEW) intent.dataString else intent.getStringExtra(Intent.EXTRA_TEXT), streams)
        if (a != null) (application as App).container.launch.value = a
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val container = (application as App).container
        // Before anything draws: the window and the bar icons already follow the stored theme, so Light never flashes black (or Dark white).
        val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val startDark = container.ui.theme.value.isDark(night)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(getColor(if (startDark) R.color.window_bg_dark else R.color.window_bg_light)))
        val bars = if (startDark) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) take(intent)
        // Android 17 only lets an app reach a LAN server once this is granted; older versions don't know the permission.
        if (Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) askLocalNetwork.launch("android.permission.ACCESS_LOCAL_NETWORK")
        setContent {
            val theme by container.ui.theme.collectAsState()
            val accent by container.ui.accent.collectAsState()
            androidx.compose.runtime.LaunchedEffect(theme, accent) { com.erisdor.gnotes.widget.GnotesWidget().updateAll(this@MainActivity) }
            GnotesTheme(theme, accent) {
                // The system bars' icons follow the app's theme, not the phone's (Light on a dark phone, Dark on a light one).
                val dark = com.erisdor.gnotes.ui.LocalIsDark.current
                androidx.compose.runtime.SideEffect {
                    enableEdgeToEdge(
                        statusBarStyle = if (dark) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
                        navigationBarStyle = if (dark) androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT) else androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
                    )
                }
                // One root background and ONE safeDrawing padding; nothing below adds insets of its own.
                val tint = androidx.compose.runtime.remember { com.erisdor.gnotes.ui.BarTint() }
                val density = androidx.compose.ui.platform.LocalDensity.current
                val statusBar = WindowInsets.safeDrawing.getTop(density)
                val gestureBar = WindowInsets.navigationBars.getBottom(density)
                Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                    Box(
                        Modifier.fillMaxSize()
                            .drawBehind {
                                tint.top?.let { drawRect(it, size = androidx.compose.ui.geometry.Size(size.width, statusBar.toFloat())) }
                                tint.bottom?.let { drawRect(it, topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - gestureBar), size = androidx.compose.ui.geometry.Size(size.width, gestureBar.toFloat())) }
                            }
                            .windowInsetsPadding(WindowInsets.safeDrawing),
                    ) {
                        com.erisdor.gnotes.ui.ProvideHaptics(container.ui) {
                            androidx.compose.runtime.CompositionLocalProvider(com.erisdor.gnotes.ui.LocalBarTint provides tint) { GnotesRoot(container) }
                        }
                    }
                }
            }
        }
    }
}
