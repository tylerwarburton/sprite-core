package dev.opencoms.phone

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opencoms.protocol.Brands
import dev.opencoms.ui.AiBadge

/** The home screen opens this when someone puts down a [OneWidget], or wants another agent on it. */
class OneWidgetActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        // Going back without a choice puts no widget down.
        setResult(Activity.RESULT_CANCELED, result)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        val contacts = (application as OpenComsApp).hub.contacts()
        setContent {
            OpenComsTheme {
                Box(Modifier.safeDrawingPadding().padding(horizontal = 20.dp)) {
                    PickForWidget(contacts) {
                        Widgets.choose(this@OneWidgetActivity, id, it.id)
                        setResult(Activity.RESULT_OK, result)
                        finish()
                    }
                }
            }
        }
    }
}

@Composable
internal fun PickForWidget(contacts: List<Hub.Contact>, onPick: (Hub.Contact) -> Unit) {
    Page {
        Heading("Who is it for?")
        for (line in contacts.chunked(3)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in line) {
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button) { onPick(c) }.padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AiBadge(Brands.of(c.kind, c.name), "idle", Modifier.size(88.dp))
                        Text(c.name, color = Ink, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                repeat(3 - line.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
