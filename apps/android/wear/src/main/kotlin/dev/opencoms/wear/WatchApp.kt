package dev.opencoms.wear

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import dev.opencoms.ui.DebugLog
import dev.opencoms.ui.DeviceHands
import dev.opencoms.ui.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.opencoms.protocol.AboutBody
import dev.opencoms.protocol.AgentsListResultBody
import dev.opencoms.protocol.Alerts
import dev.opencoms.protocol.AnswerButton
import dev.opencoms.protocol.Approval
import dev.opencoms.protocol.ApprovalActions
import dev.opencoms.protocol.ApprovalsDoBody
import dev.opencoms.protocol.ApprovalsStateBody
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Emotions
import dev.opencoms.protocol.EmptyBody
import dev.opencoms.protocol.DebugWire
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.FilePartBody
import dev.opencoms.protocol.Fixes
import dev.opencoms.protocol.MockAgent
import dev.opencoms.protocol.MsgAgentBody
import dev.opencoms.protocol.MsgReadBody
import dev.opencoms.protocol.MsgUserBody
import dev.opencoms.protocol.OpenWire
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.RecorderWire
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Progress
import dev.opencoms.protocol.StatusBody
import dev.opencoms.protocol.StopBody
import dev.opencoms.protocol.StatusStates
import dev.opencoms.protocol.Types
import dev.opencoms.protocol.UnsupportedBody
import dev.opencoms.protocol.bySentence
import dev.opencoms.protocol.hushed
import dev.opencoms.protocol.later
import dev.opencoms.protocol.short
import dev.opencoms.ui.ScreenShelf
import dev.opencoms.ui.open
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.tasks.await
import java.util.concurrent.ConcurrentHashMap

data class AgentState(
    val status: String? = null,
    val thinking: Boolean = false,
    val last: MsgAgentBody? = null,
    /** what the phone knows [last] by */
    val lastId: String? = null,
    val kind: String? = null,
    /** emotion driven by the latest status (received→listening, thinking, working→focused, done→happy, error→sad) */
    val mood: String? = null,
    /** what the agent works on now, if the computer can stop it, and the steps of its plan */
    val stopId: String? = null,
    val progress: Progress? = null,
    /** when the open question was asked, by SystemClock.elapsedRealtime */
    val asked: Long? = null,
    /** when a message that waited was opened, by the same clock */
    val opened: Long? = null,
)

/** Someone you can talk to, as the phone reported it (e.g. "Claude" wearing the sage face). */
data class Contact(val id: String, val name: String, val kind: String) {
    val isDemo: Boolean get() = kind == "mock"
}

class WatchApp : Application() {
    lateinit var hub: WatchHub
        private set
    lateinit var buttons: SideButtons
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        Brands.lettersOnly = BuildConfig.LETTERS_ONLY
        DebugLog.start(this)
        hub = WatchHub(this)
        hub.unsent.start()
        keepGlances(this, hub.scope, hub)
        buttons = SideButtons(this)
        buttons.recover()
        // Left over if Android ended the app while it was open.
        StayOpen.stop(this)
    }

    companion object {
        lateinit var instance: WatchApp
            private set
    }
}

/**
 * Watch-side state. Sends msg.user to the phone over the Data Layer; falls back
 * to the on-watch mock agent when the phone isn't reachable, so the app always
 * answers.
 */
class WatchHub(private val context: Context) {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val timeouts = ConcurrentHashMap<String, Job>()

    /** Kept messages that are on their way, and what to do once the phone has them. */
    private val underway = ConcurrentHashMap<String, () -> Unit>()

    private val _states = MutableStateFlow(Cast.all.associate { it.id to AgentState() })
    val states: StateFlow<Map<String, AgentState>> = _states.asStateFlow()

    /** Tests put their own phone here. */
    internal var listed: suspend () -> PhoneFinder.Listed? = ::listedPhone
    internal var carry: suspend (Envelope, String) -> Boolean = { env, node -> sendBytes(Protocol.WEAR_PATH, env.encode().toByteArray(Charsets.UTF_8), node) }
    internal var ackMs = ACK_TIMEOUT_MS

    internal val finder = PhoneFinder(
        scope, listed = { listed() }, nearby = { Wearable.getNodeClient(context).connectedNodes.await().filter { it.isNearby }.map { it.id } },
        ask = { send(Envelope.make(Types.AGENTS_LIST, EmptyBody(), from = Senders.WATCH), it) },
        wifi = WifiHold(context)::set,
    )
    val phone: StateFlow<PhoneLink> = finder.link

    /** Short videos in answers. */
    internal var getFilm: GetFilm = Films(context, ::phoneNode)::get

    /** Small copies of pictures in recent answers, and the first picture of short videos, by attachment id. The phone sends them after the message. */
    private val _pictures = MutableStateFlow<Map<String, ImageBitmap>>(emptyMap())
    val pictures: StateFlow<Map<String, ImageBitmap>> = _pictures.asStateFlow()

    /** The app is in front and the screen is on. */
    @Volatile var foreground = false
        set(now) {
            if (now != field && DebugLog.on) Log.i(TAG, "${if (now) "in front" else "at rest"}, battery ${DebugLog.battery(context)}%")
            field = now
            if (now) dropAlert()
        }

    /** The person hasn't left the app. Stays true while the wrist is turned away and the screen rests. */
    @Volatile var open = false
        set(now) {
            field = now
            if (!now) speaker.stop()
        }

    /** The agent whose page is on screen, null on the other pages. Turning away from one that is talking stops it. */
    @Volatile var shown: String? = null
        set(now) {
            val before = field
            field = now
            if (before != null && before != now && speaker.playing.value?.agent == before) speaker.stop()
        }

    /** Answers (by question) of which a part came while the person was elsewhere, so the rest isn't spoken either. */
    private val missed = ConcurrentHashMap.newKeySet<String>()

    /** Questions from this watch whose answer began in time, or that failed: what still comes is part of the conversation. */
    private val going = ConcurrentHashMap.newKeySet<String>()

    /** The person asked on this watch a moment ago. Everything else is a message, which announces itself first ([announce]). */
    private fun isConversation(replyTo: String?) = waiting.isFor(replyTo) || (replyTo != null && replyTo in going)

    /** Only then is an answer spoken right away: the person is still with this agent, and looking or waiting for it. */
    private fun isHere(agent: String, replyTo: String?) =
        open && shown == agent && isConversation(replyTo) && (foreground || waiting.isFor(replyTo)) && !isOvertaken(agent, replyTo)

    /**
     * The person has asked this agent something else since, or more of what was kept is about to go out. The next answer
     * would take this one's place before anyone has seen it, so it waits as a message instead.
     */
    private fun isOvertaken(agent: String, replyTo: String?): Boolean {
        val kept = mine[replyTo ?: return false] ?: return false
        return asked[agent]?.first != replyTo || (kept && unsent.waiting.value.any { it.agent == agent && it.id != replyTo })
    }

    /** Runs something a little later. Tests take the clock from here. */
    internal var later: (Long, () -> Unit) -> Unit = { ms, then ->
        scope.launch {
            delay(ms)
            then()
        }
    }

    /** The message that last buzzed, and when. */
    @Volatile private var announced: Pair<WaitingMessage, Long>? = null

    internal val alerts = MessageAlerts(context, scope)

    /** From the buzzes to the voice, with the screen off too. Lets go by itself. */
    private val awake = StayAwake(context, "message", PAUSE_MS + 1_000)

    /** Buzz, buzz, buzz, and who it's from. What comes after that is the person's choice, but nothing starts to talk out of nowhere. */
    private fun announce(message: WaitingMessage) {
        announced = message to SystemClock.elapsedRealtime()
        // An urgent one rings by itself.
        if (message.body.urgent != null) return
        // Elsewhere the notification buzzes, the same way, unless Do Not Disturb is on.
        if ((foreground || !mayNotify()) && !alerts.quiet) buzz(THREE)
        awake.set(true)
        later(PAUSE_MS) { afterBuzzes(message) }
    }

    private fun afterBuzzes(message: WaitingMessage) {
        val agent = message.agent
        if (message !in _messages.value || message.body.spoken.isBlank() || alerts.quiet || recorder.now.value != null) return
        val looking = open && foreground && shown == agent && _states.value[agent]?.last == message.body
        when (alerts.how) {
            Alerts.LOOK -> if (looking && !micOpen && speaker.playing.value == null) play(agent)
            Alerts.SPEAK -> if (looking || !alerts.charging) {
                // After whatever is being said, by an agent or by the person.
                aloud(message.body, agent, true, 0)
                // Nobody knows if it was heard, so it waits until the person looks.
                changeMessages { all -> all.map { if (it == message) it.copy(said = true) else it } }
                if (looking) seeShown()
            }
        }
    }

    /** The person looks at the watch. If it has just buzzed for the agent on screen, they hear why. */
    fun looked() {
        val (message, at) = announced ?: return
        if (message.agent == shown && message.body.urgent == null && SystemClock.elapsedRealtime() - at < LOOK_MS) later(LOOK_PAUSE_MS) { afterBuzzes(message) }
    }

    private val prefs = context.getSharedPreferences("opencoms_watch", Context.MODE_PRIVATE)

    /** What came while the person was elsewhere, newest last. Android may end the app before they look, so it's saved. */
    private val _messages = MutableStateFlow(
        prefs.getString("messages", null)?.let { runCatching { Protocol.json.decodeFromString(MESSAGES, it) }.getOrNull() }.orEmpty().map { it.copy(body = it.body.hushed()) },
    )
    val messages: StateFlow<List<WaitingMessage>> = _messages.asStateFlow()

    @Synchronized
    private fun changeMessages(f: (List<WaitingMessage>) -> List<WaitingMessage>) {
        val now = f(_messages.value).takeLast(MOST_MESSAGES)
        if (now == _messages.value) return
        _messages.value = now
        // Read on the phone, for example.
        _alert.update { a -> a?.takeIf { it.message == null || now.any { m -> m.agent == it.agent && m.body == it.message } } }
        prefs.edit().putString("messages", Protocol.json.encodeToString(MESSAGES, now)).apply()
    }

    /** Read on the phone. Its word can overtake the message itself. */
    private val readOnPhone = ArrayDeque<String>()

    private fun onReadOnPhone(ids: List<String>) {
        synchronized(readOnPhone) {
            readOnPhone += ids
            while (readOnPhone.size > MsgReadBody.MOST) readOnPhone.removeFirst()
        }
        val gone = _messages.value.filter { it.id in ids }
        if (gone.isEmpty()) return
        changeMessages { all -> all.filterNot { it.id in ids } }
        val left = _messages.value.map { it.agent }
        gone.map { it.agent }.distinct().filter { it !in left }.forEach { NotificationManagerCompat.from(context).cancel(it.hashCode()) }
    }

    /** Read here, and the phone doesn't know yet. Saved, because it may be out of reach for a while. */
    private var untold = prefs.getStringSet("read", null)?.toSet().orEmpty()
        set(now) {
            field = now
            prefs.edit().putStringSet("read", now).apply()
        }

    private fun readHere(ids: List<String>) {
        if (ids.isEmpty()) return
        synchronized(readOnPhone) { untold = (untold + ids).toList().takeLast(MsgReadBody.MOST).toSet() }
        tellRead()
    }

    private fun tellRead() {
        val ids = synchronized(readOnPhone) { untold }
        if (ids.isEmpty()) return
        scope.launch {
            val node = phoneNode() ?: return@launch
            if (send(Envelope.make(Types.MSG_READ, MsgReadBody(ids.toList()), from = Senders.WATCH), node)) synchronized(readOnPhone) { untold = untold - ids }
        }
    }

    /** Connected AIs, from the phone's agents.list.result; cached so the watch opens instantly. */
    private val _contacts = MutableStateFlow(loadContacts())
    val contacts: StateFlow<List<Contact>> = _contacts.asStateFlow()

    private fun loadContacts(): List<Contact> {
        val cached = prefs.getString("contacts", null)?.let {
            runCatching { Protocol.json.decodeFromString(AgentsListResultBody.serializer(), it).agents }.getOrNull()
        }.orEmpty()
        return cached.map { Contact(it.characterId, it.name, it.kind) }
            .ifEmpty { listOf(Contact("demo", "Demo", "mock")) }
    }

    /** Whom the person talked to last, for the tile and the watch face. */
    private val _recent = MutableStateFlow(prefs.getString("recent", null))
    val recent: StateFlow<String?> = _recent.asStateFlow()

    val speaker = Speaker(context)

    /** Body, contact id, append, how many segments came before. Tests listen in here. */
    internal var say: (MsgAgentBody, String, Boolean, Int) -> Unit =
        { body, agent, append, first -> speaker.speak(body, Cast.byId(agent), append, agent, first) }

    private val held = mutableListOf<() -> Unit>()

    /** While you talk, an answer that arrives waits its turn, or the microphone would hear it. */
    var micOpen = false
        set(open) {
            val now = synchronized(held) {
                field = open
                if (open) emptyList() else held.toList().also { held.clear() }
            }
            now.forEach { it() }
            // The phone's app listens meanwhile, and would be frozen in the middle of a longer message.
            if (open) waiting.asked(MIC) else waiting.over(MIC)
        }

    private fun aloud(body: MsgAgentBody, agent: String, append: Boolean, first: Int) {
        val wait = synchronized(held) { micOpen.also { if (it) held += { say(body, agent, append, first) } } }
        if (!wait) say(body, agent, append, first)
    }

    internal val waiting = Waiting(scope, StayAwake(context, "answer", Waiting.WAIT_MS + 5_000)::set) {
        phoneNode()?.let { send(Envelope.make(Types.PING, EmptyBody(), from = Senders.WATCH), it) }
    }

    val recorder = Recorder(context, scope, ::phoneNode)
    internal val debug = WatchDebug(context, scope) { WatchSetup.of(context, this) }
    val updates = WatchUpdates(context, scope, recording = { recorder.now.value != null })

    /** What agents want to do that needs an OK, oldest deadline first. The phone keeps this up to date. */
    private val _approvals = MutableStateFlow(ApprovalsStateBody("none", "unavailable"))
    val approvals: StateFlow<ApprovalsStateBody> = _approvals.asStateFlow()

    /** How sending an answer is going, by request. */
    private val _answers = MutableStateFlow<Map<String, String>>(emptyMap())
    val answers: StateFlow<Map<String, String>> = _answers.asStateFlow()

    /** What was said while there was no phone or no signal. */
    internal val unsent = Unsent(
        java.io.File(context.filesDir, "unsent"), scope, hear = ::hearKept, send = ::sendKept, tell = ::notice,
        awake = StayAwake(context, "unsent", Unsent.AWAKE_MS)::set, reach = { finder.reach() }, alarm = { UnsentAlarm.set(context, it) },
    )

    /** What was said to [agent] just now, for later. */
    fun keep(agent: String, sound: ByteArray) = unsent.add(agent, sound, _replying.getAndUpdate { null }?.takeIf { it.agent == agent }?.id)

    private suspend fun hearKept(m: UnsentMessage, sound: ByteArray): Heard {
        val speech = SpeechToPhone(scope, { PhoneVoice.get(context).ear(m.agent) }, {}, SystemClock::elapsedRealtime, mostMs = KEPT_MS)
        for (at in sound.indices step 3_200) speech.add(sound.copyOfRange(at, minOf(at + 3_200, sound.size)))
        speech.end()
        val began = finder.time()
        // The phone's app needs to stay awake for this, too.
        waiting.asked(m.id)
        val text = try { speech.run() } finally { waiting.over(m.id) }
        return when {
            !text.isNullOrBlank() -> Heard.Words(text.trim())
            speech.again -> Heard.Later(speech.away || !finder.heardSince(began))
            else -> Heard.Never(speech.problem ?: "Didn't catch that. Hold and talk.")
        }
    }

    /** Only an answer from the phone counts: sending to one that is off can look fine. */
    private suspend fun sendKept(m: UnsentMessage, text: String): Boolean {
        val node = phoneNode() ?: return false
        // Always the same id, so that it isn't asked twice if only the phone's answer got lost.
        val env = question(m.agent, text, m.replyTo).copy(id = m.id)
        val got = CompletableDeferred<Unit>()
        waiting.asked(m.id)
        nowAsked(m.agent, m.id, text, kept = true)
        underway[m.id] = {
            asking(m.agent, text)
            got.complete(Unit)
        }
        if (withTimeoutOrNull(ackMs) { send(env, node) && got.await() == Unit } == true) return true
        underway.remove(m.id)
        waiting.over(m.id)
        finder.onSilence()
        return false
    }

    /** The phone has this message, or already the answer to it. */
    private fun hasIt(id: String?) {
        timeouts.remove(id ?: return)?.cancel()
        underway.remove(id)?.invoke()
        unsent.arrived(id)
    }

    val opener = PhoneOpener(
        scope, node = ::phoneNode, send = { path, data, node -> sendBytes(path, data, node) }, start = { link, node -> PhoneOpener.startOnPhone(context, link, node) },
    )

    fun answer(a: Approval, allow: Boolean) {
        if (_answers.value[a.id] == SENDING) return
        _answers.update { it + (a.id to SENDING) }
        val body = ApprovalsDoBody(_approvals.value.session, if (allow) ApprovalActions.ALLOW else ApprovalActions.DENY, a.id, a.seen)
        scope.launch {
            val node = phoneNode()
            val sent = node != null && send(Envelope.make(Types.APPROVALS_DO, body, from = Senders.WATCH), node)
            // It leaves the list once the computer has the answer.
            if (sent) delay(ACK_TIMEOUT_MS)
            _answers.update { m -> if (a.id in m) m + (a.id to if (sent) "No answer yet. Try again." else "Can't reach your phone.") else m }
        }
    }

    private fun onApprovals(s: ApprovalsStateBody) {
        val before = _approvals.value.open.map { it.id }.toSet()
        _approvals.value = s
        val open = s.open.map { it.id }.toSet()
        _answers.update { m -> m.filterKeys { it in open } }
        val nm = NotificationManagerCompat.from(context)
        (before - open).forEach { nm.cancel(it.hashCode()) }
        _alert.update { a -> a?.takeIf { it.request == null || it.request in open } }
        s.open.filter { it.id !in before }.forEach {
            buzz()
            if (!foreground) notifyAsk(it)
        }
        wrist.watch(open.isNotEmpty())
    }

    /** The lock screen says only that someone asks, not what or for whom. */
    private fun notifyAsk(a: Approval, silent: Boolean = false) {
        val open = Intent(context, WatchActivity::class.java).putExtra(WatchActivity.EXTRA_ASK, a.id)
        val kind = _contacts.value.firstOrNull { it.id == a.agent }?.kind
        val alert = Alert(a.agent, a.agentName, kind, "Needs your OK", open, request = a.id).takeIf { !silent && mayTakeOver }
        post(a.id.hashCode(), "${a.agentName} needs your OK", "Tap to allow or deny", "Tap to allow or deny", null, open, Intent(context, WatchActivity::class.java).putExtra(WatchActivity.EXTRA_ASK_ON_PHONE, a.id), ASKS, silent, alert)
    }

    /** "Later" on a request: a notification keeps the way back to it. */
    fun later(a: Approval) = notifyAsk(a, silent = true)

    /** Wear OS keeps a watch that nobody wears silent, for example on its charger. So it says it again on the wrist. */
    internal val wrist = OnWrist(context) {
        val open = _approvals.value.open
        if (!foreground && open.isNotEmpty()) {
            open.forEach { notifyAsk(it) }
            buzz()
        }
    }

    init {
        // First-run greeting so the watch is alive before anything is paired (SPEC §6.1).
        _states.update { m -> m + ("demo" to AgentState(last = Emotions.reply(MockAgent.DEMO_GREETING))) }
    }

    private fun setState(agent: String, f: (AgentState) -> AgentState) =
        _states.update { m -> m + (agent to f(m[agent] ?: AgentState())) }

    /** The app is in front: is the phone there? */
    fun lookForPhone() = finder.open()

    fun stopLooking() = finder.close()

    /** Where to reach the phone right now, or null. */
    suspend fun phoneNode(): String? = finder.node()

    /** The agent whose answer is on screen now, so that Reply can be about it. */
    @Volatile var reading: String? = null

    /** What the next words answer: a message the same AI wrote outside this chat, after a tap on Reply. Otherwise they go to the agent on the computer. */
    data class ReplyTo(val agent: String, val id: String, val via: String)
    private val _replying = MutableStateFlow<ReplyTo?>(null)
    val replying: StateFlow<ReplyTo?> = _replying.asStateFlow()

    /** A tap on Reply, or on a button in the message. A second tap on Reply takes it back. */
    fun replyToThis(agent: String, toggle: Boolean = false) {
        val st = _states.value[agent]
        val via = st?.last?.via
        val to = if (via != null && st.lastId != null) ReplyTo(agent, st.lastId, via) else null
        _replying.value = to.takeUnless { toggle && it == _replying.value }
    }

    /** The person begins to talk: a reply only if that message is still the one on screen. */
    fun startTalking(agent: String) {
        val id = _states.value[agent]?.takeIf { reading == agent }?.lastId
        _replying.update { it?.takeIf { r -> r.agent == agent && r.id == id } }
    }

    fun hint(agentId: String, text: String) {
        _replying.value = null
        setState(agentId) { it.copy(status = text, thinking = false, last = null) }
    }

    /** About an earlier message, so it leaves alone what is being said right now. */
    private fun notice(agentId: String, text: String) {
        setState(agentId) { if (it.thinking) it else it.copy(status = text, last = null) }
        buzz()
    }

    /** A button in an answer. What no app on the watch can do opens on the phone. */
    fun press(agentId: String, b: AnswerButton, context: Context) {
        speaker.stop()
        when {
            b is AnswerButton.Reply -> {
                replyToThis(agentId)
                sendText(agentId, b.label)
            }
            b.open(context) -> Unit
            b is AnswerButton.Place -> opener.link("https://www.google.com/maps/search/?api=1&query=" + Uri.encode(b.place))
            else -> opener.chat(agentId)
        }
    }

    /** What the person filled in on pages from agents. */
    internal val screens = ScreenShelf(context)

    /** A filled-in page answers the message it came with. */
    fun sendFilled(agentId: String, text: String) {
        speaker.stop()
        sendText(agentId, text, about = _states.value[agentId]?.lastId)
    }

    /** The agent ends what it is doing for this message, and says so itself. */
    fun stop(agentId: String, id: String) {
        buzz()
        setState(agentId) { it.copy(status = "Stopping…", stopId = null, progress = null) }
        scope.launch {
            val node = phoneNode()
            if (node == null || !send(Envelope.make(Types.STOP, StopBody(id), from = Senders.WATCH, agent = agentId), node)) {
                setState(agentId) { if (it.thinking) it.copy(status = "Can't reach your phone.", stopId = id) else it }
            }
        }
    }

    /** [about]: the message it answers, where that isn't up to Reply. */
    fun sendText(agentId: String, text: String, about: String? = null) {
        val clean = text.trim()
        val replyTo = _replying.getAndUpdate { null }?.takeIf { it.agent == agentId }?.id ?: about ?: _states.value[agentId]?.let { s -> s.lastId.takeIf { s.last?.later != null && s.last.via == null } }
        if (clean.isEmpty()) {
            setState(agentId) { it.copy(status = "Didn't catch that. Hold and talk.", thinking = false) }
            return
        }
        val env = question(agentId, clean, replyTo)
        asking(agentId, clean)
        scope.launch {
            val node = phoneNode()
            if (node != null && post(env, agentId, clean, node, replyTo)) return@launch
            if (_contacts.value.firstOrNull { it.id == agentId }?.isDemo == true) {
                localReply(agentId, clean, env.id, "Phone not connected, demo reply")
                return@launch
            }
            saveForLater(agentId, clean, replyTo, env.id)
        }
    }

    private fun saveForLater(agentId: String, text: String, replyTo: String?, id: String) {
        hint(agentId, Unsent.SAVED)
        buzz()
        unsent.add(agentId, text, replyTo, id)
    }

    private fun question(agentId: String, text: String, replyTo: String?) =
        Envelope.make(Types.MSG_USER, MsgUserBody(text = text, replyTo = replyTo, shows = Protocol.SHOWS + Protocol.SCREEN), from = Senders.WATCH, agent = agentId)

    private fun asking(agentId: String, text: String) {
        setState(agentId) { it.copy(status = "“${text.take(60)}”", thinking = true, stopId = null, progress = null, asked = SystemClock.elapsedRealtime()) }
        if (_recent.value == agentId) return
        _recent.value = agentId
        prefs.edit().putString("recent", agentId).apply()
    }

    /** Off to the phone. False when it certainly didn't get there. */
    private suspend fun post(env: Envelope, agentId: String, text: String, node: String, replyTo: String?): Boolean {
        waiting.asked(env.id)
        nowAsked(agentId, env.id, text)
        timeouts[env.id] = scope.launch {
            delay(ackMs)
            timeouts.remove(env.id) ?: return@launch
            finder.onSilence()
            if (_contacts.value.firstOrNull { it.id == agentId }?.isDemo == true) {
                localReply(agentId, text, env.id, "Phone didn't answer, demo reply")
            } else {
                waiting.over(env.id)
                saveForLater(agentId, text, replyTo, env.id)
            }
        }
        if (send(env, node)) {
            asking(agentId, text)
            return true
        }
        // Too late: the wait is over, and it was saved then.
        val timeout = timeouts.remove(env.id) ?: return true
        timeout.cancel()
        waiting.over(env.id)
        return false
    }

    /** Demo answers itself on the watch. A real AI never gets a made-up reply. */
    private suspend fun localReply(agentId: String, text: String, replyTo: String, note: String) {
        if (waiting.isFor(replyTo)) going += replyTo
        waiting.over(replyTo)
        delay(400)
        val body = Emotions.reply(MockAgent.reply(Cast.byId(agentId), text), replyTo = replyTo)
        deliver(agentId, body, note)
    }

    /** [node]: the phone it came from. */
    fun onEnvelope(env: Envelope, node: String? = null) {
        node?.let(finder::onHeard)
        recorder.phoneSeen()
        unsent.kick(here = false)
        val agent = env.agent ?: "demo"
        when (env.type) {
            Types.STATUS -> {
                val s = env.bodyAs<StatusBody>()
                hasIt(s.about)
                if (s.state == StatusStates.ERROR) {
                    s.about?.takeIf(waiting::isFor)?.let { going += it }
                    waiting.over(s.about)
                    s.about?.let { missed -= it }
                }
                if (s.state == StatusStates.WORKING) s.about?.let { parts.onPause(it) }
                val label = when (s.state) {
                    StatusStates.RECEIVED -> "Got it"
                    StatusStates.THINKING -> "Thinking…"
                    StatusStates.WORKING -> s.note ?: "Working…"
                    // "Sent. An answer can take a while."
                    StatusStates.DONE -> s.note
                    else -> s.note ?: "Something went wrong"
                }
                val mood = when (s.state) {
                    StatusStates.RECEIVED -> "listening"
                    StatusStates.THINKING -> "thinking"
                    StatusStates.WORKING -> "focused"
                    StatusStates.DONE -> "happy"
                    else -> "sad"
                }
                val sent = s.state == StatusStates.DONE && s.note != null
                if (sent) waiting.over(s.about)
                setState(agent) {
                    val going = s.state in setOf(StatusStates.RECEIVED, StatusStates.THINKING, StatusStates.WORKING)
                    it.copy(status = label, mood = mood, last = it.last.takeUnless { sent }, thinking = going, stopId = s.about.takeIf { going && s.canStop == true }, progress = s.progress.takeIf { going })
                }
            }
            Types.MSG_AGENT_PART -> {
                val part = env.bodyAs<dev.opencoms.protocol.MsgAgentPartBody>()
                hasIt(part.replyTo)
                val upd = parts.onPart(part) ?: return
                if (!isOvertaken(agent, part.replyTo)) setState(agent) { it.copy(last = Emotions.reply(upd.shown).bySentence(), status = null, thinking = false, mood = part.emotion) }
                if (waiting.isFor(part.replyTo)) going += part.replyTo
                if (!isHere(agent, part.replyTo)) missed += part.replyTo
                if (part.seq == 0 && part.replyTo !in missed) buzz()
                if (part.replyTo !in missed) {
                    var first = upd.before
                    upd.speak.forEach { sp ->
                        val piece = Emotions.reply(sp.text, defaultEmotion = sp.emotion ?: "talking").bySentence()
                        aloud(piece, agent, sp.seq > 0, first)
                        first += piece.segments.size
                    }
                }
            }
            Types.MSG_AGENT -> {
                // Whatever the agent wrote, only a few sentences are spoken here. The text stays whole for "More".
                val body = env.bodyAs<MsgAgentBody>().hushed().short().let { b ->
                    // Never shown here (pictures come by themselves), and too big to keep.
                    b.copy(attachments = b.attachments?.map { it.copy(thumb = null) })
                }
                hasIt(body.replyTo)
                deliver(agent, body, null, parts.onFinal(body.replyTo, body.spoken), env.id)
                waiting.over(body.replyTo)
                body.urgent?.let { ring(agent, it) }
            }
            Types.AGENTS_LIST_RESULT -> {
                val body = env.bodyAs<AgentsListResultBody>()
                val list = body.agents
                prefs.edit().putString("contacts", Protocol.json.encodeToString(AgentsListResultBody.serializer(), body)).apply()
                _contacts.value = list.map { Contact(it.characterId, it.name, it.kind) }
                    .ifEmpty { listOf(Contact("demo", "Demo", "mock")) }
                _states.update { m -> m.mapValues { (id, st) -> st.copy(kind = list.firstOrNull { it.characterId == id }?.kind ?: st.kind) } }
                tellRead()
            }
            Types.APPROVALS_STATE -> onApprovals(env.bodyAs())
            Types.MSG_READ -> onReadOnPhone(env.bodyAs<MsgReadBody>().ids)
            Types.FILE_PART -> {
                val part = env.bodyAs<FilePartBody>()
                val bytes = part.b64?.let { java.util.Base64.getDecoder().decode(it) } ?: return
                val picture = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() ?: return
                _pictures.update { m -> (m + (part.id to picture)).let { all -> if (all.size > PICTURES) all - all.keys.first() else all } }
            }
            Types.URGENT_STOP -> stopRinging(tellPhone = false)
            // The phone has checked that the agent may.
            Types.DEVICE_DO -> reply(Envelope.make(Types.DEVICE_DID, hands.act(env.id, agent, env.bodyAs()), from = Senders.WATCH, agent = agent))
            Types.PONG -> {}
            Types.MOOD -> setState(agent) { it.copy(mood = env.bodyAs<dev.opencoms.protocol.MoodBody>().emotion) }
            // The phone says when the two don't match; the watch only answers.
            Types.ABOUT -> reply(Envelope.make(Types.ABOUT, AboutBody(BuildConfig.VERSION_NAME.removeSuffix("-dev"), BuildConfig.BUILD), from = Senders.WATCH))
            Types.UNSUPPORTED -> Log.w(TAG, "the phone is too old for ${env.bodyAs<UnsupportedBody>().type}")
            else -> reply(Envelope.make(Types.UNSUPPORTED, UnsupportedBody(env.type, env.id), from = Senders.WATCH))
        }
    }

    private fun reply(env: Envelope) {
        scope.launch { phoneNode()?.let { send(env, it) } }
    }

    /** tail = what streamed parts haven't said yet (null or the full text = nothing was streamed). */
    private fun deliver(agent: String, body: MsgAgentBody, note: String?, tail: String? = null, id: String? = null) {
        if (body.problem != null) return failed(agent, body, id)
        val streamed = tail != null && tail != body.spoken
        if (!isOvertaken(agent, body.replyTo)) setState(agent) { it.copy(last = body, lastId = id, status = note, thinking = false, mood = null) }
        val here = isHere(agent, body.replyTo)
        val talking = isConversation(body.replyTo)
        val known = !here && id != null && synchronized(readOnPhone) { id in readOnPhone }
        val cut = body.replyTo?.let { missed.remove(it) } == true
        body.replyTo?.let { going -= it }
        if (here && (!streamed || cut)) buzz()
        Log.i(TAG, "answer from $agent, screen ${if (foreground) "on" else "off"}, ${if (here) "spoken" else if (known) "read on the phone" else "announced as a message"}")
        if (here) {
            when {
                body.spoken.isBlank() -> {}
                // Back in time for the end: from the start, or it makes no sense.
                !streamed || cut -> aloud(body, agent, false, 0)
                tail!!.isNotEmpty() -> {
                    val rest = Emotions.reply(tail).bySentence()
                    aloud(rest, agent, true, (body.segments.size - rest.segments.size).coerceAtLeast(0))
                }
            }
            // With the screen off nobody knows if it was heard, so it waits until the person looks.
            if (!foreground) changeMessages { it + WaitingMessage(agent, body, id, said = true) }
            else if (id != null) readHere(listOf(id))
        } else if (known) {
            return
        } else {
            val message = WaitingMessage(agent, body, id)
            changeMessages { it + message }
            announce(message)
        }
        // An urgent one rings by itself.
        // An answer to what was just asked is no surprise, and an app that rests on this agent's page shows it by itself.
        if (!foreground) notify(agent, body, silent = here || body.urgent != null, takeOver = !talking && !(open && shown == agent))
    }

    /** Something went wrong. It shows as a card and buzzes once, briefly. Nobody reads it out, now or later. */
    private fun failed(agent: String, body: MsgAgentBody, id: String?) {
        // It may have begun to answer.
        if (speaker.playing.value?.agent == agent) speaker.stop()
        val here = isHere(agent, body.replyTo)
        body.replyTo?.let {
            going -= it
            missed -= it
        }
        if (!isOvertaken(agent, body.replyTo)) setState(agent) { it.copy(last = body, lastId = id, status = null, thinking = false, mood = "sad") }
        Log.i(TAG, "error from $agent, screen ${if (foreground) "on" else "off"}")
        if (!here && id != null && synchronized(readOnPhone) { id in readOnPhone }) return
        if (here || !alerts.quiet) buzz()
        if (here && foreground) {
            if (id != null) readHere(listOf(id))
            return
        }
        changeMessages { it + WaitingMessage(agent, body, id, said = here) }
        if (!foreground) notify(agent, body, silent = true)
    }

    /** What this watch asked each agent last: the question's id and its words. */
    private val asked = ConcurrentHashMap<String, Pair<String, String>>()

    /** The latest questions from this watch, by id, and whether they were kept for a while before they went out. */
    private val mine = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, Boolean>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > MOST_MESSAGES
        },
    )

    private fun nowAsked(agent: String, id: String, text: String, kept: Boolean = false) {
        mine[id] = kept
        asked[agent] = id to text
    }

    /** The button on an error: its name and what it does. Null when a button can't help. */
    fun fixFor(agent: String, body: MsgAgentBody?): Pair<String, () -> Unit>? {
        val p = body?.problem ?: return null
        val question = asked[agent]?.takeIf { it.first == body.replyTo }?.second
        return when {
            // The same card is there, with the steps and the button to the right page.
            p.url != null || p.fix == Fixes.AGENT -> "Fix on phone" to { opener.chat(agent) }
            p.fix == Fixes.RETRY && question != null -> "Try again" to { sendText(agent, question) }
            else -> null
        }
    }

    private val parts = dev.opencoms.protocol.PartTracker(short = true)

    /** Shows and says the newest message that waits from [agent]. Older ones, and those of others, go on waiting. */
    fun openMessage(agent: String) = showMessage(agent, _messages.value.lastOrNull { it.agent == agent }?.body)

    /** From a notification, which brings its message along: Android may have ended the app since it came. */
    fun openMessage(agent: String, encoded: String?) =
        encoded?.let { runCatching { Protocol.json.decodeFromString(MsgAgentBody.serializer(), it).hushed() }.getOrNull() }?.let { showMessage(agent, it) } ?: openMessage(agent)

    private fun showMessage(agent: String, body: MsgAgentBody?) {
        if (body != null) setState(agent) { it.copy(last = body, lastId = _messages.value.lastOrNull { m -> m.agent == agent && m.body == body }?.id, status = null, mood = null, opened = SystemClock.elapsedRealtime()) }
        play(agent)
    }

    /** The answer on this agent's page, once more. */
    fun play(agent: String) {
        val last = _states.value[agent]?.last ?: return
        val opened = _messages.value.filter { it.agent == agent && it.body == last }
        changeMessages { it - opened.toSet() }
        readHere(opened.mapNotNull { it.id })
        NotificationManagerCompat.from(context).cancel(agent.hashCode())
        val body = last.takeIf { it.spoken.isNotBlank() } ?: return
        say(body, agent, false, 0)
    }

    /** The screen is on again and this agent's page still there: its answer from meanwhile is on it. */
    fun seeShown() {
        val agent = shown ?: return
        val last = _states.value[agent]?.last ?: return
        val seen = _messages.value.filter { it.said && it.agent == agent && it.body == last }
        if (seen.isEmpty()) return
        changeMessages { it - seen.toSet() }
        readHere(seen.mapNotNull { it.id })
        NotificationManagerCompat.from(context).cancel(agent.hashCode())
    }

    private fun buzz(effect: VibrationEffect = VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE)) {
        try {
            val v = context.getSystemService(Vibrator::class.java) ?: return
            v.vibrate(effect)
        } catch (e: Exception) {
            Log.w(TAG, "vibrate failed", e)
        }
    }

    /** What an AI wants the person to see now. It has the screen for itself until it's opened or put off. */
    data class Alert(val agent: String?, val name: String, val kind: String?, val text: String, val open: Intent, val message: MsgAgentBody? = null, val request: String? = null)
    private val _alert = MutableStateFlow<Alert?>(null)
    val alert: StateFlow<Alert?> = _alert.asStateFlow()

    /** Opened, or put off: the message still waits in the app and among the notifications. */
    fun dropAlert(only: Alert? = null) = _alert.update { if (only == null || it === only) null else it }

    /** Not on the charger, where it would light up the night, and not over a recording. */
    private val mayTakeOver get() = !alerts.quiet && !alerts.charging && recorder.now.value == null

    private fun notify(agent: String, body: MsgAgentBody, silent: Boolean, takeOver: Boolean = false) {
        val contact = _contacts.value.firstOrNull { it.id == agent }
        val open = Intent(context, WatchActivity::class.java).putExtra(WatchActivity.EXTRA_AGENT, agent).putExtra(WatchActivity.EXTRA_PLAY, true)
            .putExtra(WatchActivity.EXTRA_MESSAGE, Protocol.json.encodeToString(MsgAgentBody.serializer(), body))
        val name = listOfNotNull(contact?.name ?: "OpenComs", body.via).joinToString(" · ")
        val alert = Alert(agent, name, contact?.kind, body.summary, open, message = body).takeIf { takeOver && !silent && mayTakeOver }
        post(agent.hashCode(), name, body.summary, body.spoken.ifBlank { body.summary }, contact?.kind, open, Intent(context, WatchActivity::class.java).putExtra(WatchActivity.EXTRA_AGENT, agent).putExtra(WatchActivity.EXTRA_CHAT_ON_PHONE, agent), silent = silent, alert = alert)
    }

    /** An agent that rings now. [until]: when it gives up, in time since the watch started. */
    data class Call(val agent: String, val name: String, val kind: String?, val why: String, val until: Long)
    private val _ringing = MutableStateFlow<Call?>(null)
    /** Null too while Do Not Disturb is on: then there is only the notification. */
    val ringing: StateFlow<Call?> = _ringing.asStateFlow()

    /** Vibrates like a call for up to a minute, together with the phone. */
    internal fun ring(agent: String, why: String) {
        val contact = _contacts.value.firstOrNull { it.id == agent }
        val quiet = alerts.quiet
        Log.i(TAG, "call from $agent, app ${if (foreground) "in front" else "at rest"}${if (quiet) ", do not disturb" else ""}${if (alerts.charging) ", charging" else ""}")
        // It comes first, and whoever sees it has also seen that something waits.
        dropAlert()
        if (!quiet) _ringing.value = Call(agent, contact?.name ?: "OpenComs", contact?.kind, why, SystemClock.elapsedRealtime() + RING_MS)
        notifyCall(agent, contact, why)
        val call = _ringing.value
        if (quiet || call == null || alerts.charging) return
        // Not every watch repeats a notification's buzz, so the app does it itself.
        vibrate(RING_MS)
        // The notification's own buzz may have cut it short on older watches.
        awake.set(true)
        later(RING_PERIOD_MS) { if (_ringing.value === call) vibrate(RING_MS - RING_PERIOD_MS) }
    }

    /** It has an end, because Android may put the app to sleep meanwhile, and then nobody would stop it. */
    private fun vibrate(ms: Long) {
        val timings = longArrayOf(0) + List((ms / RING_PERIOD_MS).toInt()) { RING }.flatten()
        try {
            // As a ringtone it's allowed while the app isn't open.
            val ringtone = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            @Suppress("DEPRECATION") // the new way needs Android 13
            context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(timings, -1), ringtone)
        } catch (e: Exception) {
            Log.w(TAG, "vibrate failed", e)
        }
    }

    internal fun answerIntent(agent: String): Intent = Intent(context, WatchActivity::class.java).setAction(ACTION_ANSWER).putExtra(WatchActivity.EXTRA_AGENT, agent).putExtra(WatchActivity.EXTRA_PLAY, true)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** Google says that watches don't open a full-screen notification; some do. On the others it's a normal one, and a tap answers. */
    @android.annotation.SuppressLint("MissingPermission") // mayNotify
    private fun notifyCall(agent: String, contact: Contact?, why: String) {
        if (!mayNotify()) return
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(URGENT, "Urgent", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 800, 600, 800, 600)
            },
        )
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val answer = PendingIntent.getActivity(context, URGENT_ID, answerIntent(agent), flags)
        val screen = PendingIntent.getActivity(context, URGENT_ID, CallActivity.intent(context), flags)
        val later = PendingIntent.getBroadcast(context, URGENT_ID, Intent(context, LaterReceiver::class.java), flags)
        val n = NotificationCompat.Builder(context, URGENT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(contact?.name ?: "OpenComs")
            .setContentText(why)
            .setColor(Brands.of(contact?.kind).accent.toInt())
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setTimeoutAfter(RING_MS)
            .setContentIntent(answer)
            .setFullScreenIntent(screen, true)
            // Swiped away is "Later" too.
            .setDeleteIntent(later)
            .addAction(R.drawable.ic_notification, "Answer", answer)
            .addAction(R.drawable.ic_notification, "Later", later)
            .build()
        // Repeats the vibration until it goes away.
        n.flags = n.flags or android.app.Notification.FLAG_INSISTENT
        // Only a new notification opens the call's screen, not a change to the one before.
        NotificationManagerCompat.from(context).cancel(URGENT_ID)
        NotificationManagerCompat.from(context).notify(URGENT_ID, n)
    }

    /** Answered or put off, here or on the phone. */
    fun stopRinging(tellPhone: Boolean = true) {
        if (_ringing.getAndUpdate { null } != null) context.getSystemService(Vibrator::class.java)?.cancel()
        NotificationManagerCompat.from(context).cancel(URGENT_ID)
        if (tellPhone) reply(Envelope.make(Types.URGENT_STOP, EmptyBody(), from = Senders.WATCH))
    }

    /** Nobody answered. The phone counts for itself. */
    fun ringOver(call: Call) {
        if (_ringing.value === call) stopRinging(tellPhone = false)
    }

    /** Timers and alarms an agent asked for, on this watch. */
    private val hands = DeviceHands(context.applicationContext as Application, Senders.WATCH, offer = ::offer)

    /** No screen may open by itself now, so it waits for a tap. */
    @android.annotation.SuppressLint("MissingPermission") // mayNotify
    private fun offer(title: String, open: Intent): Boolean {
        if (!mayNotify()) return false
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(READY, "Ready to start", NotificationManager.IMPORTANCE_HIGH))
        val tap = PendingIntent.getActivity(context, title.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, READY).setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText("Tap to do it")
            .setContentIntent(tap).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build()
        NotificationManagerCompat.from(context).notify(title.hashCode(), n)
        return true
    }

    private fun mayNotify() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun post(id: Int, title: String, text: String, full: String, kind: String?, open: Intent, onPhone: Intent, channel: String = CHANNEL, silent: Boolean = false, alert: Alert? = null) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(channel) == null) {
            // How a channel buzzes can't be changed later, so the one from before the three buzzes makes room for a new one.
            nm.deleteNotificationChannel("replies")
            nm.createNotificationChannel(
                NotificationChannel(channel, if (channel == ASKS) "Needs your OK" else "Agent replies", NotificationManager.IMPORTANCE_HIGH).apply {
                    enableVibration(true)
                    if (channel == CHANNEL) {
                        vibrationPattern = BUZZES
                        // It buzzes, and speaks if that's wanted. A chime would be neither.
                        setSound(null, null)
                    }
                },
            )
        }
        if (!mayNotify()) return
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        // Its own action, or Android takes it for the same intent as the one above.
        onPhone.setAction(WatchActivity.ACTION_ON_PHONE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val phone = PendingIntent.getActivity(context, id, onPhone, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, channel)
            .setSilent(silent)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(full))
            .setColor(Brands.of(kind).accent.toInt())
            .setContentIntent(pi)
            .addAction(R.drawable.ic_notification, "Open on phone", phone)
            .setAutoCancel(true)
            // Swiped away while it's read out: enough.
            .setDeleteIntent(PendingIntent.getBroadcast(context, 0, Intent(context, HushReceiver::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        if (alert != null) {
            _alert.value = alert
            // As for a call: a watch that doesn't follow it shows a normal notification.
            n.setFullScreenIntent(PendingIntent.getActivity(context, URGENT_ID, CallActivity.intent(context), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE), true)
            NotificationManagerCompat.from(context).cancel(id)
        }
        NotificationManagerCompat.from(context).notify(id, n.build())
    }

    private suspend fun listedPhone(): PhoneFinder.Listed? = try {
        val nodes = Wearable.getCapabilityClient(context)
            .getCapability(PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
        (nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull())?.let { PhoneFinder.Listed(it.id, it.isNearby) }
    } catch (e: Exception) {
        Log.w(TAG, "capability lookup failed", e)
        null
    }

    private suspend fun send(env: Envelope, node: String): Boolean = carry(env, node)

    private suspend fun sendBytes(path: String, data: ByteArray, node: String): Boolean = try {
        Wearable.getMessageClient(context).sendMessage(node, path, data).await()
        true
    } catch (e: Exception) {
        Log.w(TAG, "send failed", e)
        false
    }

    companion object {
        const val TAG = "OpenComsWatch"
        private const val MIC = "microphone"
        /** A message that is sent later has time. */
        private const val KEPT_MS = 5 * 60_000L
        const val PHONE_CAPABILITY = "opencoms_phone"
        const val CHANNEL = "messages"

        /** wait, buzz, wait, buzz, wait, buzz: strong and slow enough to count, in ms */
        internal val BUZZES = longArrayOf(0, 180, 170, 180, 170, 180)
        private val THREE get() = VibrationEffect.createWaveform(BUZZES, -1)

        /** From the first buzz to the voice: time to look, turn away or press. */
        internal const val PAUSE_MS = 2_000L
        /** Turning the wrist within this time after the buzzes means: let me hear it. */
        internal const val LOOK_MS = 30_000L
        internal const val LOOK_PAUSE_MS = 1_000L
        const val ASKS = "approvals"
        internal const val URGENT = "urgent"
        private const val READY = "ready"
        internal const val URGENT_ID = 1
        const val ACTION_ANSWER = "dev.opencoms.ANSWER"
        internal const val RING_MS = 60_000L
        /** buzz and pause, as the phone does */
        private val RING = listOf(800L, 600L)
        internal const val RING_PERIOD_MS = 1_400L
        const val NO_PHONE = "Can't reach your phone. Is Bluetooth on?"
        const val ACK_TIMEOUT_MS = 10_000L
        /** each takes under 1 MB once unpacked */
        private const val PICTURES = 12
        private const val MOST_MESSAGES = 50
        private val MESSAGES = kotlinx.serialization.builtins.ListSerializer(WaitingMessage.serializer())
    }
}

/** "Later" on an urgent message. */
class LaterReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = WatchApp.instance.hub.stopRinging()
}

/** A message's notification was swiped away, which is enough of its screen too. */
class HushReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        WatchApp.instance.hub.speaker.stop()
        WatchApp.instance.hub.dropAlert()
    }
}

/** Receives envelopes from the phone over the Wear Data Layer. */
class WatchListenerService : WearableListenerService() {
    /** The phone came into reach or left it, also when the app isn't open. */
    override fun onCapabilityChanged(info: CapabilityInfo) {
        if (info.name != WatchHub.PHONE_CAPABILITY) return
        val hub = WatchApp.instance.hub
        hub.finder.onChange()
        if (info.nodes.isNotEmpty()) hub.unsent.kick(here = false)
    }

    /** Side buttons chosen on the phone while this app is closed. */
    override fun onDataChanged(events: DataEventBuffer) = WatchApp.instance.buttons.choicesChanged()

    override fun onMessageReceived(event: MessageEvent) {
        val hub = WatchApp.instance.hub
        try {
            when (event.path) {
                Protocol.WEAR_PATH -> hub.onEnvelope(Envelope.decode(event.data), event.sourceNodeId)
                OpenWire.ANSWER_PATH -> hub.opener.onAnswer(event.data)
                DebugWire.PATH_GET -> hub.debug.send(event.sourceNodeId)
                RecorderWire.PATH_DO -> hub.recorder.onDo(event.data.decodeToString())
            }
        } catch (e: Exception) {
            Log.w(WatchHub.TAG, "bad envelope", e)
        }
    }
}
