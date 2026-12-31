package dev.opencoms.phone

import android.app.Application
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.util.Log
import java.io.File

/**
 * The phone's assistant button, once the person chose OpenComs for it in the phone's settings: it opens [TalkActivity],
 * which listens at once, and keeps a picture of what was on screen for it.
 *
 * Android keeps the assistant's process alive all the time, and [Hub] stays connected for as long as its process lives.
 * So these run in a process of their own, which holds nothing and only starts the page ([Assist.isHere]).
 * From Android 12 on (`@bool/assist`): older versions take the assistant's speech recognition along, and this has none.
 */
class AssistService : VoiceInteractionService()

class AssistSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?) = AssistSession(this)
}

class AssistSession(context: Context) : VoiceInteractionSession(context) {
    private val main = Handler(Looper.getMainLooper())
    private val late = Runnable { talk(null) }
    private var waiting = false

    /** The page is an ordinary screen, so what an agent opens can come on top of it. */
    override fun onPrepareShow(args: Bundle?, showFlags: Int) = setUiEnabled(false)

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        waiting = true
        main.removeCallbacks(late)
        // The picture first: otherwise it would show our own page.
        if (showFlags and SHOW_WITH_SCREENSHOT != 0) main.postDelayed(late, SHOT_MS) else talk(null)
    }

    /** Null when the person switched that off in the phone's settings, or the app on screen doesn't allow it. */
    override fun onHandleScreenshot(screenshot: Bitmap?) = talk(screenshot)

    private fun talk(shot: Bitmap?) {
        if (!waiting) return
        waiting = false
        main.removeCallbacks(late)
        val kept = Assist.keep(context, shot)
        try {
            context.startActivity(Assist.talk(context, kept).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: RuntimeException) {
            Log.w("OpenComs", "can't open the page to talk", e) // not our own log: that belongs to the other process
        }
        hide()
    }

    private companion object {
        const val SHOT_MS = 1_500L
    }
}

internal object Assist {
    /** What the picture lies under in [ChatFiles], apart from what waits in the chat itself. */
    const val TRAY = "assist"

    /** This process is only there for the button. */
    fun isHere(): Boolean = Build.VERSION.SDK_INT >= 28 && Application.getProcessName().endsWith(":assist")

    fun talk(context: Context, screen: File?): Intent =
        Intent(context, TalkActivity::class.java).putExtra(TalkActivity.EXTRA_ASSIST, true).putExtra(TalkActivity.EXTRA_SCREEN, screen?.name)

    private fun folder(context: Context) = File(context.cacheDir, "assist")

    /** Only ever one, until the page closes. */
    fun keep(context: Context, shot: Bitmap?): File? {
        folder(context).deleteRecursively()
        if (shot == null) return null
        return runCatching {
            val file = File(folder(context).apply { mkdirs() }, "Screen ${System.currentTimeMillis()}.jpg")
            file.outputStream().use { check(shot.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            file
        }.getOrNull()
    }

    fun kept(context: Context, name: String?): Uri? =
        name?.let { File(folder(context), File(it).name) }?.takeIf { it.isFile }?.let(Uri::fromFile)

    fun forget(shot: Uri?) {
        shot?.path?.let { File(it).delete() }
    }

    /** Who the button talks to: whoever the person talked to last, or else the first in their list. */
    fun contact(contacts: List<Hub.Contact>, chats: List<ChatItem>): String =
        chats.lastOrNull { said -> said.fromUser && contacts.any { it.id == said.agent } }?.agent ?: contacts.firstOrNull()?.id ?: Hub.DEMO

    /** Null: this phone can't give the button to OpenComs, or it's the Google Play build, which goes without (src/release/AndroidManifest.xml). */
    fun isOn(context: Context, play: Boolean = BuildConfig.PLAY): Boolean? {
        if (play || Build.VERSION.SDK_INT < 31) return null
        val roles = context.getSystemService(RoleManager::class.java)?.takeIf { it.isRoleAvailable(RoleManager.ROLE_ASSISTANT) } ?: return null
        return roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)
    }

    /** Android lets no app ask for it, so the person picks it on the phone's own page. */
    fun choose(context: Context) {
        for (page in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) {
            try {
                return context.startActivity(Intent(page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                // the next one
            }
        }
    }
}
