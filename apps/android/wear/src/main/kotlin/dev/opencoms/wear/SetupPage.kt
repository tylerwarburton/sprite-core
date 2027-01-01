package dev.opencoms.wear

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Text

/** The yellow of the OpenComs logo. */
internal const val LOGO_YELLOW = 0xFFFFCA25

/** No agent yet: what is missing, and one button that goes there on the phone. Nothing on this page talks. */
@Composable
internal fun SetupPage(phone: PhoneLink, onGetApp: () -> Unit, onOpenPhone: () -> Unit) {
    // While there is none the watch looks again every few seconds, and the page shouldn't change each time.
    var missing by remember { mutableStateOf(phone == PhoneLink.NONE) }
    LaunchedEffect(phone) { if (phone != PhoneLink.UNKNOWN) missing = phone == PhoneLink.NONE }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        val d = minOf(maxWidth, maxHeight)
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Image(painterResource(R.drawable.ic_notification), null, Modifier.size(d * 0.17f), colorFilter = ColorFilter.tint(Color(LOGO_YELLOW)))
            Box(Modifier.widthIn(max = d * 0.8f)) {
                Text(
                    when {
                        missing -> "OpenComs needs the app on your phone"
                        phone == PhoneLink.CONNECTED -> "Add an agent in the app on your phone"
                        else -> "Looking for your phone…"
                    },
                    color = Color.White, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                )
            }
            if (missing) ActionPill("Get the app", d, Color(LOGO_YELLOW), OnAccent, onGetApp)
            else if (phone == PhoneLink.CONNECTED) ActionPill("Open on phone", d, Color(LOGO_YELLOW), OnAccent, onOpenPhone)
        }
    }
}
