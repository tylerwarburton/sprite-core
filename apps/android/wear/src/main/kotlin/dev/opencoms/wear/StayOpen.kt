package dev.opencoms.wear

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.wear.compose.material.Text
import androidx.wear.ongoing.OngoingActivity
import dev.opencoms.protocol.AiBrand
import dev.opencoms.protocol.Brands
import java.util.Date

/**
 * Tells Wear OS that OpenComs is still in use. Otherwise the watch face comes back soon after the wrist turns away.
 * It costs no battery by itself: the screen still goes dark or dim as always.
 */
internal object StayOpen {
    const val ID = 3
    private const val CHANNEL = "open"

    @SuppressLint("MissingPermission") // areNotificationsEnabled
    fun start(context: Context) {
        val all = NotificationManagerCompat.from(context)
        if (!all.areNotificationsEnabled()) return
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Keep OpenComs open", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            context, ID, Intent(context, WatchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("OpenComs is open")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
        OngoingActivity.Builder(context, ID, n).setStaticIcon(R.drawable.ic_notification).setTouchIntent(open).build().apply(context)
        all.notify(ID, n.build())
    }

    fun stop(context: Context) = NotificationManagerCompat.from(context).cancel(ID)
}

/** While the wrist is turned away: nearly all black and nothing moves, so it takes little more than a watch face. */
@Composable
internal fun RestingScreen(brand: AiBrand?, note: String?, minute: Int) {
    val context = LocalContext.current
    val time = remember(minute) { DateFormat.getTimeFormat(context).format(Date()) }
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {}, contentAlignment = Alignment.Center) {
        // It moves a little, so nothing burns in.
        Column(Modifier.offset(x = (minute % 3 * 3 - 3).dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (brand != null) {
                Box(Modifier.size(40.dp).clip(CircleShape).alpha(0.6f)) { LogoFace(brand, 40.dp) }
                Spacer(Modifier.height(8.dp))
            }
            Text(time, color = Color(0xFF9AA3AF), fontSize = 34.sp, fontWeight = FontWeight.Light, maxLines = 1)
            if (note != null) Text(note, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 150.dp))
        }
    }
}

/** An answer that just came while you were elsewhere. It says nothing until it's tapped. */
@Composable
internal fun ReplyWaiting(from: Contact, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    Row(
        modifier.clip(CircleShape).background(Color(0xF0222A35)).clickable(onClickLabel = "Open", onClick = onOpen).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(18.dp).clip(CircleShape)) { LogoFace(Brands.of(from.kind, from.name), 18.dp) }
        Text("${from.name} replied", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 104.dp))
    }
}

/** How many messages wait, at the top of every other page. */
@Composable
internal fun MessageCount(count: Int, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    Box(
        modifier.size(52.dp, 30.dp).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Open", onClick = onOpen)
            .semantics { contentDescription = if (count == 1) "1 message" else "$count messages" },
        contentAlignment = Alignment.Center,
    ) { CountBadge(count, 22.dp) }
}

/** The red number everyone knows from app icons. */
@Composable
internal fun CountBadge(count: Int, size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(Color.Black).padding(size * 0.07f).clip(CircleShape).background(Color(0xFFFF3B30)), contentAlignment = Alignment.Center) {
        Text(if (count > 9) "9+" else "$count", color = Color.White, fontSize = with(LocalDensity.current) { (size * 0.56f).toSp() }, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
