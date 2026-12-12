// app/build.gradle.kts template. Replace com.erisdor.gnotes (applicationId + namespace). Keep the signing block and the version
// properties exactly as they are: the release workflow depends on them (references/release.md).
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Set only by the release workflow (a temp file decoded from a secret). Absent locally and in PR CI -> release is unsigned.
val releaseKeystore: String? = System.getenv("ANDROID_KEYSTORE_FILE")

android {
    namespace = "com.erisdor.gnotes"
    // 37.1 is required by compose 1.13 / core 1.19 / lifecycle 2.11 / navigation 2.10. Without the minor, checkDebugAarMetadata fails.
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "com.erisdor.gnotes"
        minSdk = 29            // 28 frigate, 29 stereo, 31 widgets. Pick the lowest the features need; do not go below 26.
        targetSdk = 37
        // The release workflow passes these from the git tag: -PversionName=1.2.3 -PversionCode=10203
        versionName = (findProperty("versionName") as String?) ?: "0.17.0"
        versionCode = ((findProperty("versionCode") as String?) ?: "1700").toInt()
    }

    signingConfigs {
        create("release") {
            if (releaseKeystore != null) {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"     // debug and release install side by side; different signing keys can never clash
            resValue("string", "app_name", "Gnotes (debug)")
        }
        release {
            isMinifyEnabled = true             // ALWAYS on. An app that is never minified in CI ships R8 crashes (see references/r8-and-release-checks.md)
            isShrinkResources = true
            resValue("string", "app_name", "Gnotes")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release").takeIf { releaseKeystore != null }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true   // Robolectric needs merged resources
            isReturnDefaultValues = true       // android.util.Log in plain JVM tests must not throw
            all {
                it.maxHeapSize = "1g"
                it.maxParallelForks = 1        // 4 GB CI containers cannot hold two Robolectric JVMs
            }
        }
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.work.runtime.ktx)
    implementation(libs.glance.appwidget)
    // Retrofit is optional: Frigate uses it, Stereo and Widgets call OkHttp directly. Either is fine; do not mix both in one app.
    // implementation(libs.retrofit); implementation(libs.retrofit.kotlinx.serialization)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver3)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
