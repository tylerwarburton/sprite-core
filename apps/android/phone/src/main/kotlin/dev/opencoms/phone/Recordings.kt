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
import android.util.Log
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
import dev.opencoms.protocol.clock
import dev.opencoms.ui.RecorderCore
import dev.opencoms.ui.RecordingFiles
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

/** One stretch by one speaker. [speaker] counts from 1, null when only one person talks. */
@Serializable
data class TranscriptLine(val at: Long, val text: String, val speaker: Int? = null, val end: Long? = null) {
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
) {
    val id: String get() = recording.id

    /** Lines with a highlight. People press just after they heard it, so the line said a moment earlier counts. */
    val highlighted: Set<Int> get() {
        val all = lines.orEmpty()
        return recording.marks.mapNotNull { m -> all.indexOfLast { it.at <= m - LATE_MS }.coerceAtLeast(0).takeIf { all.isNotEmpty() } }.toSet()
    }

    val speakers: List<Int> get() = lines.orEmpty().map { it.who }.distinct().sorted()

    /** Who that is, as far as the person said. */
    fun known(speaker: Int): String? = if (speaker in me) ME else names[speaker]

    fun label(speaker: Int): String = known(speaker) ?: guesses[speaker]?.let { "$it?" } ?: "Speaker $speaker"

    /** What Share hands to another app. [time] writes the clock time of a moment. */
    fun asText(title: String, time: (Long) -> String): String = buildString {
        append(title).append('\n')
        val stars = highlighted
        if (lines == null) recording.marks.forEach { append("★ ").append(clock(it)).append(" · ").append(time(recording.timeOf(it))).append('\n') }
        lines.orEmpty().forEachIndexed { i, l ->
            append('\n').append(if (i in stars) "★ " else "").append('[').append(clock(l.at)).append(" · ").append(time(recording.timeOf(l.at))).append("] ")
            if (l.speaker != null || known(l.who) != null) append(label(l.who)).append(": ")
            append(l.text)
        }
    }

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
    fun words(id: String) = File(dir, "$id.words")
    fun facts(id: String) = File(dir, "$id.facts")

    /** Newest first. */
    fun all(): List<SavedRecording> = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
        .mapNotNull { f -> runCatching { Protocol.json.decodeFromString(SavedRecording.serializer(), f.readText()) }.getOrNull() }
        .sortedByDescending { it.recording.startedAt }

    /** Written aside first, so being closed in the middle can't lose a transcript. */
    fun save(r: SavedRecording) {
        dir.mkdirs()
        val tmp = File(dir, "${r.id}.tmp")
        tmp.writeText(Protocol.json.encodeToString(SavedRecording.serializer(), r))
        if (!tmp.renameTo(meta(r.id))) throw IOException("can't save the recording")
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

    /** Back from a file. Its page comes last, so one that broke off in the middle isn't there at all. */
    fun load(r: SavedRecording, words: String?, facts: String, sound: java.io.InputStream?) {
        dir.mkdirs()
        if (sound != null) sound(r.id).outputStream().use { sound.copyTo(it) }
        words?.let { words(r.id).writeText(it) }
        facts(r.id).writeText(facts)
        save(r)
    }

    fun delete(id: String) {
        sound(id).delete()
        words(id).delete()
        facts(id).delete()
        meta(id).delete()
    }

    fun receive(input: java.io.InputStream, output: java.io.OutputStream) = AudioLane.receive(dir, input, output, ::keep)
}

/** The recorder on phone and watch: its switch, a running recording on either, and everything recorded. */
class RecorderCenter(private val context: Context, private val scope: CoroutineScope) : DataClient.OnDataChangedListener {
    private val prefs = context.getSharedPreferences("opencoms_recorder", Context.MODE_PRIVATE)
    internal val shelf = RecordingShelf(File(context.filesDir, "recordings"))

    private val _on = MutableStateFlow(prefs.getBoolean("on", false))
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private val _all = MutableStateFlow<List<SavedRecording>>(emptyList())
    val all: StateFlow<List<SavedRecording>> = _all.asStateFlow()

    private val _places = MutableStateFlow(prefs.getBoolean("places", false))
    /** Whether phone and watch note where they record. */
    val places: StateFlow<Boolean> = _places.asStateFlow()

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
    internal var transcribe: suspend (File) -> WrittenDown = { f ->
        ElevenTranscriber.transcribe(VoiceCenter.get(context).keyFor(ElevenSpeech) ?: throw IOException("Link ElevenLabs first."), f)
    }
    internal var canTranscribe: () -> Boolean = { VoiceCenter.get(context).keyFor(ElevenSpeech) != null }

    init { scope.launch(Dispatchers.IO) { reload() } }

    /** Once the app is up: one that the phone went off in, or that was closed with the app. */
    fun recover() { scope.launch(Dispatchers.IO) { collect() } }

    /** Explained once; the permissions themselves can be taken away again any time. */
    val ready: Boolean get() = prefs.getBoolean("explained", false) && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    fun explained() = prefs.edit().putBoolean("explained", true).apply()

    /** With this phone. Only from a screen the person is looking at, or Android gives no microphone. */
    fun start() {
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

    /** Moves what this phone recorded to the others. */
    internal fun collect() {
        val new = core.finished()
        if (new.isEmpty()) return
        new.forEach { r ->
            runCatching {
                shelf.keep(r, core.files.sound(r.id))
                core.files.delete(r.id)
            }.onFailure { Log.w(TAG, "recording not moved", it) }
        }
        arrived()
    }

    internal fun reload() { _all.value = shelf.all() }

    fun turn(on: Boolean) {
        prefs.edit().putBoolean("on", on).apply()
        _on.value = on
        tellWatches()
    }

    fun turnPlaces(on: Boolean) {
        prefs.edit().putBoolean("places", on).apply()
        _places.value = on
        tellWatches()
    }

    private fun tellWatches() {
        scope.launch {
            try {
                val req = PutDataMapRequest.create(RecorderWire.PATH_ON)
                req.dataMap.putBoolean(RecorderWire.KEY, _on.value)
                req.dataMap.putBoolean(RecorderWire.PLACES, _places.value)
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
    fun name(id: String, speaker: Int, name: String?) = change(id) { r ->
        val n = name?.trim().orEmpty()
        val mine = n.equals(ME, ignoreCase = true)
        r.copy(me = if (mine) r.me + speaker else r.me - speaker, names = if (mine || n.isEmpty()) r.names - speaker else r.names + (speaker to n), guesses = if (n.isEmpty()) r.guesses - speaker else r.guesses)
    }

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

    fun delete(id: String) {
        shelf.delete(id)
        sharedDir(context).deleteRecursively()
        _all.update { l -> l.filter { it.id != id } }
    }

    @Synchronized
    private fun change(id: String, f: (SavedRecording) -> SavedRecording) {
        // Deleted while it was being written down.
        if (!shelf.has(id)) return
        val old = _all.value.firstOrNull { it.id == id } ?: return
        val new = f(old)
        shelf.save(new)
        _all.update { l -> l.map { if (it.id == id) new else it } }
    }

    fun writeDown() { scope.launch(Dispatchers.IO) { writeAll() } }

    private val busy = Mutex()

    /**
     * Writes down everything that isn't yet. True if all is done, false if there was no connection. Any other
     * failure waits for the person: each try costs them money at the speech service.
     */
    internal suspend fun writeAll(): Boolean = busy.withLock {
        while (true) {
            val next = _all.value.lastOrNull { it.lines == null && it.problem == null } ?: return true
            if (!canTranscribe()) return true
            _writing.value = next.id
            try {
                val t = transcribe(shelf.sound(next.id))
                if (t.raw != null && shelf.has(next.id)) shelf.words(next.id).writeText(t.raw)
                change(next.id) { it.copy(lines = t.lines, guesses = t.guesses, by = t.by) }
            } catch (e: UnknownHostException) {
                return false
            } catch (e: ConnectException) {
                return false
            } catch (e: IOException) {
                Log.w(TAG, "not written down: ${e.message}")
                change(next.id) { it.copy(problem = e.message ?: "That didn't work.") }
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
                input.use { i -> output.use { o -> recorder.shelf.receive(i, o) } }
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
