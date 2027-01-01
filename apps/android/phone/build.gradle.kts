import java.util.Base64
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
// The private key, once there is one (docs/RELEASING.md). It signs only the Google Play build, see buildTypes.
val privateKey: String? = System.getenv("OPENCOMS_KEYSTORE_BASE64")?.takeIf { it.isNotBlank() }
// Which Firebase project wakes the phone (docs/HOSTED_RELAY.md). Google puts these four in every app, so they aren't secret.
val firebase = Properties().apply {
    rootProject.file("firebase.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}
val firebaseValues = listOf("project", "app", "key", "sender")

android {
    namespace = "dev.opencoms.phone"
    compileSdk = 36

    defaultConfig {
        // Phone and watch MUST share applicationId and signing key for the Wear Data Layer.
        applicationId = "dev.opencoms"
        minSdk = 26
        targetSdk = 36
        // Google Play wants a different number for phone and watch, so the shared one is BuildConfig.BUILD.
        versionCode = (buildNumber ?: 1) * 10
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
            signingConfig = signingConfigs.getByName("debug")
            versionNameSuffix = "-dev"
            buildConfigField("boolean", "PLAY", "false")
            for (k in firebaseValues) buildConfigField("String", "FIREBASE_${k.uppercase()}", "\"${firebase.getProperty(k, "")}\"")
            buildConfigField("boolean", "LETTERS_ONLY", "false")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (privateKey != null) "private" else "debug")
            buildConfigField("boolean", "PLAY", "true")
            // No push from Google Play yet: the privacy policy and Google's data form have to say it first (ci/build.sh checks).
            for (k in firebaseValues) buildConfigField("String", "FIREBASE_${k.uppercase()}", "\"\"")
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
    packaging.jniLibs {
        // Compressed, or the app would grow by 36 MB instead of 14.
        useLegacyPackaging = true
        // Kokoro needs a 64-bit phone. The small helper library stays, so the app still installs on the others.
        excludes += listOf("lib/armeabi-v7a/libonnxruntime.so", "lib/x86/libonnxruntime.so", "lib/x86_64/libonnxruntime.so")
    }
    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            // Gradle's 512 MB no longer holds all the tests with their pictures.
            it.maxHeapSize = "1g"
            // The CI log is all there is to look at when a test fails.
            it.testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            // How long each class took. When the time runs out, the one after the last line here was at it.
            it.addTestListener(object : TestListener {
                override fun beforeSuite(suite: TestDescriptor) {}
                override fun afterSuite(suite: TestDescriptor, result: TestResult) {
                    if (suite.className != null) println("${suite.className}: ${(result.endTime - result.startTime) / 1000} s")
                }
                override fun beforeTest(test: TestDescriptor) {}
                override fun afterTest(test: TestDescriptor, result: TestResult) {
                    val s = (result.endTime - result.startTime) / 1000
                    if (s >= 10) println("${test.className}, ${test.name}: $s s")
                    // "Uncaught exceptions before the test started" keeps the real one in here, and Gradle doesn't show it.
                    result.exception?.suppressed?.forEach { println("${test.className}, ${test.name}: ${it.stackTraceToString().lines().take(20).joinToString("\n")}") }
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
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Runs the Kokoro voice (Kokoro.kt).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    // Small copies of videos for the watch. 1.11 and up are built for a newer Kotlin than ours.
    implementation("androidx.media3:media3-transformer:1.10.1")
    implementation("androidx.media3:media3-effect:1.10.1")
    implementation("androidx.media3:media3-common:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    // Play services bring in a Fragment too old for asking for the microphone (TalkActivity).
    constraints { implementation("androidx.fragment:fragment:1.8.5") }
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.core:core-remoteviews:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    implementation("com.google.firebase:firebase-messaging:24.1.0")
    // Comes with messaging anyway; named here to delete this phone's ID after unlinking (Push.kt).
    implementation("com.google.firebase:firebase-installations:18.0.0")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    // Screen tests: the real screens, drawn on the JVM (pictures land in build/shots).
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    // The same with the library for computers, to run a small stand-in model.
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.32.2")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.32.2")
}
