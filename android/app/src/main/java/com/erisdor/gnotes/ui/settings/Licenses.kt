package com.erisdor.gnotes.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** An open-source component and the license it ships under. The app's own license comes first. */
data class LicenseEntry(val name: String, val license: String)

object Licenses {
    val ALL: List<LicenseEntry> = listOf(
        LicenseEntry("Gnotes", "MIT"),
        LicenseEntry("AndroidX and Compose", "Apache 2.0"),
        LicenseEntry("Kotlin and kotlinx", "Apache 2.0"),
        LicenseEntry("OkHttp", "Apache 2.0"),
        LicenseEntry("Coil", "Apache 2.0"),
        LicenseEntry("Inter typeface", "SIL OFL 1.1"),
    )
}

@Composable
fun LicensesScreen(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        SettingsHeader("Licenses", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            SettingsSection("Open source") {
                Licenses.ALL.forEach { InfoRow(it.name, it.license) }
            }
        }
    }
}
