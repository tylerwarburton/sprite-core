// Maven Central limits how much GitHub's machines may download (HTTP 429), so Google's
// copy of it comes first. Central itself is asked only for what the copy lacks.
pluginManagement {
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "opencoms-android"
include(":protocol", ":ui", ":phone", ":wear")
