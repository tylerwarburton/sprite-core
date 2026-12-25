package dev.opencoms.phone

import android.util.AtomicFile
import android.util.Log
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Ulid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** REPLY: a quick answer. TASK_DONE: an answer that took a while. NOTE: the AI wrote first. QUESTION: it wants to know something. */
enum class InboxKind { REPLY, TASK_DONE, NOTE, QUESTION }

/** One message from an AI. [contactId] is the id [Hub.contacts] uses. */
data class InboxItem(
    val id: String,
    val contactId: String,
    val text: String,
    val summary: String,
    val ts: Long,
    val read: Boolean,
    val kind: InboxKind = InboxKind.REPLY,
    /** The person wasn't looking when it came. */
    val missed: Boolean = false,
    /** why it couldn't wait */
    val urgent: String? = null,
) {
    /** A quick answer the person watched arrive is part of a chat, not mail. */
    val isMail: Boolean get() = missed || kind != InboxKind.REPLY
}

/**
 * Everything said, kept on the phone so that closing the app loses nothing.
 * The chat shows [chats]; the inbox and the widgets show [items].
 */
class Inbox(private val file: File, private val scope: CoroutineScope) {
    /** Read by older and newer versions of the app: only add fields, with a default. */
    @Serializable
    private data class Saved(val items: List<ChatItem> = emptyList(), val unread: Set<String> = emptySet())

    /** Old messages that made room for new ones, so what belongs to them can go too. */
    var onDropped: (List<ChatItem>) -> Unit = {}

    private val start = load()

    private val _chats = MutableStateFlow(start.items)
    /** Oldest first, what the person said included. */
    val chats: StateFlow<List<ChatItem>> = _chats.asStateFlow()

    private val _unread = MutableStateFlow(start.unread)
    /** ids of messages the person hasn't seen */
    val unread: StateFlow<Set<String>> = _unread.asStateFlow()

    /** Messages from AIs, newest first. */
    val items: StateFlow<List<InboxItem>> = combine(_chats, _unread) { chats, unread -> listed(chats, unread) }
        .stateIn(scope, SharingStarted.Eagerly, listed(start.items, start.unread))

    /** Puts [item] in and saves it. False if it was already here: the relay repeats what it isn't sure arrived. */
    fun add(item: ChatItem, unread: Boolean = false): Boolean {
        var new = false
        var dropped = emptyList<ChatItem>()
        _chats.update { list ->
            new = list.none { it.id == item.id }
            val next = if (new) trimmed(list + item.copy(missed = unread)) else list
            dropped = if (new && next.size <= list.size) list - next.toSet() else emptyList()
            next
        }
        if (!new) return false
        if (unread) _unread.update { it + item.id }
        // An AI's message is saved before the relay hears that we have it, because the relay then forgets it.
        if (item.fromUser) scope.launch(Dispatchers.IO) { save() } else save()
        if (dropped.isNotEmpty()) onDropped(dropped)
        return true
    }

    /** Shows a reply that is still being written. Never saved, and not in [items]. */
    fun showPart(item: ChatItem) = _chats.update { list ->
        if (list.any { it.id == item.id }) list.map { if (it.id == item.id) item else it } else trimmed(list + item)
    }

    fun dropPart(id: String) = _chats.update { list -> list.filterNot { it.id == id } }

    fun markRead(contactId: String) {
        val seen = _chats.value.filter { it.agent == contactId }.mapTo(HashSet()) { it.id }
        if (_unread.value.none { it in seen }) return
        _unread.update { it - seen }
        scope.launch(Dispatchers.IO) { save() }
    }

    /** Only this message, when it is opened from the inbox. True if its agent has no other new ones. */
    fun markItemRead(id: String): Boolean {
        val agent = _chats.value.firstOrNull { it.id == id }?.agent ?: return false
        if (id in _unread.value) {
            _unread.update { it - id }
            scope.launch(Dispatchers.IO) { save() }
        }
        return _chats.value.none { it.agent == agent && it.id in _unread.value }
    }

    fun markAllRead() {
        if (_unread.value.isEmpty()) return
        _unread.value = emptySet()
        scope.launch(Dispatchers.IO) { save() }
    }

    fun delete(id: String) {
        val old = _chats.value.filter { it.id == id }
        if (old.isEmpty()) return
        _chats.update { list -> list.filterNot { it.id == id } }
        _unread.update { it - id }
        scope.launch(Dispatchers.IO) { save() }
        onDropped(old)
    }

    /** The person answered the question in message [id]. */
    fun answered(id: String, answer: String) {
        _chats.update { list -> list.map { if (it.id == id) it.copy(answer = answer) else it } }
        scope.launch(Dispatchers.IO) { save() }
    }

    /** Forgets every message, on disk too. */
    fun deleteAll() {
        val old = _chats.value
        _chats.update { list -> list - old.toSet() }
        _unread.value = emptySet()
        save()
        File(file.path + UNREADABLE).delete()
        onDropped(old)
    }

    private fun load(): Saved = try {
        if (file.exists()) json.decodeFromString(Saved.serializer(), AtomicFile(file).readFully().decodeToString()) else Saved()
    } catch (e: Exception) {
        Log.w(TAG, "saved messages can't be read, starting empty", e)
        // Keep them: a later version may be able to.
        runCatching { file.copyTo(File(file.path + UNREADABLE), overwrite = true) }
        Saved()
    }

    @Synchronized
    private fun save() {
        val out = AtomicFile(file)
        val items = _chats.value.filterNot { it.isPart }
        val ids = items.mapTo(HashSet()) { it.id }
        val bytes = json.encodeToString(Saved.serializer(), Saved(items, _unread.value.filterTo(HashSet()) { it in ids })).encodeToByteArray()
        val stream = try {
            file.parentFile?.mkdirs()
            out.startWrite()
        } catch (e: Exception) {
            Log.w(TAG, "can't save messages", e)
            return
        }
        try {
            stream.write(bytes)
            out.finishWrite(stream)
        } catch (e: Exception) {
            Log.w(TAG, "can't save messages", e)
            out.failWrite(stream)
        }
    }

    companion object {
        private const val TAG = "OpenComsInbox"
        private const val UNREADABLE = ".unreadable"
        /** A kind this version doesn't know becomes the default instead of losing the whole file. */
        private val json = Json(Protocol.json) { coerceInputValues = true }

        /** per AI, so that a busy one can't push out another's messages */
        const val KEEP = 200
        /** An answer that took longer than this was a task: the person has likely moved on. */
        const val TASK_MS = 60_000L

        private fun trimmed(list: List<ChatItem>): List<ChatItem> {
            val agent = list.last().agent
            val extra = list.count { it.agent == agent } - KEEP
            if (extra <= 0) return list
            var dropped = 0
            return list.filterNot { it.agent == agent && dropped < extra && ++dropped > 0 }
        }

        private fun listed(chats: List<ChatItem>, unread: Set<String>) =
            chats.filter { !it.fromUser && !it.isPart }
                .map { InboxItem(it.id, it.agent, it.text, it.reply?.summary?.ifBlank { null } ?: it.text, it.ts, it.id !in unread, it.kind, it.missed, it.reply?.urgent) }
                .asReversed()

        /** What an AI's message is, from the message it answers, whose id says when it was sent. */
        fun kindOf(replyTo: String?, now: Long = System.currentTimeMillis()): InboxKind {
            if (replyTo == null) return InboxKind.NOTE
            val asked = Ulid.time(replyTo) ?: return InboxKind.REPLY
            return if (now - asked > TASK_MS) InboxKind.TASK_DONE else InboxKind.REPLY
        }
    }
}
