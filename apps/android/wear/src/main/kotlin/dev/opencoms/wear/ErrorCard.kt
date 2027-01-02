package dev.opencoms.wear

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Text

private val Amber = Color(0xFFF6AD55)

/** Something went wrong, so there is no answer, and this doesn't look like one: a warning sign, what happened, and what to do. [button]: there is one below. */
@Composable
internal fun ErrorWords(title: String, steps: List<String>, d: Dp, button: Boolean, bar: MutableState<ScrollState?>) {
    val scroll = rememberScrollState()
    ShowBar(scroll, bar)
    Column(
        Modifier.fillMaxWidth(0.78f).padding(top = d * 0.09f, bottom = d * if (button) 0.09f else 0.04f).verticalScroll(scroll, enabled = scroll.maxValue > 0),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(d * 0.13f).clip(CircleShape).background(Amber), contentAlignment = Alignment.Center) {
            Text("!", color = OnAccent, fontSize = with(LocalDensity.current) { (d * 0.09f).toSp() }, fontWeight = FontWeight.Bold, modifier = Modifier.clearAndSetSemantics {})
        }
        Text(title, color = Color.White, fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        for (s in steps) Text(s, color = Muted, fontSize = 14.sp, lineHeight = 18.sp, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun FixButton(label: String, d: Dp, modifier: Modifier, onClick: () -> Unit) {
    val h = d * 0.17f
    Box(modifier.padding(bottom = d * 0.05f).height(48.dp).clip(CircleShape).clickable(onClick = onClick).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.height(h).clip(CircleShape).background(Amber).padding(horizontal = d * 0.07f), contentAlignment = Alignment.Center) {
            Text(label, color = OnAccent, fontSize = with(LocalDensity.current) { (d * 0.07f).toSp() }, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}
