package dev.opencoms.phone

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.AiBadge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** An agent that asks at the relay to be let in. [number] is also in the person's browser. */
@Serializable
data class SignInRequest(val id: String, val name: String, val host: String, val number: String, val expiresAt: Long)

/** An agent the person let in. [name] is what it calls itself, [host] is where the sign-in went back to. */
@Serializable
data class SignedIn(val id: String, val name: String, val host: String, val createdAt: Long, val lastAt: Long)

/** [url]: the address without a key, for agents that can sign in. */
@Serializable
data class SignInList(val url: String, val requests: List<SignInRequest> = emptyList(), val connections: List<SignedIn> = emptyList())

/** Agents that sign in at the relay instead of having a key in their address. Only the phone can let one in. */
class SignIns(private val context: Context, private val scope: CoroutineScope, private val relay: RelayLink, private val notifier: Notifier) {
    private val _list = MutableStateFlow<SignInList?>(null)
    /** null: not known, or the relay is from before this */
    val list: StateFlow<SignInList?> = _list.asStateFlow()

    /** the app is on screen, so it asks there */
    @Volatile private var visible = false
    private val told = HashSet<String>()

    fun look() {
        scope.launch { relay.signIns().onSuccess(::show) }
    }

    fun onScreen(on: Boolean) {
        visible = on
        if (!on) return
        notifier.keepOnly(PREFIX, emptySet())
        look()
    }

    suspend fun allow(id: String, yes: Boolean): Boolean = relay.answerSignIn(id, yes).also { it.onSuccess(::show); if (it.isFailure) look() }.isSuccess

    fun remove(id: String) {
        scope.launch { relay.removeSignIn(id).onSuccess(::show) }
    }

    fun clear() {
        _list.value = null
    }

    @Synchronized
    private fun show(now: SignInList?) {
        _list.value = now
        for (r in now?.requests.orEmpty()) {
            if (!told.add(r.id) || visible) continue
            notifier.notify(PREFIX + r.id, "${r.name} wants to connect", "Open to allow it", Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), Notifier.Channel.APPROVALS)
        }
        notifier.keepOnly(PREFIX, now?.requests.orEmpty().mapTo(HashSet()) { PREFIX + it.id })
    }

    private companion object {
        const val PREFIX = "signin:"
    }
}

/** Lies over whatever is on screen until the person decides. [above]: what is even more urgent. */
@Composable
internal fun SignInAsk(r: SignInRequest, above: @Composable () -> Unit = {}, onAnswer: suspend (Boolean) -> Boolean) {
    val scope = rememberCoroutineScope()
    var busy by remember(r.id) { mutableStateOf(false) }
    var failed by remember(r.id) { mutableStateOf(false) }
    val answer = { yes: Boolean ->
        busy = true
        failed = false
        scope.launch {
            failed = !onAnswer(yes)
            busy = false
        }
        Unit
    }
    // Nothing below may be touched.
    Column(Modifier.fillMaxSize().background(Bg).pointerInput(Unit) {}.safeDrawingPadding().padding(horizontal = 24.dp)) {
        above()
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // The name is only what it says about itself. Where it goes back to is checked.
            Reach.all.firstOrNull { r.host in it.hosts }?.let {
                AiBadge(Brands.of(it.brand), "idle", Modifier.size(88.dp))
                Spacer(Modifier.height(24.dp))
            }
            Text("${r.name} wants to connect", color = Ink, fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text("From ${r.host}. It can then message you.", color = Muted, fontSize = 16.sp, lineHeight = 23.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(40.dp))
            Text(r.number, color = Ink, fontSize = 52.sp, letterSpacing = 4.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text("Allow it only if your browser shows this number", color = Muted, fontSize = 16.sp, lineHeight = 23.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(40.dp))
            BigButton(if (busy) "One moment…" else "Allow", enabled = !busy) { answer(true) }
            Spacer(Modifier.height(4.dp))
            QuietButton("Don't allow") { if (!busy) answer(false) }
            if (failed) {
                Spacer(Modifier.height(12.dp))
                Text("That didn't work. Connect again in your browser.", color = Bad, fontSize = 14.sp, textAlign = TextAlign.Center)
            }
        }
    }
}
