import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
// The private key, once there is one (docs/RELEASING.md). It signs only the Google Play build, see buildTypes.
val privateKey: String? = System.getenv("OPENCOMS_KEYSTORE_BASE64")?.takeIf { it.isNotBlank() }

android {
    namespace = "dev.opencoms.wear"
    compileSdk = 36

    defaultConfig {
        // Phone and watch MUST share applicationId and signing key for the Wear Data Layer.
        applicationId = "dev.opencoms"
        minSdk = 30
        targetSdk = 35
        // Google Play wants a different number for phone and watch, so the shared one is BuildConfig.BUILD.
        versionCode = (buildNumber ?: 1) * 10 + 1
        versionName = "0.1.${buildNumber ?: 0}"
        buildConfigField("int", "BUILD", "${buildNumber ?: 1}")
    }

    signingConfigs {
        getByName("debug") {
            // Committed, public dev key so every CI build installs over the last one
            // and phone + watch builds always match. Not for release builds.
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (privateKey != null) create("private") {
            storeFile = layout.buildDirectory.file("private.keystore").get().asFile.apply {
                parentFile.mkdirs()
                writeBytes(Base64.getMimeDecoder().decode(privateKey))
            }
            storePassword = System.getenv("OPENCOMS_KEYSTORE_PASSWORD")
            keyAlias = "opencoms"
            keyPassword = System.getenv("OPENCOMS_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        // GitHub downloads are the debug build, Google Play gets the release build. Until the move to the new repository
        // they are two apps with their own ID and key, so nobody who has the GitHub one needs to install it again.
        debug {
            // Android runs a debuggable app without most of its speed-ups, which a watch can't spare. adb logcat still works.
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            versionNameSuffix = "-dev"
            buildConfigField("boolean", "PLAY", "false")
            buildConfigField("boolean", "LETTERS_ONLY", "false")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (privateKey != null) "private" else "debug")
            buildConfigField("boolean", "PLAY", "true")
            buildConfigField("boolean", "LETTERS_ONLY", "${providers.gradleProperty("opencoms.playLettersOnly").get().toBooleanStrict()}")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // Two libraries carry the same bundle description, which Android never reads.
    packaging.resources { excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF" }
    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            // the build log is the only report anyone sees
            it.testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
            // Gradle leaves out what an exception carries along. For one that a coroutine threw between two tests, that is the only clue.
            it.addTestListener(object : TestListener {
                override fun beforeSuite(suite: TestDescriptor) {}
                override fun afterSuite(suite: TestDescriptor, result: TestResult) {}
                override fun beforeTest(test: TestDescriptor) {}
                override fun afterTest(test: TestDescriptor, result: TestResult) {
                    result.exceptions.flatMap { e -> e.suppressed.toList() }.forEach { e -> println("${test.name}, carried along: ${e.stackTraceToString().take(4_000)}") }
                }
            })
            it.systemProperty("roborazzi.test.record", "true")
            // Robolectric downloads Android itself, outside Gradle. Same copy as in settings.gradle.kts.
            it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
        }
    }
}

// Google Play never lets this change. Phone and watch must have the same one.
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { it.applicationId.set("io.github.tylerwarburton.app") }

dependencies {
    implementation(project(":protocol"))
    implementation(project(":ui"))
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.wear.compose:compose-material:1.4.0")
    implementation("androidx.wear:wear-input:1.1.0")
    // The recorder: its always-on screen, and the chip on the watch face.
    implementation("androidx.wear:wear:1.3.0")
    implementation("androidx.wear:wear-ongoing:1.0.0")
    implementation("androidx.wear.compose:compose-foundation:1.4.0")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    // The logo while the app starts, at the size Google asks for on every Wear OS version.
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    implementation("androidx.wear:wear-remote-interactions:1.2.0")
    // Tiles, and small parts of the watch face. Newer tiles are built for a newer Kotlin than ours.
    implementation("androidx.wear.tiles:tiles:1.5.0")
    implementation("androidx.wear.protolayout:protolayout:1.3.0")
    implementation("androidx.concurrent:concurrent-futures:1.2.0")
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1")
    // Play services brings a Fragment version too old for the permission dialogs.
    constraints { implementation("androidx.fragment:fragment:1.8.5") }
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    // Screen tests: the real screens, drawn on the JVM (pictures land in build/shots).
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    // Draws the tiles in tests. Its styles are only found when it is part of the test build itself.
    // Guava stays out of the app: its empty stand-in would hide the ListenableFuture that the others bring.
    debugRuntimeOnly("androidx.wear.tiles:tiles-renderer:1.5.0") { exclude(group = "com.google.guava", module = "guava") }
    testImplementation("androidx.wear.tiles:tiles-renderer:1.5.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.32.2")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.32.2")
}
