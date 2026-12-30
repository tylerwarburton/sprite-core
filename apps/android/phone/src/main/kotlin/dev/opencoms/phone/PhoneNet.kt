package dev.opencoms.phone

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import dev.opencoms.protocol.Problem
import dev.opencoms.protocol.Problems
import dev.opencoms.ui.Log
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** The phone's own internet at the moment a call to a provider failed, to tell what really stood in the way. */
internal data class PhoneNet(
    /** this app may use a connection now */
    val open: Boolean,
    /** the phone has a working one, whether or not this app may use it */
    val working: Boolean,
    val vpn: Boolean = false,
    val kind: String = "",
    val privateDns: Boolean = false,
) {
    /** For the details of an error and the debug log. No names of networks. */
    val words: String get() = listOfNotNull(
        when {
            open && working -> "phone online"
            open -> "phone connected, internet not confirmed"
            working -> "phone online, but not for OpenComs"
            else -> "phone offline"
        },
        kind.ifEmpty { null }, "VPN".takeIf { vpn }, "private DNS".takeIf { privateDns },
    ).joinToString(", ")

    /** Null when it was reached, but was too slow. */
    fun why(e: IOException): Problems.Unreached? = when {
        e is SocketTimeoutException && !connecting(e) -> null
        !open -> if (working) Problems.Unreached.HELD_BACK else Problems.Unreached.OFFLINE
        !neverArrived(e) -> Problems.Unreached.BROKE_OFF
        !working -> Problems.Unreached.OFFLINE
        vpn -> Problems.Unreached.VPN
        e is UnknownHostException -> Problems.Unreached.NAME
        else -> Problems.Unreached.NO_ANSWER
    }

    /** What to tell the person, and what exactly happened. */
    fun explain(name: String, e: IOException): Problem =
        why(e)?.let { Problems.unreached(name, it) } ?: Problems.of("", name, "timed out", Problems.Way.KEY_ON_PHONE)

    fun details(e: IOException) = "${said(e)} ($words)"

    companion object {
        fun said(e: Exception) = "${e.javaClass.simpleName}: ${e.message}"

        /** Android gives a slow start and a slow answer the same name. */
        private fun connecting(e: IOException) = e.message.orEmpty().let { "failed to connect" in it || "connect timed out" in it.lowercase() }

        /** It ended before the question was sent, so asking again can't cost anything twice. */
        internal fun neverArrived(e: IOException) =
            e is UnknownHostException || e is ConnectException || e is NoRouteToHostException || e is SSLHandshakeException || e is SSLPeerUnverifiedException || connecting(e)

        fun now(context: Context): PhoneNet = runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            // Null, too, while Android keeps this app off a working connection.
            val active = cm.activeNetwork
            @Suppress("DEPRECATION") val all = cm.allNetworks.mapNotNull(cm::getNetworkCapabilities)
            val mine = active?.let(cm::getNetworkCapabilities)
            fun has(t: Int) = mine?.hasTransport(t) == true
            PhoneNet(
                open = active != null,
                working = (all + listOfNotNull(mine)).any { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) },
                vpn = has(NetworkCapabilities.TRANSPORT_VPN),
                kind = when {
                    has(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                    has(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
                    else -> ""
                },
                privateDns = Build.VERSION.SDK_INT >= 28 && active?.let(cm::getLinkProperties)?.isPrivateDnsActive == true,
            )
        }.onFailure { Log.w(Hub.TAG, "can't tell the phone's network", it) }.getOrDefault(PhoneNet(open = true, working = true))

        /** One line for a small place, such as the page of a connection. */
        fun line(context: Context, name: String, e: IOException): String {
            val net = now(context)
            Log.w(Hub.TAG, "$name check: ${net.details(e)}")
            return net.explain(name, e).let { "${it.title} ${it.steps.first()}" }
        }
    }
}
