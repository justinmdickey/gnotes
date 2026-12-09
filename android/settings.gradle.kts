// Google's read-only Central mirror first: Maven Central answered 429 with a ~24 h retry-after to the shared IP after a day
// of cold CI builds. mavenCentral() stays as the fallback when the mirror lacks an artifact (Gradle moves on after a 404).
val centralMirror = "https://maven-central.storage-download.googleapis.com/maven2"

pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven(url = centralMirror)
        mavenCentral()
    }
}
rootProject.name = "gnotes"
include(":app")
