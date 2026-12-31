package dev.opencoms.phone

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import dev.opencoms.ui.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.opencoms.protocol.AudioLane
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.RecorderNow
import dev.opencoms.protocol.RecorderWire
import dev.opencoms.protocol.Recording
import dev.opencoms.protocol.RecordingNow
import dev.opencoms.protocol.recordingOf
import dev.opencoms.protocol.writeWhole
import dev.opencoms.ui.RecorderCore
import dev.opencoms.ui.RecordingFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException

/** One stretch by one speaker. [speaker] counts from 1, null when only one person talks. [heard] is who it was, and [first] what the words were, before the person corrected it. */
@Serializable
data class TranscriptLine(val at: Long, val text: String, val speaker: Int? = null, val end: Long? = null, val heard: Int? = null, val first: String? = null) {
    /** The only one who talks is the first. */
    val who: Int get() = speaker ?: 1
}

/** What wrote it down, and when, so a later try can be told apart from this one. */
@Serializable
data class WrittenBy(val service: String, val model: String, val time: Long, val settings: Map<String, String> = emptyMap())

@Serializable
data class SavedRecording(
    val recording: Recording,
    /** null until it's written down */
    val lines: List<TranscriptLine>? = null,
    /** why writing it down failed; it isn't tried again by itself */
    val problem: String? = null,
    /** what the person said who each speaker is */
    val names: Map<Int, String> = emptyMap(),
    /** speakers that are the person with the phone; more than one when the voice was split in two */
    val me: Set<Int> = emptySet(),
    /** names that were heard in the talk, until the person says */
    val guesses: Map<Int, String> = emptyMap(),
    /** null for those from before this was noted, all by ElevenLabs */
    val by: WrittenBy? = null,
    /** how each line sounded, by its number, once that was measured */
    val tones: Map<Int, LineTone> = emptyMap(),
    /** names of saved voices that sound like these speakers, until the person says */
    val voices: Map<Int, String> = emptyMap(),
    /** what the person called it */
    val title: String? = null,
    /** moments of lines that got a highlight afterwards */
    val marked: List<Long> = emptyList(),
    /** those of the recording's highlights that the person took away */
    val unmarked: Set<Long> = emptySet(),
) {
    val id: String get() = recording.id

    /** Lines with a highlight. */
    val highlighted: Set<Int> get() = (taps + marked).mapNotNull { lineOf(it) }.toSet()

    /** People press just after they heard it, so the line said a moment earlier counts. */
    internal fun lineOfTap(m: Long): Int {
        val all = lines.orEmpty()
        val said = all.indexOfLast { it.at <= m - LATE_MS }.coerceAtLeast(0)
        // Right after a pause, what was said before it is long over.
        val on = recording.resumed.lastOrNull { it.at <= m }?.at ?: 0
        if (all.isEmpty() || all[said].at >= on) return said
        return all.indexOfFirst { it.at in on..m }.takeIf { it >= 0 } ?: said
    }

    val speakers: List<Int> get() = lines.orEmpty().map { it.who }.distinct().sorted()

    /** Who that is, as far as the person said. */
    fun known(speaker: Int): String? = if (speaker in me) ME else names[speaker]

    fun label(speaker: Int): String = known(speaker) ?: (voices[speaker] ?: guesses[speaker])?.let { "$it?" } ?: "Speaker $speaker"
}

internal const val ME = "Me"

private const val LATE_MS = 2_000L

/**
 * The recordings on this phone: `<id>.aac` with its `<id>.json`, `<id>.words` with every single word once
 * it is written down, and `<id>.facts` as the watch or a saved file put it, for what only a newer app understands.
 */
class RecordingShelf(private val dir: File) {
    fun sound(id: String) = File(dir, "$id.aac")
    private fun meta(id: String) = File(dir, "$id.json")
    private fun broken(id: String) = File(dir, "$id.broken")
    fun words(id: String) = File(dir, "$id.words")
    fun facts(id: String) = File(dir, "$id.facts")
    internal fun old(id: String) = OldTexts(File(dir, "$id.old"))

    private fun read(page: File): SavedRecording? = runCatching { Protocol.json.decodeFromString(SavedRecording.serializer(), page.readText()) }.getOrNull()

    fun page(id: String): SavedRecording? = read(meta(id))

    /** Sound whose page is missing or broken gets a new one, from whatever is still there. A page that only this version can't read stays next to it. */
    fun rescue() {
        dir.listFiles { f -> f.extension == "aac" && f.length() > 0 }.orEmpty().map { it.nameWithoutExtension }.filter { read(meta(it)) == null }.forEach { id ->
            meta(id).renameTo(broken(id))
            val said = runCatching { Protocol.json.decodeFromString(SavedRecording.serializer(), facts(id).readText()) }.getOrNull()
            val r = said ?: SavedRecording(recordingOf(id, sound(id)))
            val text = runCatching { ElevenTranscriber.read(words(id).readText(), r.recording.resumed.map { it.at }) }.getOrNull()
            save(if (r.lines != null || text == null) r else r.copy(lines = text.lines, guesses = text.guesses))
        }
    }

    /** Newest first. */
    fun all(): List<SavedRecording> = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
        .mapNotNull { f -> read(f) }
        .sortedByDescending { it.recording.startedAt }

    fun save(r: SavedRecording) {
        dir.mkdirs()
        meta(r.id).writeWhole(Protocol.json.encodeToString(SavedRecording.serializer(), r))
    }

    /** From the watch. The same one can come twice, when the watch didn't hear that it arrived. */
    fun keep(r: Recording, part: File, said: String? = null) {
        dir.mkdirs()
        said?.let { facts(r.id).writeText(it) }
        // The page first: sound that lies here without one would never show up.
        val new = !has(r.id)
        if (new) save(SavedRecording(r))
        if (part.renameTo(sound(r.id))) return
        if (new) meta(r.id).delete()
        throw IOException("can't save the recording")
    }

    fun has(id: String) = meta(id).exists()

    /** Back from a file. The sound counts only once it's whole, so one that broke off in the middle isn't there at all. */
    fun load(r: SavedRecording, words: String?, facts: String, old: Map<String, String>, sound: java.io.InputStream?) {
        dir.mkdirs()
        val part = File(dir, "${r.id}.loading")
        if (sound != null) try { part.outputStream().use { sound.copyTo(it) } } catch (e: IOException) { part.delete(); throw e }
        words?.let { words(r.id).writeText(it) }
        facts(r.id).writeText(facts)
        old.forEach { (name, text) -> File(dir, "${r.id}.old").apply { mkdirs() }.resolve(name).writeText(text) }
        save(r)
        if (sound != null && !part.renameTo(sound(r.id))) { delete(r.id); throw IOException("can't save the sound") }
    }

    fun delete(id: String) {
        sound(id).delete()
        words(id).delete()
        facts(id).delete()
        broken(id).delete()
        old(id).delete()
        meta(id).delete()
    }

    fun receive(input: java.io.InputStream, output: java.io.OutputStream) = AudioLane.receive(dir, input, output, ::keep)
}

/**
 * The recorder on phone and watch: its switch, a running recording on either, and everything recorded.
 * [offered] is false in the Google Play build: it stays off there, because that build asks for neither
 * location nor a service that runs in the background (src/release/AndroidManifest.xml).
 */
class RecorderCenter(private val context: Context, private val scope: CoroutineScope, val offered: Boolean = !BuildConfig.PLAY) : DataClient.OnDataChangedListener {
    private val prefs = context.getSharedPreferences("opencoms_recorder", Context.MODE_PRIVATE)
    internal val shelf = RecordingShelf(File(context.filesDir, "recordings"))

    private val _on = MutableStateFlow(offered && prefs.getBoolean("on", false))
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private val _all = MutableStateFlow<List<SavedRecording>>(emptyList())
    val all: StateFlow<List<SavedRecording>> = _all.asStateFlow()

    private val _places = MutableStateFlow(prefs.getBoolean("places", false))
    /** Whether phone and watch note where they record. */
    val places: StateFlow<Boolean> = _places.asStateFlow()

    private val _exactPlaces = MutableStateFlow(prefs.getBoolean("places_exact", true))
    /** The exact place, or only the general area. Android may still allow less. */
    val exactPlaces: StateFlow<Boolean> = _exactPlaces.asStateFlow()

    /** This phone's own microphone, held by [PhoneRecorderService]. */
    val core = RecorderCore(context, RecordingFiles(File(context.filesDir, "recording")), deaf = { inCall -> if (inCall) NO_CALLS else "Can't hear anything. Is the microphone off?" })

    /** A recording that's running on a watch, by its node id. */
    private val _running = MutableStateFlow<Map<String, RecordingNow>>(emptyMap())
    val running: StateFlow<Map<String, RecordingNow>> = _running.asStateFlow()

    /** Finished recordings that are still on a watch, by its node id. */
    private val _onWatch = MutableStateFlow<Map<String, Int>>(emptyMap())
    val onWatch: StateFlow<Map<String, Int>> = _onWatch.asStateFlow()

    private val _writing = MutableStateFlow<String?>(null)
    /** the one being written down right now */
    val writing: StateFlow<String?> = _writing.asStateFlow()

    /** Replaced in tests, which have no account. */
    internal var transcribe: suspend (SavedRecording) -> WrittenDown = { r ->
        ElevenTranscriber.transcribe(VoiceCenter.get(context).keyFor(ElevenSpeech) ?: throw Told("Link ElevenLabs first."), shelf.sound(r.id), r.recording.resumed.map { it.at })
    }
    internal var transcribeAgain: suspend (SavedRecording, Int?) -> WrittenDown = { r, people ->
        ElevenTranscriber.transcribe(VoiceCenter.get(context).keyFor(ElevenSpeech) ?: throw Told("Link ElevenLabs first."), shelf.sound(r.id), r.recording.resumed.map { it.at }.plus(r.cutsByHand()).sorted(), askAgain(people))
    }
    internal var canTranscribe: () -> Boolean = { VoiceCenter.get(context).keyFor(ElevenSpeech) != null }

    init { scope.launch(Dispatchers.IO) { runCatching { shelf.rescue() }; reload() } }

    /** Once the app is up: one that the phone went off in, or that was closed with the app. */
    fun recover() {
        scope.launch(Dispatchers.IO) {
            collect()
            // Voices nobody used for a year go now, not only when somebody looks at them.
            dropGuesses()
        }
    }

    /** Explained once; the permissions themselves can be taken away again any time. */
    val ready: Boolean get() = prefs.getBoolean("explained", false) && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun explained() = prefs.edit().putBoolean("explained", true).apply()

    /** With this phone. Only from a screen the person is looking at, or Android gives no microphone. */
    fun start() {
        if (!offered) return
        if (core.now.value != null) return
        if (core.inCall) return core.say(NO_CALLS)
        core.say(null)
        // Nobody should hear an answer read out in the middle of a meeting.
        OpenComsApp.instance.hub.tts.stop()
        try {
            ContextCompat.startForegroundService(context, Intent(context, PhoneRecorderService::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "can't start", e)
            core.say(RecorderCore.MIC_BUSY)
        }
    }

    private val collecting = Any()

    /** Moves what this phone recorded to the others. */
    internal fun collect() {
        synchronized(collecting) {
            val before = core.problem.value
            val new = core.finished()
            // Found just now: the phone went off, or Android closed the app.
            if (before == null && core.problem.value == RecorderCore.ENDED_EARLY) endedEarly(context, RecorderCore.ENDED_EARLY)
            if (new.isEmpty()) return
            new.forEach { r ->
                runCatching {
                    shelf.keep(r, core.files.sound(r.id))
                    core.files.delete(r.id)
                }.onFailure { Log.w(TAG, "recording not moved", it) }
            }
        }
        arrived()
    }

    @Synchronized
    internal fun reload() { _all.value = shelf.all() }

    fun turn(on: Boolean) {
        if (on && !offered) return
        prefs.edit().putBoolean("on", on).apply()
        _on.value = on
        tellWatches()
    }

    fun turnPlaces(on: Boolean) {
        prefs.edit().putBoolean("places", on).apply()
        _places.value = on
        tellWatches()
    }

    fun setPlaces(on: Boolean, exact: Boolean) {
        prefs.edit().putBoolean("places_exact", exact).apply()
        _exactPlaces.value = exact
        turnPlaces(on)
    }

    private fun tellWatches() {
        scope.launch {
            try {
                val req = PutDataMapRequest.create(RecorderWire.PATH_ON)
                req.dataMap.putBoolean(RecorderWire.KEY, _on.value)
                req.dataMap.putBoolean(RecorderWire.PLACES, _places.value)
                req.dataMap.putBoolean(RecorderWire.EXACT, _exactPlaces.value)
                Wearable.getDataClient(context).putDataItem(req.asPutDataRequest().setUrgent()).await()
            } catch (e: Exception) {
                Log.w(TAG, "can't tell the watch", e)
            }
        }
    }

    /** While its screen is showing. */
    fun open() {
        scope.launch {
            try {
                val data = Wearable.getDataClient(context)
                data.addListener(this@RecorderCenter).await()
                val items = data.getDataItems(Uri.parse("wear://*${RecorderWire.PATH_NOW}")).await()
                try { items.forEach(::read) } finally { items.release() }
            } catch (e: Exception) {
                Log.w(TAG, "can't see whether the watch records", e)
            }
        }
        writeDown()
    }

    fun close() { Wearable.getDataClient(context).removeListener(this) }

    override fun onDataChanged(events: DataEventBuffer) {
        events.filter { it.type == DataEvent.TYPE_CHANGED }.forEach { read(it.dataItem) }
    }

    private fun read(item: DataItem) {
        if (item.uri.path != RecorderWire.PATH_NOW) return
        val watch = item.uri.host ?: return
        val json = DataMapItem.fromDataItem(item).dataMap.getString(RecorderWire.KEY) ?: return
        val now = runCatching { Protocol.json.decodeFromString(RecorderNow.serializer(), json) }.getOrNull() ?: return
        _onWatch.update { it + (watch to now.waiting) }
        _running.update { m -> now.now?.let { m + (watch to it) } ?: (m - watch) }
    }

    /** One of [RecorderWire]'s words, to the recorder that's running: this phone (null) or a watch, which answers by changing [running]. */
    fun tell(watch: String?, what: String) {
        if (watch == null) {
            when (what) {
                RecorderWire.MARK -> core.mark("phone")
                RecorderWire.PAUSE -> core.pause(true)
                RecorderWire.RESUME -> core.pause(false)
                RecorderWire.STOP -> context.startService(Intent(context, PhoneRecorderService::class.java).setAction(what))
            }
            return
        }
        scope.launch {
            try {
                Wearable.getMessageClient(context).sendMessage(watch, RecorderWire.PATH_DO, what.encodeToByteArray()).await()
            } catch (e: Exception) {
                Log.w(TAG, "can't reach the watch", e)
            }
        }
    }

    internal fun arrived() {
        reload()
        TranscribeJob.schedule(context)
        writeDown()
    }

    fun again(id: String) {
        change(id) { it.copy(problem = null) }
        writeDown()
    }

    /** Says who a speaker is. Null or empty takes it back. */
    fun name(id: String, speaker: Int, name: String?) = change(id) { it.named(speaker, name) }

    /** Null or empty: by who is in it, or by its date. */
    fun title(id: String, title: String?) = change(id) { it.copy(title = title?.trim()?.ifEmpty { null }) }

    /** Says that a line belongs to another speaker, maybe a new one. */
    fun correct(id: String, line: Int, speaker: Int) = change(id) { it.moved(setOf(line), speaker) }

    /** Lines that somebody else said than the others of that speaker. */
    fun split(id: String, lines: Set<Int>, name: String?) = change(id) { it.split(lines, name) }

    fun reword(id: String, line: Int, was: String, text: String) = change(id) { it.reworded(line, was, text) }

    fun star(id: String, line: Int) = change(id) { it.starred(line) }

    fun unstar(id: String, mark: Long) = change(id) { it.without(mark) }

    /** Names given before, the latest recording's first. */
    fun people(): List<String> = _all.value.flatMap { it.names.values }.distinct()

    private val _saving = MutableStateFlow<String?>(null)
    /** How saving everything to a file goes. */
    val saving: StateFlow<String?> = _saving.asStateFlow()

    fun loadAll(from: Uri) {
        scope.launch(Dispatchers.IO) {
            _saving.value = "Loading…"
            _saving.value = try {
                when (val n = readAllFrom(shelf, context.contentResolver.openInputStream(from) ?: throw IOException("no file"))) {
                    0 -> "Nothing new in that file"
                    1 -> "1 recording is back"
                    else -> "$n recordings are back"
                }
            } catch (e: Exception) {
                Log.w(TAG, "not loaded", e)
                "Couldn't load all of that file."
            }
            arrived()
        }
    }

    fun saveAll(to: Uri) {
        scope.launch(Dispatchers.IO) {
            _saving.value = "Saving…"
            _saving.value = try {
                when (val n = writeAllTo(shelf, _all.value, context.contentResolver.openOutputStream(to) ?: throw IOException("no file"))) {
                    0 -> "Saved"
                    1 -> "Saved. 1 recording has no sound anymore, only its text."
                    else -> "Saved. $n recordings have no sound anymore, only their text."
                }
            } catch (e: Exception) {
                Log.w(TAG, "not saved", e)
                "Couldn't save. Is there enough space?"
            }
        }
    }

    @Synchronized
    fun delete(id: String) {
        shelf.delete(id)
        sharedDir(context).deleteRecursively()
        _all.update { l -> l.filter { it.id != id } }
    }

    @Synchronized
    private fun change(id: String, f: (SavedRecording) -> SavedRecording) {
        // From the disk, which is never behind. Not there = deleted while it was being written down.
        val old = shelf.page(id) ?: return
        val new = f(old)
        shelf.save(new)
        _all.update { l -> l.map { if (it.id == id) new else it } }
    }

    // ------------------------------------------------ once more, in another way

    /** Replaced in tests, which have no keystore. */
    internal var book = VoiceBook(File(context.filesDir, "voices"), Secrets::wrap, Secrets::unwrap)
    private val model = VoiceModel(File(context.filesDir, "voice-model.onnx"))

    private val _working = MutableStateFlow<Working?>(null)
    internal val working: StateFlow<Working?> = _working.asStateFlow()

    /** One at a time, also with writing down: each reads the text that another may be replacing. */
    private fun work(id: String, what: String, f: suspend (SavedRecording) -> Unit) {
        if (_working.value?.failed == false) return
        _working.value = Working(id, what)
        scope.launch(Dispatchers.IO) {
            _working.value = try {
                busy.withLock { _all.value.firstOrNull { it.id == id }?.let { f(it) } }
                null
            } catch (e: CancellationException) {
                _working.value = null
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "not analyzed", e)
                Working(id, inWords(e) ?: "That didn't work.", failed = true)
            }
        }
    }

    private fun sound(id: String): ((ShortArray) -> Unit) -> Unit = { onPcm -> decodeSound(shelf.sound(id), onPcm) }

    fun measureTone(id: String) = work(id, "Listening…") { r ->
        val lines = r.lines.orEmpty()
        val meters = lines.map { ToneMeter() }
        eachLine(lines, sound(id)) { i, pcm, a, b -> meters[i].hear(pcm, a, b) }
        val heard = meters.mapIndexedNotNull { i, m -> m.result()?.let { i to it } }.toMap()
        // Where Android evened out the loudness, it says nothing any more.
        val level = "automatic gain" !in r.recording.source?.effects.orEmpty()
        val tones = Tones.of(lines, heard, level)
        if (tones.isEmpty()) throw Told("There's too little talk to compare.")
        change(id) { it.copy(tones = tones) }
    }

    private fun printsOf(r: SavedRecording, speakers: List<Int>): Map<Int, FloatArray> {
        model.get { p -> _working.value = Working(r.id, "Getting the voice model, ${(p * 100).toInt()}%") }
        _working.value = Working(r.id, "Listening…")
        val voices = voicesOf(r.lines.orEmpty(), speakers, sound(r.id))
        return speakers.zip(model.prints(speakers.map { voices.getValue(it) })).mapNotNull { (who, p) -> p?.let { who to it } }.toMap()
    }

    /** Null is all of them. What a deleted voice was recognized as goes with it; a name the person gave stays. */
    fun forgetVoice(name: String?) {
        book.forget(name)
        scope.launch(Dispatchers.IO) { dropGuesses() }
    }

    private fun dropGuesses() {
        val saved = book.all().map { it.name }.toSet()
        shelf.all().filter { r -> r.voices.values.any { it !in saved } }.forEach { r ->
            change(r.id) { it.copy(voices = it.voices.filterValues { v -> v in saved }) }
        }
    }

    /** Only after its owner agreed. */
    fun rememberVoice(id: String, speaker: Int) = work(id, "Listening…") { r ->
        val name = r.known(speaker) ?: return@work
        book.remember(name, printsOf(r, listOf(speaker))[speaker] ?: throw Told("$name says too little here. Try a longer recording."))
    }

    /** Only after everyone in it agreed. */
    fun checkVoices(id: String) = work(id, "Listening…") { r ->
        val found = printsOf(r, r.speakers).mapNotNull { (who, p) -> book.who(p)?.let { who to it } }.toMap()
        change(id) { it.copy(voices = found) }
        if (found.isEmpty()) throw Told("None of your saved voices is in it.")
    }

    /** Costs as much as the first time. The old text stays. [people] is how many talk, if the person said so. */
    internal fun writeAgain(id: String, people: Int? = null) = work(id, "Writing it down again…") { r ->
        val t = transcribeAgain(r, people)
        if (!shelf.has(id)) return@work
        shelf.old(id).add(_all.value.first { it.id == id }, shelf.words(id))
        t.raw?.let { shelf.words(id).writeWhole(it) }
        change(id) { it.rewritten(t) }
    }

    /** Goes round through all texts there are. With two, doing it twice changes nothing. */
    fun goBack(id: String) = work(id, "One moment…") { r ->
        val old = shelf.old(id)
        val page = old.all().firstOrNull() ?: return@work
        val (before, words) = old.read(page)
        old.add(r, shelf.words(id))
        old.remove(page)
        if (words != null) shelf.words(id).writeWhole(words) else shelf.words(id).delete()
        change(id) { it.backTo(before) }
    }

    /** What it was before can only be a failure that has been read. */
    fun seen() = _working.update { w -> w?.takeIf { !it.failed } }

    fun writeDown() { scope.launch(Dispatchers.IO) { writeAll() } }

    private val busy = Mutex()

    /**
     * Writes down everything that isn't yet. True if all is done, false if there was no connection. Any other
     * failure waits for the person: each try costs them money at the speech service.
     */
    internal suspend fun writeAll(): Boolean = busy.withLock {
        while (true) {
            val waits = _all.value.lastOrNull { it.lines == null && it.problem == null } ?: return true
            if (!canTranscribe()) return true
            // The list can be a moment old, and writing down twice costs twice.
            val next = shelf.page(waits.id)?.takeIf { it.lines == null && it.problem == null }
            if (next == null) {
                reload()
                continue
            }
            _writing.value = next.id
            try {
                val t = transcribe(next)
                if (t.raw != null && shelf.has(next.id)) shelf.words(next.id).writeText(t.raw)
                change(next.id) { it.copy(lines = t.lines, guesses = t.guesses, by = t.by) }
            } catch (e: UnknownHostException) {
                return false
            } catch (e: ConnectException) {
                return false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Also an answer that makes no sense. Whatever it is, it must not close the app and cost money again next time.
                Log.w(TAG, "not written down", e)
                change(next.id) { it.copy(problem = inWords(e) ?: "ElevenLabs gave an answer that OpenComs can't read.") }
            } finally {
                _writing.value = null
            }
        }
        @Suppress("UNREACHABLE_CODE") // the loop only ends by returning
        true
    }

    companion object {
        internal const val TAG = "OpenComsRecorder"
    }
}

/** Takes recordings from the watch. */
class RecordingChannelService : WearableListenerService() {
    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (channel.path != RecorderWire.PATH_AUDIO) return
        val recorder = OpenComsApp.instance.hub.recorder
        val client = Wearable.getChannelClient(applicationContext)
        // Stays in here until it's done: Android may freeze the app once no service of it is at work.
        runBlocking(Dispatchers.IO) {
            try {
                val input = client.getInputStream(channel).await()
                val output = client.getOutputStream(channel).await()
                input.use { i -> output.use { o -> AudioLane.watched(i, o, close = { client.close(channel) }, work = recorder.shelf::receive) } }
                recorder.arrived()
            } catch (e: Exception) {
                // The watch still has it, and goes on from here the next time.
                Log.w(RecorderCenter.TAG, "recording not whole yet: ${e.message}")
            }
        }
    }
}

/** Keeps the app running while a recording is written down, and waits for a connection when there is none. */
class TranscribeJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val recorder = OpenComsApp.instance.hub.recorder
        scope.launch {
            recorder.reload()
            jobFinished(params, !recorder.writeAll())
        }
        return true
    }

    /** Out of time. What's running goes on for as long as the app does; opening the recordings picks up the rest. */
    override fun onStopJob(params: JobParameters): Boolean = false

    companion object {
        private const val ID = 41
        private val scope = CoroutineScope(Dispatchers.IO)

        fun schedule(context: Context) {
            val job = JobInfo.Builder(ID, ComponentName(context, TranscribeJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build()
            runCatching { context.getSystemService(JobScheduler::class.java).schedule(job) }.onFailure { Log.w(RecorderCenter.TAG, "can't plan", it) }
        }
    }
}
