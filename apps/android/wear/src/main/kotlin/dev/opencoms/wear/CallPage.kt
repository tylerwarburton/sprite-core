package dev.opencoms.wear

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import dev.opencoms.protocol.AiBrand
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.delay

/** An agent rings: who and why, and two buttons. It closes by itself when it has rung long enough. */
@Composable
internal fun CallPage(call: WatchHub.Call, brand: AiBrand, onAnswer: () -> Unit, onLater: () -> Unit, onOver: () -> Unit) {
    LaunchedEffect(call) {
        delay(call.until - SystemClock.elapsedRealtime())
        onOver()
    }
    TakeOver(brand, call.name, call.why, "Answer", onAnswer, onLater)
}

/** One thing on the whole screen: who, what, and two ways out of it. */
@Composable
internal fun TakeOver(brand: AiBrand, name: String, text: String, yes: String, onYes: () -> Unit, onLater: () -> Unit) {
    BackHandler(onBack = onLater)
    BoxWithConstraints(
        // Keeps a touch here from reaching the page underneath, which listens while it's held.
        Modifier.fillMaxSize().background(Color.Black).clickable(remember { MutableInteractionSource() }, indication = null) {},
    ) {
        val d = minOf(maxWidth, maxHeight)
        // The words get what the buttons leave. With large letters the logo makes room.
        Column(Modifier.fillMaxSize().padding(top = d * 0.06f, bottom = d * 0.13f + 51.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            AiBadge(brand, "surprised", Modifier.size(d * if (LocalDensity.current.fontScale > 1.1f) 0.15f else 0.22f))
            Text(name, color = Color.White, fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = d * 0.8f).padding(top = 2.dp))
            Text(text, color = Color.White, fontSize = 14.sp, lineHeight = 17.sp, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).widthIn(max = d * 0.84f))
        }
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = d * 0.13f)) {
            Row(Modifier.width(d * 0.77f).height(48.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Choice("Later", Color.White, Color(0xFF2A3342), true, left = true, right = false, Modifier.weight(1f), onLater)
                Choice(yes, Color(0xFF0E1116), Color(0xFF68D391), true, left = false, right = true, Modifier.weight(1f), onYes)
            }
        }
    }
}

/**
 * A call, or a message or request that has just come, over a dark or locked watch. Google doesn't promise that a watch
 * opens it by itself; where it doesn't, the notification is there. The message itself comes after unlocking.
 */
class CallActivity : ComponentActivity() {
    private val hub get() = (application as WatchApp).hub

    /** What is on this screen, so that closing it doesn't put off the next one, which may have come meanwhile. */
    private var call: WatchHub.Call? = null
    private var alert: WatchHub.Alert? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val locked = getSystemService(KeyguardManager::class.java).isDeviceLocked
        setContent {
            MaterialTheme {
                Upright {
                    val ringing by hub.ringing.collectAsStateWithLifecycle()
                    val waiting by hub.alert.collectAsStateWithLifecycle()
                    val now = ringing
                    val news = waiting
                    SideEffect {
                        if (!isFinishing) {
                            call = now
                            alert = news
                        }
                    }
                    LaunchedEffect(now, news) { if (now == null && news == null) finish() }
                    if (now != null) {
                        CallPage(now, Brands.of(now.kind, now.name), onAnswer = { startActivity(hub.answerIntent(now.agent)) }, onLater = { hub.stopRinging() }, onOver = { hub.ringOver(now) })
                    } else if (news != null) {
                        TakeOver(Brands.of(news.kind, news.name), news.name, if (locked) "Unlock to read it" else news.text, "Open", onYes = { open(news) }, onLater = { putOff(news) })
                    }
                }
            }
        }
    }

    private fun open(news: WatchHub.Alert) {
        startActivity(news.open)
        hub.dropAlert(news)
    }

    /** It may be reading itself out. */
    private fun putOff(news: WatchHub.Alert) {
        hub.speaker.stop()
        hub.dropAlert(news)
    }

    /** Swiped away is "Later" too. */
    override fun onDestroy() {
        if (isFinishing) {
            call?.let { if (hub.ringing.value === it) hub.stopRinging() }
            alert?.let { if (hub.alert.value === it) putOff(it) }
        }
        super.onDestroy()
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
