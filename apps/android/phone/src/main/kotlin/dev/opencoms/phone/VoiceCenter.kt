package dev.opencoms.phone

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.SpeechSource
import dev.opencoms.protocol.VoiceFlags
import dev.opencoms.protocol.VoiceStateBody
import dev.opencoms.protocol.VoiceWire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.Serializable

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

    /** ElevenLabs when turned on; else the AI's own service; else another linked one (Claude has none of its own). */
    fun serviceFor(ai: String, ready: Set<String>, elevenOn: Boolean): SpeechService? {
        if (elevenOn && ElevenSpeech.id in ready) return ElevenSpeech
        val own = SpeechService.all.filter { it != ElevenSpeech && it.id in ready }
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

    private val hub get() = OpenComsApp.instance.hub

    /** Passes from the paired computer, when the ElevenLabs key is kept there and not here. */
    val passes = VoicePasses(scope, SystemClock::elapsedRealtime) { hub.askForVoice(it) }

    init {
        // The watch must not count on speech that isn't there.
        scope.launch { passes.down.drop(1).collect { tellWatch() } }
    }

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
        SpeechService.all.filter { keyFor(it) != null || (it == ElevenSpeech && _settings.value.elevenFromComputer && passes.down.value == null) }.map { it.id }.toSet()

    /** "claude" for contact ids like "claude" and "pc:claude". */
    fun aiFor(contactId: String): String {
        val id = contactId.removePrefix(Hub.PC)
        val vendor = if (contactId.startsWith(Hub.PC)) hub.agents.value.firstOrNull { it.id == id }?.vendor else null
        return VoicePlan.company(vendor ?: id)
    }

    fun serviceFor(ai: String): SpeechService? = VoicePlan.serviceFor(ai, ready(), _settings.value.elevenOn)

    fun voicesOf(service: SpeechService): List<VoiceOption> =
        if (service == ElevenSpeech) _settings.value.elevenVoices.map { VoiceOption(it.id, it.name, it.note) } else service.voices

    fun voiceFor(service: SpeechService, ai: String): String? {
        val options = voicesOf(service)
        return _settings.value.voices["${service.id}/$ai"]?.takeIf { v -> options.any { it.id == v } } ?: service.defaultVoice(ai, options)
    }

    fun pickVoice(service: SpeechService, ai: String, voice: String) = change { it.copy(voices = it.voices + ("${service.id}/$ai" to voice)) }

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
    }

    fun unlink(service: SpeechService) = change { s ->
        s.copy(
            keys = s.keys - service.id,
            elevenOn = if (service == ElevenSpeech) false else s.elevenOn,
            elevenVoices = if (service == ElevenSpeech) emptyList() else s.elevenVoices,
        )
    }.also { if (service == ElevenSpeech && _settings.value.elevenFromComputer) onComputer() }

    override suspend fun stream(agent: String, text: String, onAudio: suspend (ByteArray) -> Unit) {
        val ai = aiFor(agent)
        val service = serviceFor(ai) ?: error("no speech service linked")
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
            val key = keyFor(service)
            if (key != null) service.speak(key, voice, text, play) else ElevenSpeech.speakWithPass(passes.take(Pass.SPEAK), voice, text, play)
            _problem.value = null
        } catch (e: Exception) {
            Log.w(TAG, "${service.id} couldn't speak: ${e.message}")
            // An interrupted reply is not the service's fault.
            if (!listenerGone && currentCoroutineContext().isActive) _problem.value = problemText(service, e.message)
            throw e
        }
    }

    fun listen(agent: String, onPartial: (String) -> Unit, onFinal: (String) -> Unit, onError: (String) -> Unit): Listening? {
        val service = serviceFor(aiFor(agent)) ?: return null
        val done: (String) -> Unit = { _problem.value = null; onFinal(it) }
        val failed: (String) -> Unit = { _problem.value = problemText(service, it); onError(it) }
        val key = keyFor(service) ?: return LateListening(scope, failed) {
            SttSession(ElevenSpeech.listen(withPass = true), passes.take(Pass.LISTEN), onPartial, done, failed)
        }
        return SttSession(service.listen(), key, onPartial, done, failed)
    }

    private fun problemText(service: SpeechService, why: String?) = "${service.name}: ${why?.takeIf { it.isNotBlank() } ?: "no answer"}"

    /** Leaves a note the watch can read at any time: can the phone do speech? */
    fun tellWatch() {
        scope.launch {
            try {
                val on = VoicePlan.serviceFor("", ready(), _settings.value.elevenOn) != null
                val req = PutDataMapRequest.create(VoiceWire.PATH_CONFIG)
                req.dataMap.putString(VoiceWire.CONFIG_KEY, Protocol.json.encodeToString(VoiceFlags.serializer(), VoiceFlags(stt = on, tts = on)))
                Wearable.getDataClient(context).putDataItem(req.asPutDataRequest().setUrgent()).await()
            } catch (e: Exception) {
                Log.w(TAG, "can't reach the watch", e)
            }
        }
    }

    companion object {
        private const val TAG = "OpenComsVoice"
        private const val KEY = "voice_settings"

        @Volatile private var instance: VoiceCenter? = null
        fun get(context: Context): VoiceCenter = instance ?: synchronized(this) {
            instance ?: VoiceCenter(context.applicationContext).also { instance = it }
        }
    }
}
