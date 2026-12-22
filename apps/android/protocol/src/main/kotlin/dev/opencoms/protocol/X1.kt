package dev.opencoms.protocol

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.math.ec.rfc7748.X25519
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-end body encryption, suite "x1" (packages/relay/src/crypto.ts):
 *   key  = HKDF-SHA256(X25519(myPriv, peerPub), salt = pairId, info = "opencoms/x1"), 32 bytes
 *   body = {"\$enc":"x1","n":nonce24,"c":XChaCha20-Poly1305(key, nonce, JSON(body), aad = "v|id|pair|from|type")}
 * Sealed "x1s": ephemeral sender key in "e". Binary values are base64url without padding.
 */
object X1 {
    data class KeyPair(val priv: String, val pub: String)

    private val rnd = SecureRandom()
    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()

    fun b64(b: ByteArray): String = enc.encodeToString(b)
    fun unb64(s: String): ByteArray = dec.decode(s)

    fun generateKeyPair(): KeyPair {
        val priv = ByteArray(32).also { rnd.nextBytes(it) }
        return KeyPair(b64(priv), publicKey(b64(priv)))
    }

    fun publicKey(priv: String): String {
        val out = ByteArray(32)
        X25519.generatePublicKey(unb64(priv), 0, out, 0)
        return b64(out)
    }

    fun deriveKey(myPriv: String, peerPub: String, pairId: String): ByteArray {
        val shared = ByteArray(32)
        X25519.scalarMult(unb64(myPriv), 0, unb64(peerPub), 0, shared, 0)
        val h = HKDFBytesGenerator(SHA256Digest())
        h.init(HKDFParameters(shared, pairId.toByteArray(Charsets.UTF_8), "opencoms/x1".toByteArray(Charsets.UTF_8)))
        return ByteArray(32).also { h.generateBytes(it, 0, 32) }
    }

    /**
     * Proves to the bridge that the owner of [devicePub] read the QR (SPEC §6). [secret] is the
     * QR's `s`, which the relay never sees, so the relay can't pair a key of its own.
     */
    fun pairProof(secret: String, pairId: String, bridgePub: String, devicePub: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(unb64(secret), "HmacSHA256"))
        return b64(mac.doFinal("opencoms/pair1|$pairId|$bridgePub|$devicePub".toByteArray(Charsets.UTF_8)))
    }

    /** What the relay's MCP endpoint sends. It never speaks for the computer. */
    private val MCP_TYPES = setOf(Types.MSG_AGENT, Types.ASK, Types.MOOD)

    /**
     * May the phone act on this envelope of an encrypted pairing? Only the computer can make an x1
     * body. The relay can make sealed and plain ones, so those count only for what it's meant to send.
     */
    fun accepts(raw: Envelope): Boolean = when ((raw.body["\$enc"] as? JsonPrimitive)?.content) {
        "x1" -> raw.from == Senders.BRIDGE
        "x1s" -> raw.from == Senders.MCP && raw.type in MCP_TYPES
        else -> raw.type.startsWith("pair.")
    }

    fun aad(e: Envelope): ByteArray = "${e.v}|${e.id}|${e.pair}|${e.from}|${e.type}".toByteArray(Charsets.UTF_8)

    /** Envelope with its body replaced by an x1 body. */
    fun seal(key: ByteArray, e: Envelope): Envelope {
        val n = ByteArray(24).also { rnd.nextBytes(it) }
        val c = xchacha(true, key, n, aad(e), Protocol.json.encodeToString(JsonObject.serializer(), e.body).toByteArray(Charsets.UTF_8))
        return e.copy(body = JsonObject(mapOf("\$enc" to JsonPrimitive("x1"), "n" to JsonPrimitive(b64(n)), "c" to JsonPrimitive(b64(c)))))
    }

    /** Envelope with an x1 (shared key) or x1s (sealed to myPriv) body opened. Throws on bad ciphertext. */
    fun open(e: Envelope, key: ByteArray?, myPriv: String?): Envelope {
        val b = e.body
        fun s(k: String) = (b[k] as? JsonElement)?.jsonPrimitive?.content ?: error("x1 body missing $k")
        val k = when (b["\$enc"]?.jsonPrimitive?.content) {
            null -> return e
            "x1" -> key ?: error("encrypted message but no key yet")
            "x1s" -> deriveKey(myPriv ?: error("sealed message but no private key"), s("e"), e.pair)
            else -> error("unknown encryption ${b["\$enc"]}")
        }
        val pt = xchacha(false, k, unb64(s("n")), aad(e), unb64(s("c")))
        return e.copy(body = Protocol.json.decodeFromString(JsonObject.serializer(), pt.toString(Charsets.UTF_8)))
    }

    fun xchacha(encrypt: Boolean, key: ByteArray, nonce24: ByteArray, aad: ByteArray, input: ByteArray): ByteArray {
        require(key.size == 32 && nonce24.size == 24)
        val sub = hchacha20(key, nonce24.copyOfRange(0, 16))
        val n12 = ByteArray(12).also { System.arraycopy(nonce24, 16, it, 4, 8) }
        val c = ChaCha20Poly1305()
        c.init(encrypt, AEADParameters(KeyParameter(sub), 128, n12, aad))
        val out = ByteArray(c.getOutputSize(input.size))
        var len = c.processBytes(input, 0, input.size, out, 0)
        len += c.doFinal(out, len)
        return out.copyOf(len)
    }

    private fun le(b: ByteArray, o: Int) =
        (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8) or ((b[o + 2].toInt() and 0xff) shl 16) or ((b[o + 3].toInt() and 0xff) shl 24)

    internal fun hchacha20(key: ByteArray, nonce16: ByteArray): ByteArray {
        val x = IntArray(16)
        x[0] = 0x61707865; x[1] = 0x3320646e; x[2] = 0x79622d32; x[3] = 0x6b206574
        for (i in 0 until 8) x[4 + i] = le(key, i * 4)
        for (i in 0 until 4) x[12 + i] = le(nonce16, i * 4)
        fun qr(a: Int, b: Int, c: Int, d: Int) {
            x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] xor x[a], 16)
            x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] xor x[c], 12)
            x[a] += x[b]; x[d] = Integer.rotateLeft(x[d] xor x[a], 8)
            x[c] += x[d]; x[b] = Integer.rotateLeft(x[b] xor x[c], 7)
        }
        repeat(10) {
            qr(0, 4, 8, 12); qr(1, 5, 9, 13); qr(2, 6, 10, 14); qr(3, 7, 11, 15)
            qr(0, 5, 10, 15); qr(1, 6, 11, 12); qr(2, 7, 8, 13); qr(3, 4, 9, 14)
        }
        val out = ByteArray(32)
        val words = intArrayOf(x[0], x[1], x[2], x[3], x[12], x[13], x[14], x[15])
        for (i in 0 until 8) for (j in 0 until 4) out[i * 4 + j] = (words[i] ushr (8 * j)).toByte()
        return out
    }
}
