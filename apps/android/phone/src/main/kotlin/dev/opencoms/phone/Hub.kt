package dev.opencoms.phone

import android.app.Application
import android.content.Context
import dev.opencoms.ui.DeviceHands
import dev.opencoms.ui.Log
import dev.opencoms.protocol.AboutBody
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.AnswerBody
import dev.opencoms.protocol.AskBody
import dev.opencoms.protocol.Attachment
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.AgentsListResultBody
import dev.opencoms.protocol.ApprovalsStateBody
import dev.opencoms.protocol.Cast
import dev.opencoms.protocol.Emotions
import dev.opencoms.protocol.DeviceDidBody
import dev.opencoms.protocol.DeviceDoBody
import dev.opencoms.protocol.EmptyBody
import dev.opencoms.protocol.FileGetBody
import dev.opencoms.protocol.FilePartBody
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.MsgAgentBody
import dev.opencoms.protocol.MsgAgentPartBody
import dev.opencoms.protocol.MsgReadBody
import dev.opencoms.protocol.MsgUserBody
import dev.opencoms.protocol.NewChat
import dev.opencoms.protocol.Problem
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.Progress
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.StatusBody
import dev.opencoms.protocol.StatusStates
import dev.opencoms.protocol.StopBody
import dev.opencoms.protocol.ThreadNewResultBody
import dev.opencoms.protocol.Types
import dev.opencoms.protocol.Ulid
import dev.opencoms.protocol.UnsupportedBody
import dev.opencoms.protocol.tidyScreens
import dev.opencoms.ui.ScreenShelf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File

/** One bubble in a chat. Saved on the phone (Inbox.kt), so new fields need a default. */
@Serializable
data class ChatItem(
    val id: String,
    val agent: String,
    val fromUser: Boolean,
    val text: String,
    val origin: String,
    val ts: Long = System.currentTimeMillis(),
    val reply: MsgAgentBody? = null,
    val kind: InboxKind = InboxKind.REPLY,
    /** Pictures and files, on both sides of the chat. What they are, never their contents. */
    val attachments: List<Attachment> = emptyList(),
    /** This tells the person about an error. Here is what the AI's tool or service said itself, for "Details". */
    val problem: String? = null,
    /** nobody was looking when it came */
    val missed: Boolean = false,
    /** The question in this message, and who asked it: the answer goes back to exactly that agent. */
    val ask: AskBody? = null,
    /** also who wrote it, or whom the person answered, when [via] is set */
    val askedBy: String? = null,
    /** Where this AI wrote from, or where the person's reply went, when that isn't the computer: "Duet". */
    val via: String? = null,
    /** what the person answered */
    val answer: String? = null,
    /** The agent starts over after this message. Which chat begins here, so that hearing of it twice counts once. */
    val newChat: String? = null,
) {
    fun isOpenQuestion(now: Long = System.currentTimeMillis()) = ask != null && answer == null && ask.expiresAt > now

    /** still being written */
    val isPart: Boolean get() = id.startsWith(PART)

    companion object {
        const val PART = "part:"
    }
}

/** What was said to and by this agent since its last new chat. An answer to something from before belongs to the old one. */
internal fun List<ChatItem>.thisChat(agent: String): List<ChatItem> {
    val all = filter { it.agent == agent }
    val before = all.take(all.indexOfLast { it.newChat != null } + 1).mapTo(HashSet()) { it.id }
    return all.filter { i -> i.id !in before && i.reply?.replyTo?.let { it in before } != true }
}

/** What an AI said to the message with this id. */
internal fun List<ChatItem>.answerTo(id: String) = lastOrNull { !it.fromUser && !it.isPart && it.reply?.replyTo == id }

/**
 * Phone-side brain: receives envelopes from the watch (Data Layer) or the
 * phone UI, routes them to a backend, and sends status + replies back.
 */
class Hub(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val watchSender = WatchSender(context)
    private val prefs = context.getSharedPreferences("opencoms", Context.MODE_PRIVATE)

    /** Every message, kept when the app closes. */
    val inbox = Inbox(File(context.filesDir, "messages.json"), scope)
    val items: StateFlow<List<ChatItem>> = inbox.chats

    val notifier = Notifier(context)

    /** Agents elsewhere that have the relay's address. */
    val connectors = Connectors(context)

    /** Messages that ring like a call. */
    val urgent = Urgent(context, notifier) {
        scope.launch { watchSender.send(Envelope.make(Types.URGENT_STOP, EmptyBody(), from = Senders.PHONE), null) }
    }

    internal val openFromWatch = OpenFromWatch(context, notifier, ::contacts)

    /** The AI whose chat is on screen now. */
    private val showing = MutableStateFlow<String?>(null)

    /** A chat came on screen, so its messages are read. */
    fun onShown(contactId: String) {
        showing.value = contactId
        // One agent doesn't talk into another one's chat.
        if (tts.playing.value?.agent.let { it != null && it != contactId }) tts.stop()
        inbox.markRead(contactId)
        notifier.cancel(contactId)
    }

    fun onHidden(contactId: String) = showing.update { if (it == contactId) null else it }

    private val _busy = MutableStateFlow<Set<String>>(emptySet())
    val busy: StateFlow<Set<String>> = _busy.asStateFlow()

    /** What an AI is doing about a question asked at [asked], for as long as it isn't writing. [stopId]: with this it can be stopped. */
    data class Doing(val what: String, val asked: Long, val stopId: String? = null, val progress: Progress? = null)
    private val _doing = MutableStateFlow<Map<String, Doing>>(emptyMap())
    /** by contact */
    val doing: StateFlow<Map<String, Doing>> = _doing.asStateFlow()

    /** Questions the computer hasn't said a word about yet. */
    private val unheard = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** After a few seconds without a word from the computer, say what the wait is for. */
    private suspend fun waitForComputer(id: String) {
        delay(COMPUTER_MS)
        val p = pending[id]
        if (id !in unheard || p == null) return
        val s = StatusBody(StatusStates.WORKING, "Waiting for your computer", ref = id)
        _doing.update { it + (p.character to Doing(s.note!!, p.asked)) }
        if (p.fromWatch) watchSender.send(Envelope.make(Types.STATUS, s, from = Senders.PHONE, agent = p.character), p.sourceNode)
    }

    /** The watches in reach. Each is told our version and answers with its own. */
    val watches = Watches(
        scope, watchSender::look,
        ask = { watchSender.sendTo(it, Envelope.make(Types.ABOUT, AboutBody(versionLabel, BuildConfig.BUILD), from = Senders.PHONE)) },
        known = prefs.getString(KEY_WATCHES, null)?.let { runCatching { Protocol.json.decodeFromString(ListSerializer(KnownWatch.serializer()), it) }.getOrNull() }.orEmpty(),
        keep = { prefs.edit().putString(KEY_WATCHES, Protocol.json.encodeToString(ListSerializer(KnownWatch.serializer()), it)).apply() },
    )

    /** What the buttons on the side of each watch do. */
    val watchButtons = ButtonCenter(context, scope)

    val watchAlerts = WatchAlerts(context, scope)

    val recorder = RecorderCenter(context, scope)

    /** What goes wrong here and on the watches, while the person has that switched on. */
    internal val debug = DebugCenter(context, scope, reachable = watchSender::look, known = { watches.all.value.orEmpty() }, setup = { SetupReport.of(context, this) }, prepare = ::askComputer)

    /** Asks for its settings, models and permissions, and waits a little for what it hasn't said yet. */
    private suspend fun askComputer() {
        if (relay.state.value == RelayState.UNPAIRED) return
        computer.refresh()
        models.refresh()
        approvals.refresh()
        withTimeoutOrNull(COMPUTER_MS) {
            computer.state.first { it != null }
            models.state.first { it != null }
            approvals.state.first { it != null }
        }
    }

    val updates = Updates(context, scope, recording = { recorder.core.now.value != null })

    private val voice get() = VoiceCenter.get(context)

    /** AI accounts connected directly from the phone with the user's own key. */
    private val _connections = MutableStateFlow(ConnectionsCodec.decode(Secrets.unwrap(prefs.getString(KEY_CONNECTIONS, null))))
    val connections: StateFlow<List<Connection>> = _connections.asStateFlow()

    /** Vendors picked on the "which agents do you use?" screen. */
    private val _picked = MutableStateFlow(prefs.getStringSet(KEY_PICKED, emptySet())!!.map { Vendors.familyOf(it)?.id ?: it }.toSet())
    val picked: StateFlow<Set<String>> = _picked.asStateFlow()

    private val _watchNoticeClosed = MutableStateFlow(prefs.getBoolean(KEY_WATCH_NOTICE, false))

    /** The person closed "your watch is disconnected". Counts until a watch connects again. */
    val watchNoticeClosed: StateFlow<Boolean> = _watchNoticeClosed.asStateFlow()

    fun closeWatchNotice(closed: Boolean) {
        if (_watchNoticeClosed.value == closed) return
        prefs.edit().putBoolean(KEY_WATCH_NOTICE, closed).apply()
        _watchNoticeClosed.value = closed
    }

    val agentOrder = AgentOrder(prefs.getString(KEY_ORDER, null)) { prefs.edit().putString(KEY_ORDER, it).apply() }

    /** Who is linked now takes a place in the order. */
    private fun noteAgents() = agentOrder.saw(_connections.value.map { it.vendor } + _agents.value.filter { it.online && it.kind != "mock" }.map { it.vendor ?: it.id })

    fun arrange(vendors: List<String>) {
        agentOrder.arrange(vendors)
        scope.launch { watchSender.send(agentsForWatch(), null) }
    }

    private val _onboarded = MutableStateFlow(prefs.getBoolean(KEY_ONBOARDED, false))
    val onboarded: StateFlow<Boolean> = _onboarded.asStateFlow()

    fun setPicked(ids: Set<String>) {
        prefs.edit().putStringSet(KEY_PICKED, ids).apply()
        _picked.value = ids
    }

    fun setOnboarded(done: Boolean) {
        prefs.edit().putBoolean(KEY_ONBOARDED, done).apply()
        _onboarded.value = done
        scope.launch { watchSender.send(agentsForWatch(), null) }
    }

    fun connect(conn: Connection) {
        val list = _connections.value.filter { it.vendor != conn.vendor } + conn
        prefs.edit().putString(KEY_CONNECTIONS, Secrets.wrap(ConnectionsCodec.encode(list))).apply()
        _connections.value = list
        noteAgents()
        scope.launch { watchSender.send(agentsForWatch(), null) }
    }

    /** Another model or thinking level for a key on this phone. */
    fun tune(vendorId: String, model: String, effort: String?) {
        val list = _connections.value.map { if (it.vendor == vendorId) it.copy(model = model, effort = effort) else it }
        prefs.edit().putString(KEY_CONNECTIONS, Secrets.wrap(ConnectionsCodec.encode(list))).apply()
        _connections.value = list
    }

    fun disconnect(vendorId: String) {
        val list = _connections.value.filter { it.vendor != vendorId }
        prefs.edit().putString(KEY_CONNECTIONS, Secrets.wrap(ConnectionsCodec.encode(list))).apply()
        _connections.value = list
        scope.launch { watchSender.send(agentsForWatch(), null) }
    }

    fun isConnected(vendorId: String): Boolean {
        val paired = relay.state.value != RelayState.UNPAIRED
        return when {
            vendorId == Vendors.computer.id -> paired
            Vendors.byId(vendorId)?.style == ApiStyle.FAMILY -> Vendors.byId(vendorId)!!.members.any { isConnected(it.id) }
            // OpenClaw etc. count only when the computer actually reports that agent.
            Vendors.byId(vendorId)?.style == ApiStyle.COMPUTER ->
                paired && computer.vendorState(vendorId) != "off" && _agents.value.any { it.vendor == vendorId || it.kind == vendorId }
            else -> _connections.value.any { it.vendor == vendorId } || subscriptionAgent(vendorId) != null
        }
    }

    /** Reached through the paired computer, so it works only while the computer does. */
    fun runsOnComputer(vendorId: String) = Vendors.byId(vendorId)?.style == ApiStyle.COMPUTER || subscriptionAgent(vendorId) != null

    /** The bridge agent using this vendor's subscription, if the computer has linked it. */
    fun subscriptionAgent(vendorId: String): AgentInfo? {
        if (relay.state.value == RelayState.UNPAIRED) return null
        // Installed but maybe not signed in: not linked until the computer says so.
        if (computer.vendorState(vendorId).let { it != null && it != "linked" }) return null
        return _agents.value.firstOrNull { it.vendor == vendorId && it.auth == "subscription" }
    }

    fun refreshAgents() {
        scope.launch { requestAgents() }
    }

    /**
     * One entry per thing you can talk to, in the person's order.
     *
     * - [id]: the vendor id for direct connections ("claude"), "pc:<agent>" for computer agents, "demo" otherwise.
     * - [helper]: works behind another agent of the same vendor, which is the one to talk to on the watch.
     * - [takes]: what can be sent besides text: "image", "file"...
     */
    data class Contact(val id: String, val name: String, val kind: String, val detail: String, val helper: Boolean = false, val takes: List<String> = emptyList())

    /** An agent used the relay's address. One on the computer has it too, so what doesn't say where it ran is taken for that one. */
    private fun heardFrom(agentId: String?, via: String?, at: Long) {
        if (!isConnector(agentId)) return
        val who = agentId!!.substringAfter(':', "").ifEmpty { return }
        if (via.isNullOrBlank() && computer.state.value?.reach?.tools?.any { it.vendor == who && it.on } == true) return
        connectors.wrote(who, at)
    }

    fun contacts(): List<Contact> {
        val out = mutableListOf<Contact>()
        val relayAgents = if (relay.state.value != RelayState.UNPAIRED) _agents.value.filter { it.online && it.kind != "mock" } else emptyList()
        for (c in _connections.value) {
            val v = Vendors.byId(c.vendor) ?: continue
            // a linked subscription wins over an API key for the same AI
            if (relayAgents.any { it.vendor == v.id && it.auth == "subscription" }) continue
            out += Contact(v.id, v.name, v.id, "API key · ${c.model}")
        }
        val setup = computer.state.value
        val pc = setup?.computer ?: "your computer"
        for (a in relayAgents) {
            val brandKey = a.vendor ?: a.id
            val detail = when (a.auth) {
                "subscription" -> "your subscription"
                "api-key" -> "API key on $pc"
                else -> Places.short(Places.of(setup, a.vendor), pc)
            }
            // One OpenClaw can run several agents, so those go by their own names.
            val name = if (a.kind == Vendors.openclaw.id) a.name else Vendors.byId(brandKey)?.name ?: Brands.of(brandKey, a.name).name
            out += Contact(PC + a.id, name, brandKey, detail, WatchAgents.isHelper(a, relayAgents), a.takes.orEmpty())
        }
        // Agents that work somewhere else and wrote by themselves, through the relay's address for them.
        for (id in inbox.chats.value.filter { !it.fromUser && !it.isPart }.map { it.agent }.distinct().filter { isConnector(it.removePrefix(PC)) }) {
            val kind = id.substringAfter(':').substringAfter(':', "")
            out += Contact(id, if (kind.isEmpty()) "Agent" else Brands.of(kind).name, kind.ifEmpty { "agent" }, "writes by itself")
        }
        if (out.isEmpty()) out += Contact(DEMO, "Demo", "mock", "practice mode, works offline")
        return out.sortedBy { agentOrder.rank(it.kind) }
    }

    /**
     * Who can be asked about a recording. Not agents that write through the relay's address: what they get isn't encrypted
     * for the relay, and a recording has names, places and other people's words in it.
     */
    fun askable(): List<Contact> = talkers()

    /** Who gets messages from here: not the demo, and not agents that only write by themselves. */
    fun talkers(): List<Contact> = contacts().filter { mayGetRecordings(it.id) }

    val tts = Speaker(context)

    val dictation = Dictation(
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        open = { contact, onWords ->
            val center = VoiceCenter.get(context)
            if (center.listenerNow(center.aiFor(contact)) == null) null
            else SpeechPress(open = { part, end, fail -> center.listen(contact, part, end, fail) }, onPartial = onWords, whole = center.whole(contact))
        },
        why = { e ->
            val center = VoiceCenter.get(context)
            val next = " Talk again and your phone listens by itself.".takeIf { center.listenerNow("") == null && dictationWorksAlone() }
            (center.problem.value ?: Problems.voice(e.message)) + next.orEmpty()
        },
        ear = PhoneEar(context),
    )

    private fun dictationWorksAlone(): Boolean = dictation.worksAlone

    /** Agents the paired bridge reported (agents.list.result). */
    private val _agents = MutableStateFlow(
        prefs.getString(KEY_AGENTS, null)?.let { runCatching { Protocol.json.decodeFromString(AgentsListResultBody.serializer(), it).agents }.getOrNull() }.orEmpty(),
    )
    val agents: StateFlow<List<AgentInfo>> = _agents.asStateFlow()

    private val parts = dev.opencoms.protocol.PartTracker()

    /** Replies that come as a notification instead of a sudden voice. Up here because messages can arrive before the rest is set up. */
    private val silent = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private data class Pending(val character: String, val sourceNode: String?, val fromWatch: Boolean, val asked: Long = System.currentTimeMillis())
    private val pending = java.util.concurrent.ConcurrentHashMap<String, Pending>()

    /** What the computer said went wrong, by question. Its answer follows and gets words for the person instead. */
    private val failed = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Answers (by question) that began like an error. Nothing of them is shown or said until all of it is here. */
    private val doubtful = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun vendorOf(contactId: String) = contacts().firstOrNull { it.id == contactId }?.kind ?: contactId.removePrefix(PC)

    private fun explain(contactId: String, raw: String): Problem {
        val c = contacts().firstOrNull { it.id == contactId }
        val agent = relayAgentFor(contactId)
        val way = when {
            !contactId.startsWith(PC) -> Problems.Way.KEY_ON_PHONE
            agent?.auth == "subscription" -> Problems.Way.PLAN
            else -> Problems.Way.ON_COMPUTER
        }
        val vendor = vendorOf(contactId)
        return Problems.of(vendor, c?.name ?: Brands.of(vendor).name, raw, way).on(computer.state.value?.computer)
    }

    /** Which of the computer's agents came or went. */
    val agentNews: AgentNews = AgentNews(prefs.getString(KEY_NEWS, null)) { prefs.edit().putString(KEY_NEWS, it).apply() }

    /** Setup of the paired computer, run from here. */
    val computer = ComputerLink(scope, news = agentNews, there = { relay.computerThere() }) { type, body -> sendToComputer(type, body) }

    /** Looks after the computer while the app is closed. */
    val away = ComputerWatch(context, notifier)

    /** What agents want to do that needs an OK. */
    val approvals = Approvals(scope) { type, body -> sendToComputer(type, body) }

    /** Which model the computer's agents use, and how long they think. */
    val models = Models(scope) { type, body -> sendToComputer(type, body) }

    /** How agents should answer, in the person's own words. */
    val wishes = Wishes(scope, prefs.getString(KEY_WISHES, null), { prefs.edit().putString(KEY_WISHES, it).apply() }) { type, body -> sendToComputer(type, body) }
    val approvalAlerts = ApprovalAlerts(context, notifier)

    /** Which agents may answer with a page to fill in. */
    val screens = ScreenSwitch(prefs.getString(KEY_SCREENS, null)) { prefs.edit().putString(KEY_SCREENS, it).apply() }

    /** Which agents may do things on the phone and watch. */
    val deviceUse = ScreenSwitch(prefs.getString(KEY_DEVICE, null)) { prefs.edit().putString(KEY_DEVICE, it).apply() }
    private val gate = DeviceGate()
    /** What an agent filled in last on the page to add a connection. Not in the Intent: other apps can send one of those too. */
    @Volatile private var filledIn: Pair<String, DeviceDoBody>? = null

    internal fun filledIn(id: String?): DeviceDoBody? = filledIn?.takeIf { it.first == id }?.second

    private val hands = DeviceHands(
        context.applicationContext as Application, Senders.PHONE,
        connect = { id, agent, d ->
            if (d.url != null) filledIn = id to d
            Notifier.openConnect(context, agent, id)
        },
        screen = { showing.value?.let { id -> "Chat with ${contacts().firstOrNull { it.id == id }?.name ?: "an agent"}" } ?: "OpenComs" },
    ) { title, open -> notifier.allowed.also { if (it) notifier.notify(DEVICE + title, title, "Tap to do it", open) } }

    private val controls = PhoneControls(context, speaking = { tts.playing.value != null }, open = hands::open)

    /** An agent wants to do something here, or on the watch when it is being talked to from there. */
    private fun onDeviceDo(env: Envelope) {
        if (env.from != Senders.BRIDGE || !relay.secure || !gate.first(env.id)) return
        val d = env.bodyAs<DeviceDoBody>()
        val p = pending[d.ref]
        val who = PC + env.agent.orEmpty()
        gate.refusal(env, d, asked = p?.character == who, on = deviceUse.on(who))?.let { return tellComputer(env, DeviceDidBody(env.id, it)) }
        scope.launch {
            // The rest needs a bigger screen, or an app that only the phone has.
            if (p?.fromWatch == true && d.action in WATCH_DOES) {
                gate.toWatch(env)
                if (watchSender.send(env.copy(agent = who, from = Senders.PHONE), p.sourceNode)) return@launch
                gate.fromWatch(env.id)
            }
            doHere(env)
        }
    }

    private suspend fun doHere(env: Envelope) {
        val d = env.bodyAs<DeviceDoBody>()
        val did = if (d.action in PhoneControls.DOES) DeviceDidBody(env.id, controls.act(d)) else hands.act(env.id, env.agent.orEmpty(), d)
        Log.i(TAG, "${env.agent} used the phone: ${did.state}")
        tellComputer(env, did)
    }

    private fun tellComputer(env: Envelope, did: DeviceDidBody) {
        scope.launch { relay.pair?.let { relay.send(Envelope.make(Types.DEVICE_DID, did, from = Senders.PHONE, pair = it, agent = env.agent)) } }
    }

    /** What the person filled in on those pages. */
    val filled = ScreenShelf(context)

    private suspend fun sendToComputer(type: String, body: JsonObject): Boolean {
        val pair = relay.pair ?: return false
        return relay.send(Envelope.make(type, body, from = Senders.PHONE, pair = pair))
    }

    val relay = RelayLink(context, scope) { onRelayEnvelope(it) }

    /** Agents elsewhere that ask to be let in, and those that were. */
    val signIns = SignIns(context, scope, relay, notifier)

    /** Pictures and files that go with messages. */
    val files = ChatFiles(context, scope) { sendToComputer(Types.FILE_GET, Protocol.json.encodeToJsonElement(FileGetBody.serializer(), it).jsonObject) }

    init {
        noteAgents()
        inbox.onDropped = { old -> files.shelf.delete(old.flatMap { it.attachments }.mapNotNull { it.id }) }
        scope.launch(Dispatchers.IO) { files.shelf.sweep(items.value.flatMap { it.attachments }.mapNotNullTo(HashSet()) { it.id }) }
        connectors.first(items.value.filter { !it.fromUser && it.askedBy?.startsWith("mcp:") == true }.groupBy({ it.askedBy!!.removePrefix("mcp:") }, { it.ts }).mapValues { it.value.max() })
        inbox.onRead = { ids -> scope.launch { watchSender.send(readForWatch(ids), null) } }
        relay.onSignIn = signIns::look
        relay.start()
        scope.launch { computer.state.collect { s -> s?.computer?.let(away::named) } }
        // Ask the computer for its agents every time the link (re)connects, so a restarted
        // app or bridge never leaves the watch on the Demo fallback.
        scope.launch {
            relay.state.collect {
                if (it == RelayState.ONLINE) {
                    signIns.look()
                    computer.refresh()
                    requestAgents()
                    approvals.refresh()
                    models.refresh()
                }
            }
        }
    }

    suspend fun pairWith(link: String): Result<Unit> {
        val parsed = runCatching { PairingLink.parse(link) }.getOrElse { return Result.failure(it) }
        return relay.claim(parsed).onSuccess {
            computer.clear()
            computer.refresh()
            requestAgents()
        }
    }

    /** Everything said, with its pictures, files and notifications. */
    fun deleteChats() {
        val ids = items.value.mapTo(HashSet()) { it.agent }
        scope.launch(Dispatchers.IO) {
            inbox.deleteAll()
            File(context.cacheDir, "camera").deleteRecursively()
            ids.forEach(notifier::cancel)
        }
    }

    fun unpair() {
        val stop = computer.stopAll().ifEmpty { return forgetComputer() }
        scope.launch {
            withTimeoutOrNull(3_000) { stop.forEach { sendToComputer(Types.SETUP_DO, it) } }
            forgetComputer()
        }
    }

    private fun forgetComputer() {
        relay.unpair()
        connectors.clear()
        signIns.clear()
        away.set(false)
        computer.clear()
        approvals.clear()
        models.clear()
        wishes.clear()
        approvalAlerts.onOpen(emptyList())
        scope.launch { tellWatchApprovals() }
        _agents.value = emptyList()
        prefs.edit().remove(KEY_AGENTS).apply()
    }

    private suspend fun requestAgents() {
        val p = relay.pair ?: return
        relay.send(Envelope.make(Types.AGENTS_LIST, EmptyBody(), from = Senders.PHONE, pair = p))
    }

    /** The bridge agent wearing this character, if a computer is paired. */
    fun relayAgentFor(contactId: String): AgentInfo? {
        if (relay.state.value == RelayState.UNPAIRED || !contactId.startsWith(PC)) return null
        return _agents.value.firstOrNull { PC + it.id == contactId }
    }

    /** An agent that wrote through the relay's address ("mcp:openclaw") is the one we already know, if there is one. */
    private fun characterForAgent(agentId: String?): String {
        if (!isConnector(agentId)) return PC + (agentId ?: "agent")
        val who = agentId!!.substringAfter(':', "")
        val known = _agents.value.filter { who.isNotEmpty() && (it.id == who || it.vendor == who || it.kind == who) }
        (known.firstOrNull { it.id == who || it.primary == true } ?: known.firstOrNull())?.let { return PC + it.id }
        return if (_connections.value.any { it.vendor == who }) who else PC + agentId
    }

    /**
     * Where this agent wrote from, null when a plain reply in its chat reaches it anyway. That is so for OpenClaw and the
     * others the person runs: the one that writes through the relay's address is the one on the computer.
     */
    private fun viaOf(agentId: String?, said: String?, character: String): String? {
        if (!isConnector(agentId)) return null
        val label = said?.trim()?.take(VIA_LENGTH)?.ifEmpty { null }
        return when {
            character == PC + agentId -> label
            Vendors.byId(agentId!!.substringAfter(':', ""))?.style == ApiStyle.COMPUTER -> null
            else -> label ?: ELSEWHERE
        }
    }

    internal fun onRelayEnvelope(env: Envelope) {
        if (env.from == Senders.BRIDGE) computer.onHeard()
        when (env.type) {
            Types.AGENTS_LIST_RESULT -> {
                val list = env.bodyAs<AgentsListResultBody>()
                _agents.value = list.agents
                noteAgents()
                prefs.edit().putString(KEY_AGENTS, Protocol.json.encodeToString(AgentsListResultBody.serializer(), list)).apply()
                scope.launch { watchSender.send(agentsForWatch(), null) }
            }
            "pair.done", "pair.joined" -> scope.launch { requestAgents() }
            Types.SETUP_STATE -> computer.onState(env.bodyAs())
            Types.APPROVALS_STATE -> {
                approvals.onState(env.bodyAs())
                approvalAlerts.onOpen(approvals.state.value?.open.orEmpty())
                scope.launch { tellWatchApprovals() }
            }
            Types.MODELS_STATE -> models.onState(env.bodyAs())
            Types.THREAD_NEW_RESULT -> if (env.from == Senders.BRIDGE) inbox.startOver(characterForAgent(env.agent), env.bodyAs<ThreadNewResultBody>().thread)
            Types.NOTE_STATE -> wishes.onNote(env.bodyAs())
            Types.UNSUPPORTED -> {
                computer.onHeard()
                wishes.onUnsupported(env.bodyAs<UnsupportedBody>().type)
            }
            Types.STATUS -> {
                val s = env.bodyAs<StatusBody>()
                if (s.state == StatusStates.WORKING) s.about?.let { parts.onPause(it) }
                val about = s.about ?: return
                if (s.state == StatusStates.ERROR) failed[about] = s.note.orEmpty()
                unheard -= about
                val p = pending[about] ?: return
                val stopId = about.takeIf { s.canStop == true }
                when (s.state) {
                    StatusStates.THINKING -> _doing.update { it + (p.character to Doing("Thinking", p.asked, stopId, s.progress)) }
                    StatusStates.WORKING -> _doing.update { it + (p.character to Doing(s.note ?: "Working", p.asked, stopId, s.progress)) }
                    else -> _doing.update { it - p.character }
                }
                var out = env.copy(agent = p.character, from = Senders.PHONE)
                if (s.state == StatusStates.ERROR) {
                    val said = StatusBody(s.state, explain(p.character, s.note.orEmpty()).title, ref = about)
                    out = out.copy(body = Protocol.json.encodeToJsonElement(StatusBody.serializer(), said).jsonObject)
                }
                if (p.fromWatch) scope.launch { watchSender.send(out, p.sourceNode) }
            }
            Types.DEVICE_DO -> onDeviceDo(env)
            Types.FILE_GET -> scope.launch(Dispatchers.IO) {
                val part = files.shelf.part(env.bodyAs())
                sendToComputer(Types.FILE_PART, Protocol.json.encodeToJsonElement(FilePartBody.serializer(), part).jsonObject)
            }
            Types.FILE_PART -> files.shelf.onPart(env.bodyAs())
            Types.MSG_AGENT_PART -> {
                val part = env.bodyAs<MsgAgentPartBody>()
                val p = pending[part.replyTo]
                val character = p?.character ?: characterForAgent(env.agent)
                if (part.seq == 0 && Problems.disguised(vendorOf(character), part.text) != null) doubtful += part.replyTo
                if (part.replyTo in doubtful) return
                val upd = parts.onPart(part) ?: return
                _doing.update { it - character }
                if (part.seq == 0) Timing.mark(part.replyTo, "first part")
                if (nobodyWaits(part.replyTo, character) || elsewhere(character)) silent += part.replyTo
                inbox.showPart(ChatItem(ChatItem.PART + part.replyTo, character, false, upd.shown, "computer"))
                if (p == null || p.fromWatch) {
                    scope.launch { watchSender.send(env.copy(agent = character, from = Senders.PHONE), p?.sourceNode, announce = true) }
                } else if (part.replyTo !in silent) {
                    upd.speak.forEach { sp ->
                        tts.speak(Emotions.reply(sp.text, defaultEmotion = sp.emotion ?: "talking"), Cast.byId(character), append = sp.seq > 0, agent = character)
                    }
                }
            }
            Types.MSG_AGENT -> {
                val answer = env.bodyAs<MsgAgentBody>()
                heardFrom(env.agent, answer.via, env.ts)
                val who = answer.replyTo?.let { pending[it] }?.character ?: characterForAgent(env.agent)
                answer.replyTo?.let { doubtful -= it }
                val problem = answer.replyTo?.let { failed.remove(it) } ?: Problems.disguised(vendorOf(who), answer.text)
                // Only this app says what an error is. Nobody else gets to put a button on that card.
                val body = if (problem == null) answer.copy(problem = null).tidyScreens(screens.on(who)) else explain(who, problem).reply(answer.replyTo)
                // The beginning may already be playing.
                if (problem != null && tts.playing.value?.agent == who) tts.stop()
                val content = if (problem == null) JsonObject(env.body - "problem" + ("text" to JsonPrimitive(body.text))) else Protocol.json.encodeToJsonElement(MsgAgentBody.serializer(), body).jsonObject
                body.replyTo?.let { Timing.mark(it, "final") }
                val p = body.replyTo?.let { pending.remove(it) }
                val character = p?.character ?: characterForAgent(env.agent)
                if (p != null) _busy.update { it - character }
                _doing.update { it - character }
                body.replyTo?.let { unheard -= it }
                inbox.dropPart(ChatItem.PART + body.replyTo)
                val kind = Inbox.kindOf(body.replyTo)
                val sent = body.attachments.orEmpty().map { it.copy(thumb = null) }
                val via = viaOf(env.agent, body.via, character)
                val item = ChatItem(
                    env.id, character, false, body.text, "computer", reply = body.copy(attachments = null), kind = kind, attachments = sent, problem = problem?.let(Problems::tidy),
                    askedBy = env.agent.takeIf { via != null }, via = via,
                )
                val why = body.urgent?.trim()?.take(80)?.ifEmpty { null }
                var rang = false
                if (!arrived(item, onWatch = p?.fromWatch == true, urgent = why, onRing = { rang = true })) return
                files.expect(sent)
                // The watch rings only together with the phone, which knows who may.
                val shown = JsonObject(if (via == null) content - "via" else content + ("via" to JsonPrimitive(via)))
                val out = env.copy(agent = character, from = Senders.PHONE, body = if (rang) shown else JsonObject(shown - "urgent"))
                // A message that answers nothing has no replyTo, and this set throws when asked for null.
                val hushed = body.replyTo?.let { it in silent } == true
                val speaking = parts.hasSpoken(body.replyTo) && !hushed
                val unspoken = hushed || elsewhere(character)
                val quiet = !speaking && nobodyWaits(body.replyTo, character)
                body.replyTo?.let { silent -= it }
                val tail = parts.onFinal(body.replyTo, body.spoken)
                when {
                    answerGoesToWatch(p?.fromWatch, quiet) -> scope.launch {
                        if (p == null) seenHere(item)
                        introduce(character, p?.sourceNode)
                        if (watchSender.send(out, p?.sourceNode, announce = true)) sent.filter { it.kind == "image" || it.kind == "video" }.sortedBy { it.kind }.forEach { pictureToWatch(it, p?.sourceNode) }
                    }
                    // Its message waits in the chat and in the inbox.
                    unspoken || body.spoken.isBlank() -> {}
                    tail == body.spoken -> tts.speak(body, Cast.byId(character), agent = character)
                    tail.isNotEmpty() -> tts.speak(Emotions.reply(tail), Cast.byId(character), append = true, agent = character)
                }
            }
            Types.ASK -> {
                val a = env.bodyAs<AskBody>()
                heardFrom(env.agent, a.via, env.ts)
                val character = characterForAgent(env.agent)
                val via = viaOf(env.agent, a.via, character)
                val shown = Emotions.reply("<<<surprised>>> ${a.text}")
                val item = ChatItem(env.id, character, false, a.text, "computer", reply = shown, kind = InboxKind.QUESTION, ask = a, askedBy = env.agent, via = via)
                if (!arrived(item)) return
                scope.launch {
                    seenHere(item)
                    introduce(character)
                    askOnWatch(item, 0)
                }
            }
            Types.MOOD -> scope.launch { watchSender.send(env.copy(agent = characterForAgent(env.agent), from = Senders.PHONE), null) }
            else -> Log.i(TAG, "relay: ignoring ${env.type}")
        }
    }

    /** How often a question was shown on the watch, for those put off there. */
    private val shownAgain = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** It keeps the id it has here, so that either side can say which one was read. */
    private suspend fun askOnWatch(question: ChatItem, time: Int): Boolean {
        val body = Asking.body(question.ask ?: return false, System.currentTimeMillis()).copy(via = question.via)
        val env = Envelope.make(Types.MSG_AGENT, body, from = Senders.PHONE, agent = question.agent).copy(id = Asking.againId(question.id, time))
        return watchSender.send(env, null, announce = true)
    }

    /** The person said "Later". How long it waits, or null if it is over or has no time left. */
    internal fun putOff(question: ChatItem): Long? {
        val now = System.currentTimeMillis()
        val ask = question.ask?.takeIf { question.isOpenQuestion(now) && Asking.canWait(it, now) } ?: return null
        val ms = Asking.wait(ask, now)
        AskAgain.plan(context, question.id, (shownAgain[question.id] ?: 0) + 1, now + ms)
        return ms
    }

    /** The time is up. If no watch is there, this phone asks. */
    internal suspend fun askAgainOnWatch(id: String, time: Int) {
        val question = items.value.firstOrNull { it.id == id }?.takeIf { it.isOpenQuestion() } ?: return
        shownAgain[id] = time
        introduce(question.agent)
        if (askOnWatch(question, time) || showing.value == question.agent) return
        val name = contacts().firstOrNull { it.id == question.agent }?.name ?: Brands.of(question.agent.removePrefix(PC)).name
        notifier.notify(question.agent, named(name, question.via), question.text, Notifier.openChat(context, question.agent), from = Brands.of(contacts().firstOrNull { it.id == question.agent }?.kind ?: question.agent.removePrefix(PC), name))
    }

    /** Work for agents with a key on this phone, by question. Completing one stops it. */
    private val stops = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    /** Ends what an agent is doing for the message [id]. The agent says so itself. */
    fun stop(id: String, node: String? = null) {
        if (stops[id]?.complete(Unit) == true) return
        val p = pending[id]
        val agent = p?.let { relayAgentFor(it.character) }
        scope.launch {
            val pair = relay.pair
            if (p != null && agent != null && pair != null && relay.send(Envelope.make(Types.STOP, StopBody(id), from = Senders.PHONE, pair = pair, agent = agent.id))) return@launch
            // Over already, or the computer can't be reached.
            val s = if (p == null) StatusStates.DONE else StatusStates.WORKING
            if (node != null) items.value.firstOrNull { it.id == id }?.let { q -> watchSender.send(status(q.agent, s, id, "Can't reach your computer".takeIf { p != null }), node) }
        }
    }

    /** The answer took so long that the person has moved on. */
    private fun nobodyWaits(replyTo: String?, contactId: String) = Inbox.kindOf(replyTo) == InboxKind.TASK_DONE && showing.value != contactId

    /** Talking, or looking at something else on this phone. A phone that was put down, with its screen off, still reads the answer out. */
    internal fun elsewhere(contactId: String) =
        dictation.listening || showing.value.let { it != contactId && (it != null || context.getSystemService(android.os.PowerManager::class.java).isInteractive) }

    private fun readForWatch(ids: List<String>) = Envelope.make(Types.MSG_READ, MsgReadBody(ids), from = Senders.PHONE)

    /** It came into the chat on this screen, so it needn't wait on the watch. */
    private fun seenHere(item: ChatItem) {
        if (showing.value == item.agent) inbox.markItemRead(item.id)
    }

    private fun approvalsForWatch(): Envelope =
        Envelope.make(Types.APPROVALS_STATE, Approvals.forWatch(approvals.state.value ?: ApprovalsStateBody("none", "unavailable")), from = Senders.PHONE)

    @Volatile private var watchHasAsks = false

    /** Only when there is something to show or take away, so a watch from before this isn't bothered. */
    private suspend fun tellWatchApprovals() {
        val any = approvals.state.value?.open?.isNotEmpty() == true
        if (any || watchHasAsks) watchSender.send(approvalsForWatch(), null)
        watchHasAsks = any
    }

    /** Who the watches heard about last. */
    @Volatile private var introduced = emptySet<String>()

    /** An agent that writes for the first time, or one the watch normally leaves out, needs a page there before its message comes. */
    private suspend fun introduce(contactId: String, node: String? = null) {
        if (contactId !in introduced) watchSender.send(agentsForWatch(), node)
    }

    internal fun agentsForWatch(): Envelope {
        // Not only while it's unread, or its page would go away while you read it.
        val since = System.currentTimeMillis() - WROTE_MS
        val wrote = inbox.chats.value.filter { it.missed && it.ts > since }.mapTo(HashSet()) { it.agent }
        val agents = WatchAgents.pick(contacts(), wrote = wrote).map { AgentInfo(id = it.id, name = it.name, kind = it.kind, characterId = it.id, online = true) }
        introduced = agents.mapTo(HashSet()) { it.id }
        return Envelope.make(Types.AGENTS_LIST_RESULT, AgentsListResultBody(agents), from = Senders.PHONE)
    }

    /** Null for one whose key is gone: only the demo makes answers up. */
    internal fun backendFor(contactId: String): AgentBackend? {
        if (contactId == DEMO) return MockBackend
        val c = _connections.value.firstOrNull { it.vendor == contactId } ?: return null
        return DirectBackend(Vendors.byId(c.vendor) ?: return null, c)
    }

    /** The copy of a short video that the watch asks for with [VideoChannelService]. Only one an agent sent, and only while it's here. */
    internal suspend fun videoForWatch(id: String): File? {
        val a = items.value.flatMap { it.attachments }.firstOrNull { it.id == id && it.kind == "video" } ?: return null
        val file = files.shelf.get(a)?.takeIf(WatchVideos::isShort) ?: return null
        return watchVideos.copyOf(id, file)
    }

    private val watchVideos = WatchVideos(context)

    /** The watch gets a small copy, since its screen and its link are small. Of a video only the first picture, and only if it's short enough to play there. */
    private suspend fun pictureToWatch(a: Attachment, node: String?) {
        val id = a.id ?: return
        val file = files.shelf.get(a)
        if (a.kind == "video" && (file == null || !WatchVideos.isShort(file))) return
        val small = file?.let { ChatFiles.forWatch(it) }
        val part = if (small == null) FilePartBody(id, 0, error = "gone") else FilePartBody(id, 0, 1, java.util.Base64.getEncoder().encodeToString(small))
        watchSender.send(Envelope.make(Types.FILE_PART, part, from = Senders.PHONE), node, announce = true)
    }

    /** Typed on the phone. [replyTo]: the message it answers, which decides where it goes when an AI writes from several places. */
    fun sendFromPhone(agentId: String, text: String, attachments: List<Attachment> = emptyList(), replyTo: String? = null) {
        val body = MsgUserBody(text = text, replyTo = replyTo, attachments = attachments.ifEmpty { null }, shows = Protocol.SHOWS + Protocol.SCREEN)
        val env = Envelope.make(Types.MSG_USER, body, from = Senders.PHONE, agent = agentId)
        handle(env, sourceNode = null)
    }

    /** What the person asked before this error, to ask it again. Null if it's gone. */
    fun questionOf(error: ChatItem): ChatItem? = error.reply?.replyTo?.let { id -> items.value.lastOrNull { it.id == id && it.fromUser && it.via == null } }

    fun askAgain(question: ChatItem) = sendFromPhone(question.agent, question.text, question.attachments)

    /** Rings once, a moment later so that there's time to lock the phone. Not one of the day's calls. */
    fun tryCall(contact: Contact) {
        scope.launch {
            delay(TRY_CALL_MS)
            val body = Emotions.reply("<<<happy>>> This is a test call.").copy(urgent = "Just a test")
            val env = Envelope.make(Types.MSG_AGENT, body, from = Senders.PHONE, agent = contact.id)
            inbox.add(ChatItem(env.id, contact.id, false, body.text, "phone", reply = body, kind = InboxKind.NOTE), unread = true)
            urgent.ring(contact, "Just a test")
            introduce(contact.id)
            watchSender.send(env, null, announce = true)
        }
    }

    /** Push a sample agent message to the watch, to test notifications without talking. */
    fun pingWatchAsAgent(characterId: String, name: String) {
        val body = Emotions.reply("<<<happy>>> Hey, it's $name! <<<talking>>> Hold the button and talk to me any time.")
        val env = Envelope.make(Types.MSG_AGENT, body, from = Senders.PHONE, agent = characterId)
        inbox.add(ChatItem(env.id, characterId, false, body.text, "phone", reply = body))
        scope.launch { watchSender.send(env, null, announce = true) }
    }

    fun handle(env: Envelope, sourceNode: String?) {
        when (env.type) {
            Types.MSG_USER -> onUserMessage(env, sourceNode)
            Types.AGENTS_LIST -> scope.launch {
                if (relay.state.value != RelayState.UNPAIRED) requestAgents()
                watchSender.send(agentsForWatch(), sourceNode)
                if (approvals.state.value?.open?.isNotEmpty() == true) watchSender.send(approvalsForWatch(), sourceNode)
                // It may have been out of reach when they were read.
                inbox.lastRead.takeIf { it.isNotEmpty() }?.let { watchSender.send(readForWatch(it), sourceNode) }
            }
            Types.MSG_READ -> inbox.readOnWatch(env.bodyAs<MsgReadBody>().ids.map(Asking::idOf)).forEach(notifier::cancel)
            Types.STOP -> stop(env.bodyAs<StopBody>().ref, sourceNode)
            Types.APPROVALS_DO -> approvals.fromWatch(env.bodyAs())
            Types.PING -> scope.launch {
                // The watch waits for an answer, and this app may have slept since the question.
                relay.nudge()
                watchSender.send(Envelope.make(Types.PONG, EmptyBody(), from = Senders.PHONE), sourceNode)
            }
            Types.URGENT_STOP -> urgent.stop(tellWatch = false)
            Types.DEVICE_DID -> env.bodyAs<DeviceDidBody>().let { did -> gate.fromWatch(did.ref)?.let { tellComputer(it, did) } }
            Types.ABOUT -> watches.onAnswer(sourceNode, WatchVersion.Is(env.bodyAs()))
            Types.UNSUPPORTED -> env.bodyAs<UnsupportedBody>().let { old ->
                // An older watch can't do it, so the phone does.
                if (old.type == Types.DEVICE_DO) old.ref?.let(gate::fromWatch)?.let { scope.launch { doHere(it) } }
                else if (old.type !in setOf(Types.APPROVALS_STATE, Types.MSG_READ)) watches.onAnswer(sourceNode, WatchVersion.TooOld)
            }
            else -> scope.launch {
                Log.i(TAG, "too old for ${env.type}")
                watchSender.send(Envelope.make(Types.UNSUPPORTED, UnsupportedBody(env.type, env.id), from = Senders.PHONE), sourceNode)
            }
        }
    }

    /** A weak signal comes and goes, so one failure isn't the end. The computer drops a repeated id. */
    private suspend fun sendPatiently(env: Envelope): Boolean {
        val until = System.nanoTime() + PATIENT_MS * 1_000_000
        var pause = 1_000L
        while (!relay.send(env)) {
            if (relay.trouble.value != null || relay.state.value == RelayState.UNPAIRED || System.nanoTime() > until) return false
            Log.i(TAG, "no way to the relay, trying again in $pause ms")
            delay(pause)
            pause = (pause * 2).coerceAtMost(8_000)
            relay.nudge()
        }
        return true
    }

    private fun onUserMessage(env: Envelope, sourceNode: String?) {
        val agentId = env.agent ?: DEMO
        val said = env.bodyAs<MsgUserBody>()
        val text = said.text.orEmpty()
        val fromWatch = env.from == Senders.WATCH
        // The watch sends it again when it never heard that it arrived.
        if (fromWatch && items.value.any { it.id == env.id && it.fromUser }) {
            val answer = items.value.answerTo(env.id)
            val again = answer?.reply?.let { Envelope.make(Types.MSG_AGENT, it, from = Senders.PHONE, agent = answer.agent).copy(id = answer.id) }
                ?: status(agentId, if (agentId in _busy.value) StatusStates.RECEIVED else StatusStates.DONE, env.id)
            scope.launch { watchSender.send(again, sourceNode) }
            return
        }
        // The agent waits for an answer to its question, so that is what the next words are. Not for one from outside this
        // chat: that would take over what is meant for the agent on the computer, so there the person picks Reply.
        val about = said.replyTo?.let(Asking::idOf)?.let { id -> items.value.lastOrNull { it.id == id && it.agent == agentId && !it.fromUser } }
        val startsOver = about?.via == null && said.attachments.isNullOrEmpty() && !isConnector(agentId.removePrefix(PC)) && NewChat.isAsked(text)
        val question = if (startsOver) null else (about ?: items.value.lastOrNull { it.agent == agentId && !it.fromUser && !it.isPart && it.problem == null }?.takeIf { it.via == null || isConnector(agentId.removePrefix(PC)) })
            ?.takeIf { it.isOpenQuestion() }
        val waits = if (question != null && fromWatch && Asking.isLater(text)) putOff(question) else null
        if (waits != null) {
            scope.launch { watchSender.send(status(agentId, StatusStates.DONE, env.id, "I'll ask again in ${(waits + 59_000) / 60_000} min"), sourceNode) }
            return
        }
        if (question != null && text.isNotBlank() && said.attachments.isNullOrEmpty()) {
            _busy.update { it + agentId }
            scope.launch {
                val sent = answer(question, text, env.id, env.from)
                _busy.update { it - agentId }
                if (!sent) {
                    val body = NOT_ANSWERED.reply(env.id)
                    inbox.add(ChatItem(env.id, agentId, true, text, env.from))
                    val out = Envelope.make(Types.MSG_AGENT, body, from = Senders.PHONE, agent = agentId)
                    arrived(ChatItem(out.id, agentId, false, body.text, "phone", reply = body, problem = ""), onWatch = fromWatch)
                    if (fromWatch) watchSender.send(out, sourceNode)
                } else if (fromWatch) {
                    watchSender.send(status(agentId, StatusStates.DONE, env.id), sourceNode)
                }
            }
            return
        }
        // Written by the same AI somewhere else, so the one on the computer never hears of it.
        val away = about?.takeIf { it.via != null && it.askedBy != null }
        val history = items.value.thisChat(agentId).filter { it.problem == null && it.via == null }.map { Turn(it.fromUser, it.text) }
        inbox.add(ChatItem(env.id, agentId, true, text, env.from, attachments = said.attachments.orEmpty(), askedBy = away?.askedBy, via = away?.via))
        // The computer does it for its own agents. This phone does it for those it asks itself.
        if (startsOver && !agentId.startsWith(PC)) return startOver(agentId, env.id, sourceNode, fromWatch)
        _busy.update { it + agentId }
        scope.launch {
            val relayAgent = if (away != null) null else relayAgentFor(agentId)
            val relayPair = relay.pair
            val connector = away?.askedBy ?: agentId.removePrefix(PC).takeIf { relayAgent == null && isConnector(it) }
            // It reads this whenever it runs next, so nobody waits for the answer here.
            if (relayPair != null && connector != null && relay.send(env.copy(pair = relayPair, from = Senders.PHONE, agent = connector))) {
                _busy.update { it - agentId }
                if (fromWatch) watchSender.send(status(agentId, StatusStates.DONE, env.id, away?.let { SENT_OUTSIDE }), sourceNode)
                return@launch
            }
            if (relayAgent != null && relayPair != null) {
                pending[env.id] = Pending(agentId, sourceNode, fromWatch)
                // Tell the watch right away that the phone has it, so it doesn't give up waiting.
                if (fromWatch) watchSender.send(status(agentId, StatusStates.RECEIVED, env.id), sourceNode)
                // Same id, so the bridge's replyTo/ref matches what the watch is waiting on.
                Timing.mark(env.id, "sent")
                unheard += env.id
                if (sendPatiently(env.copy(pair = relayPair, from = Senders.PHONE, agent = relayAgent.id, body = withSetting(env.body, fromWatch, wishes.words.value.of(agentId), screens.on(agentId), relayAgent.usesDevice == true && deviceUse.on(agentId))))) {
                    waitForComputer(env.id)
                    return@launch
                }
                unheard -= env.id
                pending.remove(env.id)
            }
            if (fromWatch) {
                watchSender.send(status(agentId, StatusStates.RECEIVED, env.id), sourceNode)
                watchSender.send(status(agentId, StatusStates.THINKING, env.id, canStop = true), sourceNode)
            }
            var problem: String? = null
            val body = try {
                val backend = backendFor(agentId)
                if (away != null) NOT_SENT.reply(env.id)
                else if (agentId.startsWith(PC)) (relay.trouble.value ?: Problems.COMPUTER_AWAY).reply(env.id)
                else if (backend == null) Problems.notConnected(Brands.of(vendorOf(agentId)).name).reply(env.id)
                else {
                    val stop = CompletableDeferred<Unit>().also { stops[env.id] = it }
                    _doing.update { it + (agentId to Doing("Thinking", System.currentTimeMillis(), env.id)) }
                    val pages = screens.on(agentId)
                    // Lets go of the answer at once. The request itself ends when it next can.
                    val asking = scope.async { runCatching { backend.reply(Cast.byId(agentId), history, text, fromWatch, wishes.words.value.of(agentId), pages) } }
                    val raw = select<Result<String>?> { stop.onAwait { null }; asking.onAwait { it } }
                    if (raw == null) asking.cancel()
                    if (raw == null) Emotions.reply(STOPPED, replyTo = env.id) else answerOf(raw.getOrThrow(), env.id, pages)
                }
            } catch (e: Exception) {
                val net = if (e is java.io.IOException && e !is Refused) PhoneNet.now(context) else null
                Log.w(TAG, "$agentId didn't answer${net?.let { ", ${it.words}" }.orEmpty()}", e)
                val raw = if (e is Refused) e.message!! else PhoneNet.said(e)
                problem = Problems.tidy(raw) + net?.let { " (${it.words})" }.orEmpty()
                val why = if (net == null) null else net.why(e as java.io.IOException)
                (if (why != null) Problems.unreached(Brands.of(vendorOf(agentId)).name, why) else explain(agentId, raw)).reply(env.id)
            } finally {
                stops -= env.id
                _doing.update { it - agentId }
            }
            val out = Envelope.make(Types.MSG_AGENT, body, from = Senders.PHONE, agent = agentId, thread = env.thread)
            arrived(ChatItem(out.id, agentId, false, body.text, "phone", reply = body, problem = problem ?: "".takeIf { body.problem != null }), onWatch = fromWatch)
            _busy.update { it - agentId }
            if (fromWatch) watchSender.send(out, sourceNode) else if (!elsewhere(agentId)) tts.speak(body, Cast.byId(agentId), agent = agentId)
        }
    }

    private fun startOver(agentId: String, askedIn: String, node: String?, fromWatch: Boolean) {
        val body = Emotions.reply(NewChat.STARTED, replyTo = askedIn)
        val out = Envelope.make(Types.MSG_AGENT, body, from = Senders.PHONE, agent = agentId)
        arrived(ChatItem(out.id, agentId, false, body.text, "phone", reply = body), onWatch = fromWatch)
        inbox.startOver(agentId, out.id)
        if (fromWatch) scope.launch { watchSender.send(out, node) } else if (!elsewhere(agentId)) tts.speak(body, Cast.byId(agentId), agent = agentId)
    }

    /** Answers the question an agent asked with ask_me. False if it couldn't be sent, so the question stays open. */
    suspend fun answer(question: ChatItem, text: String, id: String = Ulid.next(), from: String = Senders.PHONE): Boolean {
        val ask = question.ask ?: return false
        val pair = relay.pair ?: return false
        val said = text.trim()
        val choice = ask.options?.firstOrNull { it.trim().equals(said.trimEnd('.', '!', '?'), ignoreCase = true) }
        val body = AnswerBody(ask.questionId, choice = choice, text = said.takeIf { choice == null })
        if (!relay.send(Envelope.make(Types.ANSWER, body, from = Senders.PHONE, pair = pair, agent = question.askedBy))) return false
        inbox.answered(question.id, choice ?: said)
        if (inbox.markItemRead(question.id)) notifier.cancel(question.agent)
        // The watch may still show it from when it was asked again.
        shownAgain.remove(question.id)?.let { n -> scope.launch { watchSender.send(readForWatch((1..n).map { Asking.againId(question.id, it) }), null) } }
        inbox.add(ChatItem(id, question.agent, true, choice ?: said, from))
        return true
    }

    /** Opened from the inbox. */
    fun onRead(item: InboxItem) {
        if (inbox.markItemRead(item.id)) notifier.cancel(item.contactId)
    }

    fun readAll() {
        inbox.items.value.filter { !it.read }.map { it.contactId }.distinct().forEach(notifier::cancel)
        inbox.markAllRead()
    }

    private fun status(agent: String, state: String, ref: String, note: String? = null, canStop: Boolean? = null) =
        Envelope.make(Types.STATUS, StatusBody(state = state, note = note, ref = ref, canStop = canStop), from = Senders.PHONE, agent = agent)

    /** Saves an AI's message, and says so unless the person sees or hears it already. False if it came before. */
    private fun arrived(item: ChatItem, onWatch: Boolean = false, urgent: String? = null, onRing: () -> Unit = {}): Boolean {
        // The watch shows a quick answer at once. A task's answer may come when nobody looks at it.
        val seen = showing.value == item.agent || (onWatch && item.kind == InboxKind.REPLY)
        if (!inbox.add(item, unread = !seen)) return false
        if (!seen) {
            val contact = contacts().firstOrNull { it.id == item.agent }
            val name = contact?.name ?: Brands.of(item.agent.removePrefix(PC)).name
            val from = named(name, item.via)
            val rings = urgent != null && contact != null && this.urgent.mayRing(item.agent)
            notifier.notify(item.agent, from, item.reply?.summary?.ifBlank { null } ?: item.text, Notifier.openChat(context, item.agent), silent = rings, from = Brands.of(contact?.kind ?: item.agent.removePrefix(PC), name))
            if (rings) {
                this.urgent.ring(contact!!.copy(name = from), urgent!!)
                onRing()
            }
        }
        return true
    }

    companion object {
        /** "mcp" or "mcp:<name>": an agent that uses the relay's own address for agents. */
        fun isConnector(agentId: String?) = agentId == "mcp" || agentId?.startsWith("mcp:") == true

        /** What is shown when an AI wrote from somewhere else and didn't say where. */
        internal const val ELSEWHERE = "outside this chat"
        /** The same, in messages saved by apps up to 0.1.1027. */
        private const val ELSEWHERE_BEFORE = "another chat"
        /** Nobody hears when it's read there, and that can take hours. */
        internal const val SENT_OUTSIDE = "Sent. An answer can take a while."
        private const val VIA_LENGTH = 24
        internal const val TRY_CALL_MS = 5_000L
        private const val PATIENT_MS = 30_000L

        internal fun named(name: String, via: String?) = if (via == null) name else "$name · ${if (via == ELSEWHERE_BEFORE) ELSEWHERE else via}"

        /** Who wrote a message with this [via]: "Duet", or "Claude outside this chat". */
        internal fun writer(name: String, via: String) = if (via == ELSEWHERE || via == ELSEWHERE_BEFORE) "$name $ELSEWHERE" else via

        /** What an agent on the computer says after a stop. */
        private const val STOPPED = "Stopped."

        /**
         * Where the message was said or typed, the person's own words on how to answer, and whether pages to fill in are
         * wanted, and what the agent may do here. The watch knows only the first.
         */
        internal fun withSetting(body: JsonObject, fromWatch: Boolean, wishes: String, screens: Boolean, device: Boolean = false): JsonObject {
            val shows = (body["shows"] as? JsonArray)?.filter { screens || it != JsonPrimitive(Protocol.SCREEN) }?.let { mapOf("shows" to JsonArray(it)) }.orEmpty()
            val can = if (device) mapOf("can" to JsonArray(DeviceDoBody.ACTIONS.map(::JsonPrimitive))) else emptyMap()
            return JsonObject(body - "can" + can + shows + mapOf("device" to JsonPrimitive(if (fromWatch) Senders.WATCH else Senders.PHONE), "wishes" to JsonPrimitive(wishes)))
        }

        internal fun mayGetRecordings(contactId: String) = contactId != DEMO && !isConnector(contactId.removePrefix(PC))

        private val NOT_SENT = Problem("Your reply wasn't sent.", listOf("Check your phone's internet.", "Then send it again."))
        private val NOT_ANSWERED = Problem("Your answer wasn't sent.", listOf("Check your phone's internet.", "Then answer again."))

        const val TAG = "OpenComsHub"

        /**
         * [askedOnWatch] is null when nobody is known to have asked. A [quiet] answer, one the person walked
         * away from, reaches the watch whichever device asked: the phone's notification stays on the phone.
         */
        internal fun answerGoesToWatch(askedOnWatch: Boolean?, quiet: Boolean) = askedOnWatch != false || quiet

        const val PC = "pc:"
        const val DEMO = "demo"
        /** An agent the watch normally leaves out keeps its page this long after it wrote. */
        private const val WROTE_MS = 24 * 60 * 60_000L
        private const val COMPUTER_MS = 8_000L
        private const val KEY_CONNECTIONS = "connections"
        private const val KEY_AGENTS = "relay_agents"
        private const val KEY_WATCH_NOTICE = "watch_notice_closed"
        private const val KEY_ORDER = "agent_order"
        private const val KEY_NEWS = "agent_news"
        private const val KEY_WATCHES = "known_watches"
        private const val KEY_PICKED = "picked_vendors"
        private const val KEY_ONBOARDED = "onboarded"
        private const val KEY_WISHES = "wishes"
        private const val KEY_SCREENS = "screens"
        private const val KEY_DEVICE = "device_use"
        /** the notification that offers what an agent prepared */
        private const val DEVICE = "device:"
        private val WATCH_DOES = setOf("timer", "alarm", "look")
    }
}
