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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.erisdor.gnotes.ui.GnotesRoot
import com.erisdor.gnotes.ui.GnotesTheme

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

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as App).container
        // Android 17 only lets an app reach a LAN server once this is granted; older versions don't know the permission.
        if (Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) askLocalNetwork.launch("android.permission.ACCESS_LOCAL_NETWORK")
        setContent {
            GnotesTheme {
                // One root background and ONE safeDrawing padding; nothing below adds insets of its own.
                Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                        GnotesRoot(container)
                    }
                }
            }
        }
    }
}
