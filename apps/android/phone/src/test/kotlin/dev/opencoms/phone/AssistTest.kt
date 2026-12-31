package dev.opencoms.phone

import android.Manifest
import android.app.Application
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.XmlResourceParser
import android.graphics.Bitmap
import android.service.voice.VoiceInteractionService
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ApplicationProvider
import dev.opencoms.protocol.AgentInfo
import dev.opencoms.protocol.AgentsListResultBody
import dev.opencoms.protocol.Envelope
import dev.opencoms.protocol.Senders
import dev.opencoms.protocol.Types
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistTest {
    @get:Rule val rule = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun contact(id: String) = Hub.Contact(id, id, id, "")
    private fun said(agent: String, byUser: Boolean = true) = ChatItem("$agent$byUser", agent, byUser, "hi", "phone")

    @Test fun `talks to whoever the person talked to last`() {
        val both = listOf(contact("claude"), contact("pc:codex"))
        assertEquals("claude", Assist.contact(both, emptyList()))
        assertEquals("pc:codex", Assist.contact(both, listOf(said("claude"), said("pc:codex"), said("claude", byUser = false))))
        assertEquals("one that is gone", "claude", Assist.contact(both, listOf(said("claude"), said("pc:gone"))))
        assertEquals("nobody connected yet", Hub.DEMO, Assist.contact(emptyList(), listOf(said("claude"))))
    }

    @Test fun `keeps one picture of the screen, and none when there is none`() {
        val shot = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val first = Assist.keep(app, shot)!!
        assertEquals(first.path, Assist.kept(app, first.name)!!.path)
        val second = Assist.keep(app, shot)!!
        assertEquals(listOf(second), second.parentFile!!.listFiles()!!.toList())
        assertNull("the screen may not be shown", Assist.keep(app, null))
        assertNull("the last one is gone", Assist.kept(app, second.name))
        assertNull("only from its own folder", Assist.kept(app, "../../files/messages.json"))
    }

    /** What Android looks for before it lists an app under "Digital assistant app". */
    private fun offered(): Map<String, String?>? {
        val found = app.packageManager.queryIntentServices(Intent(VoiceInteractionService.SERVICE_INTERFACE).setPackage(app.packageName), PackageManager.GET_META_DATA)
        val info = found.singleOrNull()?.serviceInfo ?: return null
        assertEquals(Manifest.permission.BIND_VOICE_INTERACTION, info.permission)
        assertTrue("apart from the app, which would stay connected all day", info.processName.endsWith(":assist"))
        val xml = info.loadXmlMetaData(app.packageManager, VoiceInteractionService.SERVICE_META_DATA)
        while (xml.next() != XmlResourceParser.START_TAG) Unit
        return (0 until xml.attributeCount).associate { xml.getAttributeName(it) to xml.getAttributeValue(it) }
    }

    @Test fun `the phone can offer it`() {
        val says = offered()!!
        assertEquals("true", says["supportsAssist"])
        assertEquals(AssistSessionService::class.java.name, says["sessionService"])
        assertNotNull(says["recognitionService"])
    }

    @Test @Config(sdk = [30]) fun `not where it would take the speech recognition along`() {
        assertNull(offered())
        assertNull(Assist.isOn(app))
    }

    @Test fun `the Google Play build doesn't offer it, whatever the phone can do`() {
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_ASSISTANT)
        assertEquals(false, Assist.isOn(app, play = false))
        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        assertEquals(true, Assist.isOn(app, play = false))
        assertNull(Assist.isOn(app, play = true))
    }

    @Suppress("UNCHECKED_CAST")
    private fun relayState(hub: Hub) = hub.relay.javaClass.getDeclaredField("_state").apply { isAccessible = true }.get(hub.relay) as MutableStateFlow<RelayState>

    @After fun stop() {
        val hub = (app as OpenComsApp).hub
        hub.dictation.drop()
        relayState(hub).value = RelayState.UNPAIRED
    }

    @Test fun `listens as soon as the page is there, and only the button does that`() {
        val hub = (app as OpenComsApp).hub
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        relayState(hub).value = RelayState.ONLINE
        hub.onRelayEnvelope(Envelope.make(Types.AGENTS_LIST_RESULT, AgentsListResultBody(listOf(AgentInfo("claude-code", "Claude", "claude", "claude", true, vendor = "claude", takes = listOf("image")))), from = Senders.BRIDGE))

        fun opened(intent: Intent) = Robolectric.buildActivity(TalkActivity::class.java, intent).create().start().resume()
        val widget = opened(Intent(app, TalkActivity::class.java).putExtra(TalkActivity.EXTRA_CONTACT, "pc:claude-code"))
        assertFalse(hub.dictation.now.value != null)
        widget.pause().stop().destroy()

        val button = opened(Assist.talk(app, null))
        assertNotNull(hub.dictation.now.value)
        button.pause().stop().destroy()
        assertNull("leaving ends it", hub.dictation.now.value)
    }

    @Test fun `the screen goes along only after a tap, and can be taken back`() {
        val on = mutableStateOf(false)
        rule.setContent { OpenComsTheme { ShowScreen(on.value) { on.value = it } } }
        rule.onNodeWithText("Show my screen").assertIsOff().performClick()
        rule.onNodeWithText("Your screen goes along").assertIsOn().performClick()
        rule.onNodeWithText("Show my screen").assertIsOff()
    }
}
