package dev.opencoms.wear

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.provider.Settings
import dev.opencoms.ui.Log
import dev.opencoms.protocol.AppFile
import dev.opencoms.protocol.AppRelease
import dev.opencoms.ui.RecorderCore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

sealed interface UpdateStep {
    data object Idle : UpdateStep
    data class Downloading(val part: Float) : UpdateStep
    data object Installing : UpdateStep
    data class Failed(val note: String) : UpdateStep
}

internal val UpdateStep.busy get() = this is UpdateStep.Downloading || this == UpdateStep.Installing

/** What the update button says, or null when there is nothing to update. */
internal fun updateLabel(step: UpdateStep, release: AppRelease?, build: Int): String? = when (step) {
    is UpdateStep.Downloading -> "Downloading ${(step.part * 100).toInt()}%"
    UpdateStep.Installing -> "Installing…"
    is UpdateStep.Failed, UpdateStep.Idle -> release?.takeIf { it.build > build }?.let { "Update to ${it.version}" }
}

internal class WrongFile : IOException("not the published file")

/** Copies exactly the published file, or throws. */
internal fun copyChecked(from: InputStream, to: OutputStream, file: AppFile, onPart: (Float) -> Unit) {
    val hash = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(64 * 1024)
    var done = 0L
    while (true) {
        val n = from.read(buf)
        if (n < 0) break
        done += n
        if (done > file.size) throw WrongFile()
        to.write(buf, 0, n)
        hash.update(buf, 0, n)
        onPart(done.toFloat() / file.size)
    }
    if (hash.digest().joinToString("") { "%02x".format(it) } != file.sha256) throw WrongFile()
}

private class RecordingBegan : IOException("a recording began meanwhile")

/** Looks for a newer watch app and installs it, without a computer. Android itself only accepts one signed with the same key. */
class WatchUpdates(private val context: Context, private val scope: CoroutineScope, private val recording: () -> Boolean = { false }) {
    private val _release = MutableStateFlow<AppRelease?>(null)
    val release: StateFlow<AppRelease?> = _release.asStateFlow()

    private val _step = MutableStateFlow<UpdateStep>(UpdateStep.Idle)
    val step: StateFlow<UpdateStep> = _step.asStateFlow()

    @Volatile private var checkedAt = 0L

    /** Looks at most every few hours, or every minute when the person is on the page that shows it. */
    fun check(now: Boolean = false) {
        if (BuildConfig.PLAY) return // Google Play updates that build, and doesn't allow an app to do it itself
        if (checkedAt != 0L && System.currentTimeMillis() - checkedAt < if (now) 60_000L else 6 * 3_600_000L) return
        scope.launch(Dispatchers.IO) {
            try {
                open(AppRelease.LATEST, null).use { _release.value = AppRelease.parse(it.readBytes().decodeToString()) }
                checkedAt = System.currentTimeMillis()
            } catch (e: Exception) {
                Log.i(TAG, "couldn't look for updates: ${e.message}")
            }
        }
    }

    fun install() {
        val r = _release.value ?: return
        if (_step.value is UpdateStep.Downloading || _step.value == UpdateStep.Installing) return
        if (recording()) { _step.value = UpdateStep.Failed(RecorderCore.UPDATE_LATER); return }
        if (!context.packageManager.canRequestPackageInstalls()) {
            askPermission()
            return
        }
        _step.value = UpdateStep.Downloading(0f)
        scope.launch(Dispatchers.IO) {
            try {
                overWifi { download(r.watch, it) }
            } catch (e: Exception) {
                Log.w(TAG, "update failed", e)
                _step.value = UpdateStep.Failed(if (e is RecordingBegan) RecorderCore.UPDATE_LATER else if (e is WrongFile) "The download was damaged. Try again." else "The download didn't finish. Try again.")
            }
        }
    }

    /** Android asks once whether OpenComs may install apps. Some watches have no screen for it, and Samsung's opens its general settings. */
    private fun askPermission() {
        val ask = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        _step.value = try {
            context.startActivity(ask)
            UpdateStep.Failed("Allow OpenComs to install apps. No switch for it? See the install guide.")
        } catch (e: RuntimeException) {
            Log.w(TAG, "no screen to allow installs", e)
            UpdateStep.Failed("A computer has to allow this once. See the install guide.")
        }
    }

    /** The app is 30 MB: over Bluetooth that takes minutes, so Wi-Fi first and Bluetooth only without it. */
    private suspend fun overWifi(use: (Network?) -> Unit) {
        val net = context.getSystemService(ConnectivityManager::class.java)
        val found = CompletableDeferred<Network?>()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { found.complete(network) }
            override fun onUnavailable() { found.complete(null) }
        }
        val wifi = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        net.requestNetwork(wifi, cb, WIFI_WAIT_MS)
        try {
            use(found.await())
        } finally {
            net.unregisterNetworkCallback(cb)
        }
    }

    private fun open(url: String, network: Network?): InputStream {
        val c = (network?.openConnection(URL(url)) ?: URL(url).openConnection()) as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.useCaches = false
        if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
        return c.inputStream
    }

    /** Streams the app straight into Android's installer, and only hands it over once it is exactly the published file. */
    private fun download(file: AppFile, network: Network?) {
        Log.i(TAG, if (network != null) "downloading over Wi-Fi" else "no Wi-Fi, downloading another way")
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
                open(file.url, network).use { from ->
                    session.openWrite("app", 0, file.size).use { out ->
                        copyChecked(from, out, file) { _step.value = UpdateStep.Downloading(it) }
                        session.fsync(out)
                    }
                }
                if (recording()) throw RecordingBegan()
                _step.value = UpdateStep.Installing
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                session.commit(PendingIntent.getBroadcast(context, id, Intent(context, InstallResultReceiver::class.java), flags).intentSender)
            } catch (e: Exception) {
                session.abandon()
                throw e
            }
        }
    }

    fun onResult(status: Int, message: String?) {
        Log.i(TAG, "install result $status: $message")
        _step.value = when (status) {
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateStep.Idle
            PackageInstaller.STATUS_PENDING_USER_ACTION -> UpdateStep.Installing
            PackageInstaller.STATUS_FAILURE_STORAGE -> UpdateStep.Failed("Not enough free space on this watch.")
            // A different signing key: Android never installs that over this app.
            PackageInstaller.STATUS_FAILURE_CONFLICT -> UpdateStep.Failed("This version has to be installed fresh, from a computer.")
            else -> UpdateStep.Failed("The watch didn't install it. Try again.")
        }
    }

    private companion object {
        const val TAG = "OpenComsUpdate"
        const val WIFI_WAIT_MS = 20_000
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val updates = WatchApp.instance.hub.updates
        updates.onResult(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) return
        @Suppress("DEPRECATION")
        val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        val shown = ask != null && runCatching { context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        if (!shown) updates.onResult(PackageInstaller.STATUS_FAILURE, "the watch has no screen to confirm it")
    }
}
