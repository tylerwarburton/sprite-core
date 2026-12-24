package dev.opencoms.phone

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.SpeechSource
import dev.opencoms.protocol.VoiceFlags
import dev.opencoms.protocol.VoiceStateBody
import dev.opencoms.protocol.VoiceWire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.util.Locale

/** What the user chose on the Voice screen. Keys are stored with it, wrapped by [Secrets]. */
@Serializable
data class VoiceSettings(
    /** service id → key given only for speech. A key the AI is already connected with is used without asking again. */
    val keys: Map<String, String> = emptyMap(),
    /** ElevenLabs is an extra: linking it does nothing until this is on. */
    val elevenOn: Boolean = false,
    /** "service/ai" → voice id */
    val voices: Map<String, String> = emptyMap(),
    val elevenVoices: List<ElevenVoice> = emptyList(),
    /** The paired computer can get ElevenLabs passes, so no key is needed here. */
    val elevenFromComputer: Boolean = false,
    /** Kokoro has been downloaded to this phone. */
    val kokoro: Boolean = false,
    /** AI → service picked for it instead of the usual one. Never ElevenLabs, which has its own switch. */
    val choices: Map<String, String> = emptyMap(),
    /** Service picked for speech to text, for every AI. Null = the usual one. */
    val listener: String? = null,
)

@Serializable
data class ElevenVoice(val id: String, val name: String, val note: String = "")

/** Decides which service speaks and listens for an AI. Pure, so the rules can be tested. */
object VoicePlan {
    val AIS = listOf("claude", "chatgpt", "gemini", "grok", "copilot", "openrouter", "openclaw", "hermes")

    /** The company behind an agent kind, e.g. Codex speaks with OpenAI's voices. */
    fun company(kind: String): String = when (kind) {
        "claude-code" -> "claude"
        "codex", "openai" -> "chatgpt"
        "google" -> "gemini"
        "xai" -> "grok"
        else -> kind
    }

    /** The company's own speech service, if it lets other apps use one. */
    fun ownService(ai: String): SpeechService? = SpeechService.byId(ai)?.takeIf { it in COMPANIES }

    /** The AI companies' own services, each with a key from that company. */
    val COMPANIES: List<SpeechService> get() = SpeechService.all.filter { it != ElevenSpeech && it != KokoroSpeech }

    /** What an AI can speak and listen with right now. */
    fun options(ready: Set<String>, elevenOn: Boolean): List<SpeechService> =
        SpeechService.all.filter { it.id in ready && (it != ElevenSpeech || elevenOn) }

    /** The one picked for this AI; else ElevenLabs when turned on; else the AI's own; else another linked one (Claude has none of its own); else Kokoro. */
    fun serviceFor(ai: String, ready: Set<String>, elevenOn: Boolean, choice: String? = null): SpeechService? =
        pick(ai, options(ready, elevenOn), choice)

    /**
     * The same for listening, which not every service can do. [listener] was picked for all of it. The ElevenLabs
     * switch is about voices: with a key on this phone ([elevenKey]) it still listens when nothing else can.
     */
    fun listenerFor(ai: String, ready: Set<String>, elevenOn: Boolean, choice: String? = null, listener: String? = null, elevenKey: Boolean = false): SpeechService? =
        listeners(ready).firstOrNull { it.id == listener }
            ?: pick(ai, options(ready, elevenOn).filter { it.listens }, choice)
            ?: ElevenSpeech.takeIf { elevenKey && it.id in ready }

    /** Everything linked that can do speech to text. */
    fun listeners(ready: Set<String>): List<SpeechService> = SpeechService.all.filter { it.listens && it.id in ready }

    private fun pick(ai: String, options: List<SpeechService>, choice: String?): SpeechService? {
        options.firstOrNull { it.id == choice }?.let { return it }
        if (ElevenSpeech in options) return ElevenSpeech
        val own = options
        return own.firstOrNull { it.id == ai } ?: own.firstOrNull()
    }
}

/** Phone-side speech: settings, keys, and the service to use for each AI. */
class VoiceCenter private constructor(private val context: Context) : SpeechSource {
    private val prefs = context.getSharedPreferences("opencoms", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _settings = MutableStateFlow(
        Secrets.unwrap(prefs.getString(KEY, null))?.let { runCatching { Protocol.json.decodeFromString(VoiceSettings.serializer(), it) }.getOrNull() } ?: VoiceSettings(),
    )
    val settings: StateFlow<VoiceSettings> = _settings.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    /** Why the last try with a linked service failed, so the built-in voice took over. Null once one works again. */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _checks = MutableStateFlow<Map<String, VoiceCheck>>(emptyMap())
    /** service id → whether it really worked, from a test or from the last time it was used. Forgotten when the app closes. */
    val checks: StateFlow<Map<String, VoiceCheck>> = _checks.asStateFlow()

    /** Replaced in tests, which have no accounts. */
    internal var tryService: suspend (SpeechService, String) -> VoiceCheck = { service, voice ->
        val listen: (((String) -> Unit, (String) -> Unit) -> Listening)? = if (service.listens) { done, failed -> open(service, {}, done, failed) } else null
        tryOut(say = { text, onAudio -> say(service, voice, text, onAudio) }, open = listen)
    }

    /** The open voice on this phone. */
    val kokoro = Kokoro(
        File(context.filesDir, "kokoro"), scope,
        soundList = { context.assets.open("kokoro/us.txt").use { it.readBytes() } },
        http = speechHttp,
        onReady = { there -> change { it.copy(kokoro = there) } },
        log = { Log.i(TAG, it) },
    ).also { k ->
        KokoroSpeech.phone = k
        // Restored from a backup, or removed by hand: what's on the phone counts.
        val there = k.state.value == Kokoro.State.Ready
        if (there != _settings.value.kokoro) _settings.value = _settings.value.copy(kokoro = there)
    }

    private val hub get() = OpenComsApp.instance.hub

    /** Passes from the paired computer, when the ElevenLabs key is kept there and not here. */
    val passes = VoicePasses(scope, SystemClock::elapsedRealtime) { hub.askForVoice(it) }

    private fun usesPasses(service: SpeechService) = service == ElevenSpeech && keyFor(service) == null

    /** The computer is connected: ask what it has. */
    fun onComputer() = passes.refresh(spares = _settings.value.elevenOn && usesPasses(ElevenSpeech))

    fun onVoiceState(s: VoiceStateBody) {
        val old = _settings.value
        val voices = s.voices?.takeIf { old.keys[ElevenSpeech.id] == null }?.map { v -> ElevenSpeech.option(v.id, v.name).let { ElevenVoice(it.id, it.name, it.note) } }
        // A failed try says nothing new about whether it's set up there.
        val lent = if (s.note != null && s.available) old.elevenFromComputer else s.available
        if (lent != old.elevenFromComputer || (voices != null && voices != old.elevenVoices)) {
            change { it.copy(elevenFromComputer = lent, elevenVoices = voices ?: it.elevenVoices) }
        }
        passes.onState(s)
    }

    /** The computer just answered someone, so it's worth another try if passes had stopped. */
    fun computerIsBack() {
        val s = _settings.value
        if (s.elevenOn && s.elevenFromComputer && usesPasses(ElevenSpeech)) passes.retry()
    }

    /** Unpaired, or a computer too old for this. */
    fun forgetComputer() {
        passes.clear()
        if (_settings.value.elevenFromComputer) change { it.copy(elevenFromComputer = false) }
    }

    fun turnEleven(on: Boolean) {
        change { it.copy(elevenOn = on) }
        if (on && usesPasses(ElevenSpeech)) passes.refresh(spares = true)
    }

    /** ElevenLabs replaces its standard voices now and then, so the list is read again when it's shown. */
    suspend fun refreshVoices() {
        val key = keyFor(ElevenSpeech)
        if (key == null) {
            if (_settings.value.elevenFromComputer) onComputer()
            return
        }
        val now = runCatching { ElevenSpeech.loadVoices(key) }.getOrNull()?.map { ElevenVoice(it.id, it.name, it.note) } ?: return
        if (now.isNotEmpty() && now != _settings.value.elevenVoices) change { it.copy(elevenVoices = now) }
    }

    @Synchronized
    fun change(f: (VoiceSettings) -> VoiceSettings) {
        val next = f(_settings.value)
        prefs.edit().putString(KEY, Secrets.wrap(Protocol.json.encodeToString(VoiceSettings.serializer(), next))).apply()
        _settings.value = next
        _problem.value = null
        tellWatch()
    }

    fun keyFor(service: SpeechService): String? =
        (_settings.value.keys[service.id] ?: hub.connections.value.firstOrNull { it.vendor == service.id }?.apiKey)?.takeIf { it.isNotBlank() }

    fun ready(): Set<String> =
        SpeechService.all.filter { keyFor(it) != null || (it == KokoroSpeech && _settings.value.kokoro) || (it == ElevenSpeech && _settings.value.elevenFromComputer && passes.down.value == null) }.map { it.id }.toSet()

    /** "claude" for contact ids like "claude" and "pc:claude". */
    fun aiFor(contactId: String): String {
        val id = contactId.removePrefix(Hub.PC)
        val vendor = if (contactId.startsWith(Hub.PC)) hub.agents.value.firstOrNull { it.id == id }?.vendor else null
        return VoicePlan.company(vendor ?: id)
    }

    fun serviceFor(ai: String): SpeechService? = _settings.value.let { VoicePlan.serviceFor(ai, ready(), it.elevenOn, it.choices[ai]) }

    /** What to ask when someone talks. ElevenLabs may be back by now, so it's tried even after it had no passes. */
    fun serviceToTry(ai: String): SpeechService? =
        serviceFor(ai)?.takeIf { it != KokoroSpeech } ?: _settings.value.let { VoicePlan.serviceFor(ai, setUp(), it.elevenOn, it.choices[ai]) }

    fun listenerFor(ai: String): SpeechService? = listenerFor(ai, ready())

    private fun listenerFor(ai: String, among: Set<String>): SpeechService? =
        _settings.value.let { VoicePlan.listenerFor(ai, among, it.elevenOn, it.choices[ai], it.listener, elevenKey = ElevenSpeech.id in it.keys) }

    fun listenerToTry(ai: String): SpeechService? = listenerFor(ai) ?: listenerFor(ai, setUp())

    fun chooseListener(service: SpeechService) = change { it.copy(listener = service.id) }

    /** Like [ready], but a problem of the moment doesn't count. */
    private fun setUp(): Set<String> = ready() + listOfNotNull(ElevenSpeech.id.takeIf { _settings.value.elevenFromComputer })

    /** Picking ElevenLabs means going back to what its switch does for everyone. */
    fun chooseService(ai: String, service: SpeechService) =
        change { it.copy(choices = if (service == ElevenSpeech) it.choices - ai else it.choices + (ai to service.id)) }

    /** Lets the service say a few words and then listen to them. Keeps going when the screen closes. */
    fun check(service: SpeechService, ai: String) {
        val voice = voiceFor(service, ai) ?: return
        synchronized(_checks) {
            if (_checks.value[service.id]?.busy == true) return
            _checks.value += service.id to VoiceCheck(VoiceCheck.Busy, VoiceCheck.Busy)
        }
        scope.launch {
            val found = tryService(service, voice)
            // Unlinked meanwhile: the answer is about a key that's gone.
            synchronized(_checks) { if (service.id in _checks.value) _checks.value += service.id to found }
        }
    }

    private fun note(service: SpeechService, f: (VoiceCheck) -> VoiceCheck) = synchronized(_checks) {
        val old = _checks.value[service.id] ?: VoiceCheck()
        if (!old.busy) _checks.value += service.id to f(old)
    }

    private fun forgetCheck(service: SpeechService) = synchronized(_checks) { _checks.value -= service.id }

    fun voicesOf(service: SpeechService): List<VoiceOption> =
        if (service == ElevenSpeech) _settings.value.elevenVoices.map { VoiceOption(it.id, it.name, it.note) } else service.voices

    fun voiceFor(service: SpeechService, ai: String): String? {
        val options = voicesOf(service)
        return _settings.value.voices["${service.id}/$ai"]?.takeIf { v -> options.any { it.id == v } } ?: service.defaultVoice(ai, options)
    }

    fun pickVoice(service: SpeechService, ai: String, voice: String) = change { it.copy(voices = it.voices + ("${service.id}/$ai" to voice)) }

    private var sample: Job? = null
    private val samplePlayer by lazy { PcmPlayer() }

    /** A sample that was asked for. Until [sounding], the voice is still being made. */
    data class Sample(val voice: String, val sounding: Boolean = false, val muted: Boolean = false, val problem: String? = null)

    private val _sampling = MutableStateFlow<Sample?>(null)
    val sampling: StateFlow<Sample?> = _sampling.asStateFlow()

    /** Plays one voice, whoever uses it. */
    @Synchronized
    fun play(service: SpeechService, voice: String) {
        // A second tap while it's getting ready must not start it all over.
        if (sample?.isActive == true && _sampling.value?.voice == voice && _sampling.value?.sounding == false) return
        val before = sample
        stopPlaying()
        val mine = Sample(voice, muted = volume() == 0)
        _sampling.value = mine
        sample = scope.launch {
            before?.join()
            try {
                // The next sentence is made while this one plays.
                val made = Channel<ByteArray>(Channel.UNLIMITED)
                coroutineScope {
                    launch {
                        try { say(service, voice, SAMPLE) { made.trySend(it) } } finally { made.close() }
                    }
                    for (pcm in made) {
                        _sampling.compareAndSet(mine, mine.copy(sounding = true))
                        samplePlayer.write(pcm)
                    }
                }
                samplePlayer.drain()
                _sampling.compareAndSet(mine.copy(sounding = true), null)
            } catch (e: IOException) {
                Log.w(TAG, "no sample of ${service.id}: ${e.message}")
                samplePlayer.stop()
                _sampling.value = mine.copy(problem = Problems.voice(e.message))
            }
        }
    }

    /** For a phone where Kokoro is slow: what was tried and how it went. */
    fun kokoroDetails(): String = buildString {
        append("${Build.MANUFACTURER} ${Build.MODEL}")
        if (Build.VERSION.SDK_INT >= 31) append(", ${Build.SOC_MODEL}")
        append(", Android ${Build.VERSION.RELEASE}, OpenComs ${BuildConfig.VERSION_NAME}, ${Kokoro.fastCores()} of ${Runtime.getRuntime().availableProcessors()} cores fast\n")
        kokoro.tuning.value?.results?.forEach { (s, r) -> append("${s.name}: ${"%.2f".format(Locale.US, r)}\n") }
        kokoro.pace.value?.let { append("last: first sound ${it.firstMs} ms, ${"%.2f".format(Locale.US, it.ratio)}\n") }
        append("media volume ${volume()}")
    }

    private fun volume() = context.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_MUSIC)

    @Synchronized
    fun stopPlaying() {
        sample?.cancel()
        samplePlayer.stop()
        _sampling.value = null
    }

    /** Checks the key with the service before saving it. */
    suspend fun link(service: SpeechService, rawKey: String): Result<Unit> = runCatching {
        val key = rawKey.trim()
        if (service == ElevenSpeech) {
            val voices = ElevenSpeech.loadVoices(key)
            if (voices.isEmpty()) error("This account has no voices yet. Add some in ElevenLabs first.")
            change { s -> s.copy(keys = s.keys + (service.id to key), elevenOn = true, elevenVoices = voices.map { ElevenVoice(it.id, it.name, it.note) }) }
        } else {
            DirectBackend.verify(Vendors.byId(service.id)!!, key).getOrThrow()
            change { s -> s.copy(keys = s.keys + (service.id to key)) }
        }
        forgetCheck(service)
    }

    fun unlink(service: SpeechService) = change { s ->
        s.copy(
            keys = s.keys - service.id,
            elevenOn = if (service == ElevenSpeech) false else s.elevenOn,
            elevenVoices = if (service == ElevenSpeech) emptyList() else s.elevenVoices,
            choices = s.choices.filterValues { it != service.id },
            listener = s.listener.takeIf { it != service.id },
        )
    }.also { forgetCheck(service) }.also { if (service == ElevenSpeech && _settings.value.elevenFromComputer) onComputer() }

    override suspend fun stream(agent: String, text: String, onAudio: suspend (ByteArray) -> Unit) {
        val ai = aiFor(agent)
        val service = serviceToTry(ai) ?: error("no speech service linked")
        val voice = voiceFor(service, ai) ?: error("no voice for $ai")
        val started = System.currentTimeMillis()
        var first = true
        var listenerGone = false
        try {
            val play: suspend (ByteArray) -> Unit = {
                if (first) {
                    first = false
                    Log.i(TAG, "${service.id} first audio after ${System.currentTimeMillis() - started} ms")
                }
                try {
                    onAudio(it)
                } catch (e: Exception) {
                    listenerGone = true
                    throw e
                }
            }
            try {
                say(service, voice, text, play)
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (!first || listenerGone) throw e
                // Nothing was said yet, so a dropped connection or a used-up pass costs one more try.
                Log.i(TAG, "${service.id} failed after ${System.currentTimeMillis() - started} ms, trying again: ${e.message}")
                say(service, voice, text, play)
            }
            _problem.value = null
            note(service) { it.copy(talks = VoiceCheck.Works) }
        } catch (e: Exception) {
            Log.w(TAG, "${service.id} couldn't speak: ${e.message}")
            // An interrupted reply is not the service's fault.
            if (!listenerGone && currentCoroutineContext().isActive) {
                _problem.value = problemText(service, e.message)
                note(service) { it.copy(talks = VoiceCheck.failed(e.message)) }
                // Nothing was said yet, so the voice on this phone can still say all of it.
                if (first && service != KokoroSpeech && KokoroSpeech.id in ready()) {
                    return say(KokoroSpeech, voiceFor(KokoroSpeech, ai)!!, text, onAudio)
                }
            }
            throw e
        }
    }

    private suspend fun say(service: SpeechService, voice: String, text: String, onAudio: suspend (ByteArray) -> Unit) {
        val key = if (service == KokoroSpeech) "" else keyFor(service)
        if (key != null) service.speak(key, voice, text, onAudio) else ElevenSpeech.speakWithPass(passes.take(Pass.SPEAK), voice, text, onAudio)
    }

    private fun open(service: SpeechService, onPartial: (String) -> Unit, done: (String) -> Unit, failed: (String) -> Unit): Listening {
        val key = keyFor(service) ?: return LateListening(scope, failed) {
            SttSession(ElevenSpeech.listen(withPass = true), passes.take(Pass.LISTEN), onPartial, done, failed)
        }
        return SttSession(service.listen(), key, onPartial, done, failed)
    }

    fun listen(agent: String, onPartial: (String) -> Unit, onFinal: (String) -> Unit, onError: (String) -> Unit): Listening? {
        val ai = aiFor(agent)
        if (serviceToTry(ai) == KokoroSpeech) kokoro.warm()
        val service = listenerToTry(ai) ?: return null
        val done: (String) -> Unit = {
            _problem.value = null
            if (it.isNotBlank()) note(service) { c -> c.copy(hears = VoiceCheck.Works) }
            onFinal(it)
        }
        val failed: (String) -> Unit = {
            _problem.value = problemText(service, it)
            note(service) { c -> c.copy(hears = VoiceCheck.failed(it)) }
            onError(it)
        }
        return open(service, onPartial, done, failed)
    }

    private fun problemText(service: SpeechService, why: String?) = "${service.name}: ${Problems.voice(why)}"

    /** Leaves a note the watch can read at any time: is the phone set up for speech? */
    fun tellWatch() {
        scope.launch {
            try {
                val elevenOn = _settings.value.elevenOn
                val flags = VoiceFlags(
                    stt = listenerFor("", setUp()) != null,
                    tts = VoicePlan.serviceFor("", setUp(), elevenOn) != null,
                )
                val req = PutDataMapRequest.create(VoiceWire.PATH_CONFIG)
                req.dataMap.putString(VoiceWire.CONFIG_KEY, Protocol.json.encodeToString(VoiceFlags.serializer(), flags))
                Wearable.getDataClient(context).putDataItem(req.asPutDataRequest().setUrgent()).await()
            } catch (e: Exception) {
                Log.w(TAG, "can't reach the watch", e)
            }
        }
    }

    companion object {
        private const val TAG = "OpenComsVoice"
        private const val KEY = "voice_settings"
        private const val SAMPLE = "Hi, this is how I sound. Your meeting moved to three, and Alex asked you to bring the new drawings."

        @Volatile private var instance: VoiceCenter? = null
        fun get(context: Context): VoiceCenter = instance ?: synchronized(this) {
            instance ?: VoiceCenter(context.applicationContext).also { instance = it }
        }
    }
}
