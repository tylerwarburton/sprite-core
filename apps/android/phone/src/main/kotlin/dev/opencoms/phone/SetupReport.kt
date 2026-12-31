package dev.opencoms.phone

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.opencoms.protocol.AgentModes
import dev.opencoms.protocol.Alerts
import dev.opencoms.protocol.Brands
import dev.opencoms.protocol.ButtonChoices
import dev.opencoms.protocol.LogBook
import dev.opencoms.protocol.SignInInfo

/** One agent as this app is set up to reach it. */
internal data class AgentSetup(
    val id: String,
    val name: String,
    /** through what: the computer or a key on this phone */
    val way: String,
    val model: String? = null,
    /** picked by the person, but the computer doesn't list it any more */
    val modelGone: Boolean = false,
    val thinking: String? = null,
    val permission: String? = null,
    /** a rule on the computer keeps it from asking */
    val cantAsk: Boolean = false,
    val signIn: String? = null,
    val rings: Boolean = false,
    val voice: String = BUILT_IN,
    /** the service picked for its voice has no key any more */
    val voiceGone: String? = null,
    /** has the person's own words on how to answer. Never the words */
    val ownWords: Boolean = false,
    /** may answer with a page to fill in */
    val screens: Boolean = false,
    /** may do things on the phone and watch */
    val usesDevice: Boolean = false,
) {
    companion object {
        const val BUILT_IN = "phone's built-in voice"
    }
}

/**
 * How the app is set up, for someone who helps and can't see this phone. It goes along with the debug log ([DebugCenter]).
 * No keys, addresses, account names or messages: of a key only that there is one.
 */
internal data class SetupReport(
    val network: String = "",
    val backgroundData: Boolean = true,
    val batterySaver: Boolean = false,
    /** Android may put the app to sleep when it isn't open */
    val batteryLimited: Boolean = false,
    val notifications: Boolean = true,
    /** kinds of notifications the person switched off in Android's settings */
    val muted: List<String> = emptyList(),
    val microphone: Boolean = true,
    /** a call may fill the screen */
    val fullScreen: Boolean = true,
    val relayKind: String = "",
    val relay: RelayState = RelayState.UNPAIRED,
    val trouble: String? = null,
    val secure: Boolean = true,
    /** the relay can wake this phone */
    val push: Boolean = false,
    val reach: ComputerReach = ComputerReach.WAITING,
    /** false: this phone can chat, but not change anything on the computer */
    val control: Boolean = true,
    val computerVersion: String? = null,
    val computerUpdate: String? = null,
    val computerUpdateFailed: Boolean = false,
    val startsByItself: Boolean? = null,
    /** null: that computer can't be kept awake */
    val staysAwake: Boolean? = null,
    val otherChats: List<String> = emptyList(),
    /** every vendor the computer knows, with how it stands there */
    val vendors: List<Pair<String, String>> = emptyList(),
    val agents: List<AgentSetup> = emptyList(),
    /** a key on this phone that isn't used, because the plan on the computer comes first */
    val unusedKeys: List<String> = emptyList(),
    /** null: nobody, so the watch does it by itself */
    val listener: String? = null,
    /** the phone can turn speech into text by itself */
    val hearsAlone: Boolean = true,
    /** Android on this phone can read aloud by itself */
    val speaksAlone: Boolean = true,
    val voiceKeys: List<String> = emptyList(),
    val eleven: Boolean = false,
    val kokoro: Boolean = false,
    val voiceProblem: String? = null,
    val watchAlerts: String = Alerts.LOOK,
    val watches: List<Watch> = emptyList(),
    val phoneVersion: String = "",
    /** watch name to what its buttons do */
    val buttons: Map<String, String> = emptyMap(),
    val recorder: String = "off",
    val appUpdate: String? = null,
) {
    /** What is plainly wrong, each with what to do about it. Not everything unusual: someone may want it that way. */
    fun problems(): List<String> = buildList {
        val paired = relay != RelayState.UNPAIRED
        if (agents.isEmpty()) add("No agent is connected. Add one in the app.")
        if (relay == RelayState.OFFLINE) add("The phone has no connection to the relay${trouble?.let { " ($it)" }.orEmpty()}.")
        if (relay == RelayState.ONLINE && reach == ComputerReach.SILENT) add("The computer isn't answering. OpenComs may not be running there.")
        if (paired && reach == ComputerReach.OLD) add("OpenComs on the computer is too old. Update it there.")
        if (paired && !control) add("The phone can't change settings on the computer until it scans a new code there.")
        if (paired && !secure) add("Messages to the computer aren't encrypted. Pair again to change that.")
        if (computerUpdateFailed) add("The last update of the computer didn't work.")
        if (!backgroundData) add("Android keeps OpenComs offline while it's closed. Allow background data for it.")
        if (!notifications) add("Notifications are off, so messages and calls don't show.")
        for (m in muted) add("Notifications of the kind \"$m\" are off in Android's settings.")
        if (!microphone) add("The microphone isn't allowed on the phone.")
        if (!fullScreen && agents.any { it.rings }) add("Calls only show as a small pop-up. Allow full-screen notifications in Android's settings.")
        for (a in agents) {
            if (a.signIn == SignInInfo.ENDED) add("${a.name} is signed out on the computer. Sign in again.")
            if (a.signIn == SignInInfo.ENDING) add("${a.name}'s sign-in on the computer ends soon. Sign in again.")
            if (a.modelGone) add("${a.name}: the model ${a.model} isn't on the computer's list any more. Choose another one.")
            if (a.cantAsk && a.permission != AgentModes.FULL) add("${a.name}: a rule on the computer forbids it to ask, so it refuses what would need an OK.")
            a.voiceGone?.let { add("${a.name} is set to speak with $it, which isn't connected any more.") }
        }
        if (watches.isNotEmpty() && listener == null) add("No service turns speech into text, so the watch uses its own, which is weaker.")
        if (listener == null && !hearsAlone) add("This phone has no speech recognition of its own. Add a speech service in the app to talk to it.")
        if (!speaksAlone) add("Android's own voice doesn't work on this phone, so nothing is read aloud when a voice service fails. Look at text-to-speech in Android's settings.")
        voiceProblem?.let { add("Voice: $it") }
        for (w in watches) when (val v = w.version) {
            is WatchVersion.Is -> if (v.about.version != phoneVersion) add("${w.name} has version ${v.about.version}, the phone $phoneVersion. Update the older one.")
            WatchVersion.TooOld -> add("${w.name} has a very old version. Update it.")
            else -> if (w.link == WatchLink.NO_APP) add("${w.name} doesn't have the app.")
        }
    }

    fun lines(): List<String> = buildList {
        fun yes(b: Boolean) = if (b) "yes" else "no"
        add("network: $network, background data ${if (backgroundData) "allowed" else "blocked"}")
        add("battery: saver ${if (batterySaver) "on" else "off"}, OpenComs ${if (batteryLimited) "optimized" else "unrestricted"}")
        add("allowed: notifications ${yes(notifications)}, microphone ${yes(microphone)}, full-screen calls ${yes(fullScreen)}")
        if (relay == RelayState.UNPAIRED) add("computer: not paired")
        else {
            add("relay: $relayKind, $relay${trouble?.let { " ($it)" }.orEmpty()}, encrypted ${yes(secure)}, can wake the phone ${yes(push)}")
            add("computer: $reach, OpenComs ${computerVersion ?: "version unknown"}${computerUpdate?.let { ", update $it" }.orEmpty()}, phone may change settings ${yes(control)}" + startsByItself?.let { ", starts by itself ${yes(it)}" }.orEmpty() + staysAwake?.let { ", stays awake while plugged in ${yes(it)}" }.orEmpty())
            add("other chats that may message: ${otherChats.joinToString().ifEmpty { "none" }}")
            if (vendors.isNotEmpty()) add("on the computer: ${vendors.joinToString { (n, s) -> "$n $s" }}")
        }
        if (agents.isEmpty()) add("agents: none")
        for (a in agents) add(
            listOfNotNull(
                "agent ${a.name} (${a.id}): ${a.way}", a.model?.let { "model $it" }, a.thinking?.let { "thinking $it" }, a.permission?.let { "permission $it" },
                "voice ${a.voice}", "may ring ${yes(a.rings)}", "own instructions ${yes(a.ownWords)}", "screens ${yes(a.screens)}", "may use the device ${yes(a.usesDevice)}", a.signIn?.let { "sign-in $it" },
            ).joinToString(),
        )
        if (unusedKeys.isNotEmpty()) add("keys saved but not used, because the plan comes first: ${unusedKeys.joinToString()}")
        add("speech to text: ${listener ?: if (hearsAlone) "the phone's and the watch's own" else "the watch's own, none on the phone"}")
        add("voice: keys saved for ${voiceKeys.joinToString().ifEmpty { "none" }}, ElevenLabs ${if (eleven) "on" else "off"}, Kokoro ${if (kokoro) "downloaded" else "not downloaded"}, Android's own ${if (speaksAlone) "works" else "doesn't work"}, last problem ${voiceProblem ?: "none"}")
        add("new message on the watch: $watchAlerts")
        if (watches.isEmpty()) add("watch: none")
        for (w in watches) add("watch ${w.name}: ${watchLabel(w.link)}, OpenComs ${(w.version as? WatchVersion.Is)?.about?.version ?: "version unknown"}${buttons[w.name]?.let { ", buttons $it" }.orEmpty()}")
        add("recorder: $recorder")
        appUpdate?.let { add("app update: $it is ready") }
    }

    companion object {
        fun of(context: Context, hub: Hub): SetupReport {
            val voice = VoiceCenter.get(context)
            val setup = hub.computer.state.value
            val contacts = hub.contacts().filter { it.id != Hub.DEMO }
            val asked = hub.approvals.state.value
            val words = hub.wishes.words.value
            val keys = hub.connections.value
            val ready = voice.ready()
            val spoken = voice.settings.value
            val nm = context.getSystemService(NotificationManager::class.java)
            val power = context.getSystemService(PowerManager::class.java)
            val net = context.getSystemService(ConnectivityManager::class.java)
            fun agent(c: Hub.Contact): AgentSetup {
                val here = keys.firstOrNull { it.vendor == c.id }
                val id = c.id.removePrefix(Hub.PC)
                val there = hub.agents.value.firstOrNull { it.id == id }?.takeIf { c.id.startsWith(Hub.PC) }
                val models = hub.models.state.value?.agents?.firstOrNull { it.agent == id }?.takeIf { there != null }
                val mode = asked?.modes?.firstOrNull { it.agent == id }?.takeIf { there != null }
                val acts = asked?.tools?.firstOrNull { it.agent == id }?.takeIf { there != null }?.acts
                val ai = voice.aiFor(c.id)
                val service = voice.serviceFor(ai)
                val picked = spoken.choices[ai]
                return AgentSetup(
                    c.id, LogBook.scrub(c.name),
                    when {
                        here != null -> "with a key on this phone, key saved: ${if (here.apiKey.isBlank()) "no" else "yes"}"
                        there == null -> "writes by itself, through the relay"
                        there.auth == "subscription" -> "through the computer, with the plan"
                        there.auth == "api-key" -> "through the computer, with a key saved there"
                        else -> "through the computer, runs by itself"
                    },
                    model = here?.model ?: models?.let { it.modelName() ?: it.model },
                    modelGone = models?.model != null && models.models.isNotEmpty() && models.models.none { it.id == models.model },
                    thinking = here?.effort ?: models?.effort,
                    permission = mode?.mode ?: acts?.let { if (it) "may act, can't ask" else "may not act, can't ask" },
                    cantAsk = mode?.cantAsk == true,
                    signIn = there?.vendor?.let { v -> setup?.vendors?.firstOrNull { it.id == v }?.signIn?.state },
                    rings = c.id in hub.urgent.allowed.value,
                    voice = service?.let { s -> "${s.name}${voice.voiceFor(s, ai)?.let { v -> voice.voicesOf(s).firstOrNull { it.id == v }?.name }?.let { " $it" }.orEmpty()}" } ?: AgentSetup.BUILT_IN,
                    voiceGone = picked?.takeIf { it !in ready }?.let { SpeechService.byId(it)?.name ?: it },
                    ownWords = words.of(c.id).isNotEmpty(),
                    screens = hub.screens.on(c.id),
                    usesDevice = there?.usesDevice == true && hub.deviceUse.on(c.id),
                )
            }
            val r = SetupReport(
                network = PhoneNet.now(context).words,
                backgroundData = net.restrictBackgroundStatus != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
                batterySaver = power.isPowerSaveMode,
                batteryLimited = !power.isIgnoringBatteryOptimizations(context.packageName),
                notifications = NotificationManagerCompat.from(context).areNotificationsEnabled(),
                muted = nm.notificationChannels.filter { it.importance == NotificationManager.IMPORTANCE_NONE }.map { it.name.toString() },
                microphone = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
                fullScreen = hub.urgent.fullScreen,
                relayKind = hub.relay.relayUrl.orEmpty().let { if (currentAddress("$it/").startsWith("$PROJECT_RELAY/")) "OpenComs relay" else if (it.startsWith("https://")) "own relay" else "same Wi-Fi" },
                relay = hub.relay.state.value,
                trouble = hub.relay.trouble.value?.title,
                secure = hub.relay.secure,
                push = hub.relay.pushAddress != null,
                reach = hub.computer.reach.value,
                control = setup == null || setup.control == "ok",
                computerVersion = setup?.bridgeVersion,
                computerUpdate = setup?.update?.let { u -> listOfNotNull(u.version, u.state).joinToString(" ") },
                computerUpdateFailed = setup?.update?.state == "failed",
                startsByItself = setup?.startup?.on,
                staysAwake = setup?.awake?.on,
                otherChats = setup?.reach?.takeIf { it.on }?.agents.orEmpty(),
                vendors = setup?.vendors.orEmpty().map { Brands.of(it.id).name to it.state.replace('_', ' ') },
                agents = contacts.map(::agent),
                unusedKeys = keys.filter { k -> contacts.none { it.id == k.vendor } }.map { Brands.of(it.vendor).name },
                listener = voice.listenerFor("")?.name,
                hearsAlone = hub.dictation.worksAlone,
                speaksAlone = hub.tts.available,
                voiceKeys = spoken.keys.filterValues { it.isNotBlank() }.keys.map { SpeechService.byId(it)?.name ?: it },
                eleven = spoken.elevenOn,
                kokoro = spoken.kokoro,
                voiceProblem = voice.problem.value?.let(LogBook::scrub),
                watchAlerts = hub.watchAlerts.how.value,
                watches = hub.watches.all.value.orEmpty(),
                phoneVersion = versionLabel,
                buttons = hub.watches.all.value.orEmpty().mapNotNull { w ->
                    val has = hub.watchButtons.all.value[w.id]?.buttons ?: return@mapNotNull null
                    val does = hub.watchButtons.choices.value[w.id] ?: ButtonChoices()
                    w.name to has.joinToString(" ") { "${it.id}=${does.of(it)}" }
                }.toMap(),
                recorder = if (hub.recorder.on.value) "on, places ${if (hub.recorder.places.value) "on" else "off"}" else "off",
                appUpdate = hub.updates.release.value?.takeIf { it.build > BuildConfig.BUILD }?.version,
            )
            // Nobody types a key into another box on purpose, but if it happened, it stays here.
            val secrets = (keys.map { it.apiKey } + spoken.keys.values).filter { it.length > 5 }
            fun clean(t: String) = secrets.fold(t) { s, k -> s.replace(k, "[removed]") }
            return r.copy(agents = r.agents.map { a -> a.copy(model = a.model?.let(::clean)) })
        }
    }
}
