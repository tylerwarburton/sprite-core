package dev.opencoms.phone

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import dev.opencoms.protocol.AboutBody
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.SetupStateBody
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** The newest phone and watch apps, as published by ci/build.sh (update.json). */
@Serializable
data class AppRelease(val version: String, val build: Int, val phone: AppFile, val watch: AppFile)

@Serializable
data class AppFile(val url: String, val sha256: String, val size: Long)

private const val DOWNLOADS = "https://github.com/tylerwarburton/sprite-core/releases/download/"

internal fun parseRelease(json: String): AppRelease? =
    runCatching { Protocol.json.decodeFromString(AppRelease.serializer(), json) }.getOrNull()?.takeIf { r ->
        listOf(r.phone, r.watch).all { it.url.startsWith(DOWNLOADS) && ".." !in it.url && it.sha256.matches(Regex("[0-9a-f]{64}")) && it.size > 0 }
    }

// ---------------------------------------------------------------- what to show

enum class PartState { GOOD, UPDATE, BUSY, PROBLEM, UNKNOWN }

/** One of the three things that carry a version. */
data class PartStatus(val state: PartState, val detail: String, val note: String? = null)

/** What the watch said about itself. */
sealed interface WatchVersion {
    data object Asking : WatchVersion
    /** out of reach after all, or from before this question */
    data object NoAnswer : WatchVersion
    /** connected, but doesn't know the question */
    data object TooOld : WatchVersion
    data class Is(val about: AboutBody) : WatchVersion
}

internal fun phoneStatus(version: String, build: Int, release: AppRelease?): PartStatus =
    if (release != null && release.build > build) PartStatus(PartState.UPDATE, "Version $version", "${release.version} is ready")
    else PartStatus(PartState.GOOD, "Version $version")

/** The watch should run what the phone runs. */
internal fun watchStatus(watch: Watch, phoneVersion: String, phoneBuild: Int): PartStatus {
    if (watch.link == WatchLink.NO_APP) return PartStatus(PartState.UNKNOWN, "App not installed")
    // It may have been updated since, so nothing to act on.
    if (watch.link == WatchLink.AWAY) return PartStatus(PartState.UNKNOWN, (watch.version as? WatchVersion.Is)?.let { "Version ${it.about.version}" } ?: "Not connected", "Not connected now")
    val old = PartStatus(PartState.UPDATE, "Old version", "Update it to match this phone")
    return when (val v = watch.version) {
        WatchVersion.Asking -> PartStatus(PartState.UNKNOWN, "Checking…")
        WatchVersion.TooOld -> old
        // Right next to the phone it would have answered. Far away, silence says nothing about its version.
        WatchVersion.NoAnswer -> if (watch.link == WatchLink.NEARBY) old else PartStatus(PartState.UNKNOWN, "Not answering")
        is WatchVersion.Is -> {
            val build = v.about.build ?: 0
            val detail = "Version ${v.about.version}"
            when {
                build < phoneBuild -> PartStatus(PartState.UPDATE, detail, "This phone has $phoneVersion")
                build > phoneBuild -> PartStatus(PartState.PROBLEM, detail, "Newer than this phone. Update the phone.")
                else -> PartStatus(PartState.GOOD, detail)
            }
        }
    }
}

internal const val OLD_COMPUTER = "Old version"

/** null when no computer is paired. */
internal fun computerStatus(relay: RelayState, reach: ComputerReach, setup: SetupStateBody?): PartStatus? {
    if (relay == RelayState.UNPAIRED) return null
    val detail = setup?.bridgeVersion?.let { "Version $it" }
    return when (reach) {
        ComputerReach.SILENT -> PartStatus(PartState.UNKNOWN, "Not running")
        ComputerReach.OLD -> PartStatus(PartState.PROBLEM, OLD_COMPUTER, "Close it on the computer, then run:")
        ComputerReach.WAITING -> PartStatus(PartState.UNKNOWN, "Checking…")
        ComputerReach.READY -> {
            val u = setup?.update
            val to = u?.version ?: "A new version"
            when (u?.state) {
                "waiting" -> PartStatus(PartState.UPDATE, detail ?: "Connected", "$to goes in at the next pause")
                "updating" -> PartStatus(PartState.BUSY, "Updating…", u.version)
                "failed" -> PartStatus(PartState.PROBLEM, detail ?: "Connected", "$to didn't work" + (u.note?.let { ": $it" } ?: ""))
                "current" -> PartStatus(PartState.GOOD, detail ?: "Connected")
                // It can't update itself, or it is newer than this app.
                else -> PartStatus(PartState.UNKNOWN, detail ?: "Connected")
            }
        }
    }
}

// ---------------------------------------------------------------- this phone's own update

sealed interface Install {
    data object Idle : Install
    data class Downloading(val part: Float) : Install
    /** Android is asking the person */
    data object Confirming : Install
    data class Failed(val note: String) : Install
}

/** Looks for a newer phone app and installs it. Android itself only accepts one signed with the same key. */
class Updates(private val context: Context, private val scope: CoroutineScope) {
    private val _release = MutableStateFlow<AppRelease?>(null)
    val release: StateFlow<AppRelease?> = _release.asStateFlow()

    private val _install = MutableStateFlow<Install>(Install.Idle)
    val install: StateFlow<Install> = _install.asStateFlow()

    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
    @Volatile private var checkedAt = 0L

    /** Looks at most every few hours, unless the person asks. */
    fun check(now: Boolean = false) {
        if (BuildConfig.PLAY) return // Google Play updates that build, and doesn't allow an app to do it itself
        if (!now && System.currentTimeMillis() - checkedAt < 6 * 3_600_000L) return
        scope.launch(Dispatchers.IO) {
            try {
                http.newCall(Request.Builder().url(UPDATE_JSON).header("Cache-Control", "no-cache").build()).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    _release.value = parseRelease(r.body!!.string())
                    checkedAt = System.currentTimeMillis()
                }
            } catch (e: Exception) {
                Log.i(TAG, "couldn't look for updates: ${e.message}")
            }
        }
    }

    /** Android asks once whether OpenComs may install apps. */
    fun allowed() = context.packageManager.canRequestPackageInstalls()

    fun askPermission(from: Context) {
        runCatching { from.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))) }
    }

    fun installPhone() {
        val r = _release.value ?: return
        if (_install.value is Install.Downloading) return
        _install.value = Install.Downloading(0f)
        scope.launch {
            try {
                withContext(Dispatchers.IO) { download(r.phone) }
            } catch (e: Exception) {
                Log.w(TAG, "update failed", e)
                _install.value = Install.Failed(if (e is WrongFile) "The download was damaged. Try again." else "The download didn't finish. Try again.")
            }
        }
    }

    private class WrongFile : IOException("not the published file")

    /** Streams the app straight into Android's installer, and only hands it over once it is exactly the published file. */
    private fun download(file: AppFile) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.size)
            // An app may replace itself without a question, once Android trusts it to.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            try {
                val hash = MessageDigest.getInstance("SHA-256")
                http.newCall(Request.Builder().url(file.url).build()).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    session.openWrite("app", 0, file.size).use { out ->
                        val input = r.body!!.byteStream()
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            done += n
                            if (done > file.size) throw WrongFile()
                            out.write(buf, 0, n)
                            hash.update(buf, 0, n)
                            _install.value = Install.Downloading(done.toFloat() / file.size)
                        }
                        session.fsync(out)
                    }
                }
                if (hash.digest().joinToString("") { "%02x".format(it) } != file.sha256) throw WrongFile()
                _install.value = Install.Confirming
                session.commit(resultTo(id))
            } catch (e: Exception) {
                session.abandon()
                throw e
            }
        }
    }

    private fun resultTo(id: Int): IntentSender {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(context, id, Intent(context, InstallResultReceiver::class.java), flags).intentSender
    }

    fun onResult(status: Int, message: String?) {
        Log.i(TAG, "install result $status: $message")
        _install.value = when (status) {
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Install.Idle
            PackageInstaller.STATUS_PENDING_USER_ACTION -> Install.Confirming
            PackageInstaller.STATUS_FAILURE_STORAGE -> Install.Failed("Not enough free space on this phone.")
            // A different signing key: Android never installs that over this app.
            PackageInstaller.STATUS_FAILURE_CONFLICT -> Install.Failed("This version has to be installed fresh: remove OpenComs, then install it again.")
            else -> Install.Failed("Android didn't install it. Try again.")
        }
    }

    companion object {
        private const val TAG = "OpenComsUpdate"
        private const val UPDATE_JSON = DOWNLOADS + "opencoms-dev/update.json"
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (ask != null) runCatching { context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        OpenComsApp.instance.hub.updates.onResult(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
