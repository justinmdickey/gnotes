// Root build file: only declares plugins (apply false). AGP 9 has Kotlin built in: there is NO kotlin-android plugin.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
