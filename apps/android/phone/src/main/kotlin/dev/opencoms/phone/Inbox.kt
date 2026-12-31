package dev.opencoms.phone

import android.util.AtomicFile
import dev.opencoms.ui.Log
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.MsgReadBody
import dev.opencoms.protocol.Problems
import dev.opencoms.protocol.Protocol
import dev.opencoms.protocol.Ulid
import dev.opencoms.protocol.hushed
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
    /** where it wrote from, when not from the computer */
    val via: String? = null,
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
    private data class Saved(val items: List<ChatItem> = emptyList(), val unread: Set<String> = emptySet(), val read: List<String> = emptyList())

    /** Old messages that made room for new ones, so what belongs to them can go too. */
    var onDropped: (List<ChatItem>) -> Unit = {}

    /** The person has read these, so they needn't wait on a watch either. */
    var onRead: (List<String>) -> Unit = {}

    private val start = load()

    private val _chats = MutableStateFlow(start.items)
    /** Oldest first, what the person said included. */
    val chats: StateFlow<List<ChatItem>> = _chats.asStateFlow()

    private val _unread = MutableStateFlow(start.unread)
    /** ids of messages the person hasn't seen */
    val unread: StateFlow<Set<String>> = _unread.asStateFlow()

    /** What the person read last, newest last, for a watch that was out of reach. */
    @Volatile var lastRead: List<String> = start.read
        private set

    /** Also for messages that were never new here: a quick answer to the watch may still wait there. */
    private fun read(ids: List<String>) {
        val before = _unread.value
        _unread.update { it - ids.toSet() }
        if (tell(ids) || _unread.value != before) scope.launch(Dispatchers.IO) { save() }
    }

    /** False if the watches were told before. */
    private fun tell(ids: List<String>): Boolean {
        val new = synchronized(this) {
            (ids - lastRead.toSet()).takeLast(MsgReadBody.MOST).also { lastRead = (lastRead + it).takeLast(MsgReadBody.MOST) }
        }
        if (new.isNotEmpty()) onRead(new)
        return new.isNotEmpty()
    }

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
        val all = _chats.value.filter { it.agent == contactId && !it.fromUser && !it.isPart }.map { it.id }
        val new = _unread.value
        // Older ones left the watch long ago.
        read(all.dropLast(ON_WATCH).filter { it in new } + all.takeLast(ON_WATCH))
    }

    /** Only this message, when it is opened from the inbox. True if its agent has no other new ones. */
    fun markItemRead(id: String): Boolean {
        val agent = _chats.value.firstOrNull { it.id == id }?.agent ?: return false
        read(listOf(id))
        return _chats.value.none { it.agent == agent && it.id in _unread.value }
    }

    fun markAllRead() = read(_chats.value.map { it.id }.filter(_unread.value::contains))

    /** Read on a watch. Returns the agents that have nothing new left. */
    fun readOnWatch(ids: List<String>): Set<String> {
        val known = _chats.value.filter { it.id in ids && !it.fromUser }
        read(known.map { it.id })
        val new = _unread.value
        return known.mapTo(HashSet()) { it.agent } - _chats.value.filter { it.id in new }.map { it.agent }.toSet()
    }

    fun delete(id: String) {
        val old = _chats.value.filter { it.id == id }
        if (old.isEmpty()) return
        _chats.update { list ->
            // The line where a new chat begins stays, below what is before it.
            val line = list.firstOrNull { it.id == id }?.newChat
            val above = if (line == null) null else list.take(list.indexOfFirst { it.id == id }).lastOrNull { it.agent == old.first().agent && !it.isPart }?.id
            list.filterNot { it.id == id }.map { if (it.id == above) it.copy(newChat = line) else it }
        }
        _unread.update { it - id }
        tell(old.filterNot { it.fromUser }.map { it.id })
        scope.launch(Dispatchers.IO) { save() }
        onDropped(old)
    }

    /** The person answered the question in message [id]. */
    fun answered(id: String, answer: String) {
        _chats.update { list -> list.map { if (it.id == id) it.copy(answer = answer) else it } }
        scope.launch(Dispatchers.IO) { save() }
    }

    /** What this agent hears from now on is a new chat, [chat]. Everything before it stays to read. */
    fun startOver(agent: String, chat: String) {
        _chats.update { list ->
            val last = list.lastOrNull { it.agent == agent && !it.isPart }?.id
            if (list.any { it.newChat == chat }) list else list.map { if (it.id == last) it.copy(newChat = chat) else it }
        }
        save()
    }

    /** Forgets every message, on disk too. */
    fun deleteAll() {
        val old = _chats.value
        _chats.update { list -> list - old.toSet() }
        _unread.value = emptySet()
        tell(old.filterNot { it.fromUser || it.isPart }.map { it.id })
        save()
        File(file.path + UNREADABLE).delete()
        onDropped(old)
    }

    private fun load(): Saved = try {
        if (file.exists()) json.decodeFromString(Saved.serializer(), AtomicFile(file).readFully().decodeToString()).let { s -> s.copy(items = s.items.map(::hushed)) } else Saved()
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
        val bytes = json.encodeToString(Saved.serializer(), Saved(items, _unread.value.filterTo(HashSet()) { it in ids }, lastRead)).encodeToByteArray()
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
        /** This many messages can wait on a watch. */
        private const val ON_WATCH = 50
        /** An answer that took longer than this was a task: the person has likely moved on. */
        const val TASK_MS = 60_000L

        /** Errors from before they had a card of their own: some were to be read aloud, others stood there as if the agent had said them. */
        internal fun hushed(item: ChatItem): ChatItem {
            val reply = item.reply?.takeIf { !item.fromUser && it.problem == null } ?: return item
            if (item.problem != null) return item.copy(reply = reply.hushed())
            val vendor = item.agent.removePrefix(Hub.PC)
            val raw = Problems.disguised(vendor, item.text) ?: return item
            val card = Problems.of(vendor, Brands.of(vendor).name, raw).reply(reply.replyTo)
            return item.copy(text = card.text, reply = card, problem = Problems.tidy(raw))
        }

        private fun trimmed(list: List<ChatItem>): List<ChatItem> {
            val agent = list.last().agent
            val extra = list.count { it.agent == agent } - KEEP
            if (extra <= 0) return list
            var dropped = 0
            return list.filterNot { it.agent == agent && dropped < extra && ++dropped > 0 }
        }

        private fun listed(chats: List<ChatItem>, unread: Set<String>) =
            chats.filter { !it.fromUser && !it.isPart }
                .map { InboxItem(it.id, it.agent, it.text, it.reply?.summary?.ifBlank { null } ?: it.text, it.ts, it.id !in unread, it.kind, it.missed, it.reply?.urgent, it.via) }
                .asReversed()

        /** What an AI's message is, from the message it answers, whose id says when it was sent. */
        fun kindOf(replyTo: String?, now: Long = System.currentTimeMillis()): InboxKind {
            if (replyTo == null) return InboxKind.NOTE
            val asked = Ulid.time(replyTo) ?: return InboxKind.REPLY
            return if (now - asked > TASK_MS) InboxKind.TASK_DONE else InboxKind.REPLY
        }
    }
}
