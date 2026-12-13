package com.erisdor.gnotes.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** An open-source component and the licence it ships under. The app's own licence comes first. */
data class LicenceEntry(val name: String, val licence: String)

object Licences {
    val ALL: List<LicenceEntry> = listOf(
        LicenceEntry("Gnotes", "MIT"),
        LicenceEntry("AndroidX and Compose", "Apache 2.0"),
        LicenceEntry("Kotlin and kotlinx", "Apache 2.0"),
        LicenceEntry("OkHttp", "Apache 2.0"),
        LicenceEntry("Coil", "Apache 2.0"),
        LicenceEntry("Inter typeface", "SIL OFL 1.1"),
    )
}

@Composable
fun LicencesScreen(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        SettingsHeader("Licences", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            SettingsSection("Open source") {
                Licences.ALL.forEach { InfoRow(it.name, it.licence) }
            }
        }
    }
}
