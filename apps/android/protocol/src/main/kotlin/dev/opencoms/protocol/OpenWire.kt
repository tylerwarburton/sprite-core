package dev.opencoms.protocol

import kotlinx.serialization.Serializable
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * "Open this on the phone", from the watch. Like [VoiceWire] this stays between watch and phone, outside envelopes.
 *
 * Android doesn't let an app in the background open a screen by itself, so there are two steps:
 * 1. The watch sends an [OpenRequest] to [PATH] and the phone answers there with an [OpenAnswer].
 *    A locked phone also shows a notification, because nothing can open over the lock screen.
 * 2. The watch asks Wear OS to open [OpenRequest.link] on that phone.
 */
object OpenWire {
    const val PATH = "/opencoms/open"
    const val ANSWER_PATH = "/opencoms/open/answer"

    /** Agents write these addresses, so nothing but a web page may open. */
    fun isWeb(url: String): Boolean = runCatching { java.net.URI(url) }.getOrNull()
        ?.let { (it.scheme.equals("https", true) || it.scheme.equals("http", true)) && !it.host.isNullOrBlank() } == true
}

/** Exactly one of [chat] (a contact id), [ask] (a request that needs an OK) and [url] (a web page) is set. [app] = go on to that agent's own app. */
@Serializable
data class OpenRequest(val id: String, val chat: String? = null, val ask: String? = null, val app: Boolean = false, val url: String? = null) {
    /** What Wear OS opens on the phone: a web page goes straight to the browser, the rest to OpenComs. */
    val link: String get() = url ?: LINK + when {
        ask != null -> "?ask=" + URLEncoder.encode(ask, "UTF-8")
        else -> "?chat=" + URLEncoder.encode(chat.orEmpty(), "UTF-8") + if (app) "&app=1" else ""
    }

    companion object {
        private const val LINK = "opencoms://open"

        /** Any web page can hold such a link, so it only ever shows something. */
        fun fromLink(link: String?): OpenRequest? {
            if (link == null || !link.startsWith("$LINK?")) return null
            val q = runCatching {
                link.substringAfter('?').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
            }.getOrNull() ?: return null
            val ask = q["ask"]?.ifBlank { null }
            val chat = q["chat"]?.ifBlank { null }
            return if (ask == null && chat == null) null else OpenRequest("", if (ask == null) chat else null, ask, ask == null && q["app"] == "1")
        }
    }
}

/** [app] = the name of the agent's own app, if the phone has it. */
@Serializable
data class OpenAnswer(val id: String, val locked: Boolean = false, val app: String? = null)
