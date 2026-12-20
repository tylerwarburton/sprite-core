package dev.opencoms.protocol

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Vectors made with packages/relay/src/crypto.ts (noble), so phone and bridge agree byte for byte. */
class X1Test {
    private val aPriv = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE"
    private val bPriv = "AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI"
    private val bPub = "zo060cy2M-x7cMF4FKXHbs0CloUFDTRHRboFhw5YfVk"
    private val pair = "pr_test"
    private val header = Envelope(v = 0, id = "01JTEST", ts = 0, pair = pair, from = "bridge", type = "agent.msg")

    private fun body(vararg kv: Pair<String, String>) = JsonObject(kv.associate { it.first to JsonPrimitive(it.second) })

    @Test fun publicKeyAndSharedKeyMatchNoble() {
        assertEquals("pOCSkrZRwni5dyxWn1-puxPZBrRqtoyd-dwrRAn4ogk", X1.publicKey(aPriv))
        assertEquals("n4q2k1P7LwmkViBxaiNazGcf3zM0t7ySUK0G9TOuucE", X1.b64(X1.deriveKey(aPriv, bPub, pair)))
        assertEquals("n4q2k1P7LwmkViBxaiNazGcf3zM0t7ySUK0G9TOuucE", X1.b64(X1.deriveKey(bPriv, "pOCSkrZRwni5dyxWn1-puxPZBrRqtoyd-dwrRAn4ogk", pair)))
    }

    @Test fun xchachaMatchesNoble() {
        val key = X1.deriveKey(aPriv, bPub, pair)
        val c = X1.xchacha(true, key, X1.unb64("AAECAwQFBgcICQoLDA0ODxAREhMUFRYX"), X1.aad(header), "{\"text\":\"hi\"}".toByteArray())
        assertEquals("uyPHVCqjdRl49PAIrAPIdi3mAf2M2p3wJU0lGNs", X1.b64(c))
    }

    @Test fun opensBridgeEncryptedAndSealedBodies() {
        val key = X1.deriveKey(bPriv, "pOCSkrZRwni5dyxWn1-puxPZBrRqtoyd-dwrRAn4ogk", pair)
        val e1 = header.copy(body = body("\$enc" to "x1", "n" to "E07ZFewVEBENbumZ00dvMK6fP9EtdsIu", "c" to "Z41WvJb0ywJNHYiZOoh1vj-gpVfkbQ8ShhfUIl0CY_6i7_WtVZrB"))
        assertEquals("random nonce", X1.open(e1, key, null).body["text"]!!.jsonPrimitive.content)
        val e2 = header.copy(body = body("\$enc" to "x1s", "e" to "k3OLfL3fBI23s9F4-jOflCryM-2OvDaOolZVJuadbzU", "n" to "2MYCL3mCeTU3VpzV-7QYGcaDPshnyGfI", "c" to "4oQ5YbOvHQlcqIg1gm9rFHwloqlt2WKXFHn5W3eB7imB"))
        assertEquals("sealed", X1.open(e2, null, bPriv).body["text"]!!.jsonPrimitive.content)
    }

    @Test fun roundTripAndTamperDetection() {
        val key = X1.deriveKey(aPriv, bPub, pair)
        val plain = header.copy(body = body("text" to "hello"))
        val sealed = X1.seal(key, plain)
        assertEquals(plain, X1.open(sealed, key, null))
        assertFailsWith<Exception> { X1.open(sealed.copy(type = "status"), key, null) }
        assertEquals(plain, X1.open(plain, key, null))
    }
}
