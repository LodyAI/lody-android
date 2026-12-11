package app.lody.android.notifications

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

/**
 * Opens an encrypted-workspace push notification (E2EE content purpose 11, Content Frame v1;
 * see the public formats spec §12.1). Holds only the 32-byte notification subkey of one
 * workspace epoch, never the epoch key. AEAD only: the sender signature is not checked, so the
 * text is display-only. Any failure returns null and the caller shows the generic fallback.
 */
object SealedNotification {
    data class Content(val title: String, val body: String)

    private const val OVERHEAD = 175
    private const val PREFIX = 39
    private const val NONCE = 24
    private const val SIGNATURE = 96
    private const val PURPOSE_NOTIFICATION = 11
    private const val MAX_TITLE = 240
    private const val MAX_BODY = 600

    /** Epoch carried in the frame header, used to pick the stored key; null when malformed. */
    fun epochOf(frame: ByteArray): Long? =
        if (frame.size < OVERHEAD + 16 || frame[0].toInt() != 1) null
        else ByteBuffer.wrap(frame, 1, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xffffffffL

    fun open(key: ByteArray, genesisHex: String, frame: ByteArray, recipientUserId: String, eventId: String): Content? = try {
        val epoch = epochOf(frame) ?: return null
        if (key.size != 32 || !Regex("[0-9a-f]{64}").matches(genesisHex)) return null
        if (frame[5].toInt() != 0 || frame[6].toInt() != 0) return null
        val binding = binding(recipientUserId, eventId) ?: return null
        val resource = "notification".toByteArray()
        val context = hex(genesisHex) + u32(epoch) + u16(0) + u16(resource.size) + resource + byteArrayOf(PURPOSE_NOTIFICATION.toByte())
        val aad = "lody-content-aad-bound/v1\u0000".toByteArray() + context + u16(binding.size) + binding + frame.copyOfRange(0, PREFIX)
        val nonce = frame.copyOfRange(PREFIX, PREFIX + NONCE)
        val sealed = frame.copyOfRange(PREFIX + NONCE, frame.size - SIGNATURE)
        val plaintext = xchacha20Poly1305Open(key, nonce, aad, sealed) ?: return null
        parse(plaintext)
    } catch (_: Exception) { null }

    internal fun binding(recipientUserId: String, eventId: String): ByteArray? {
        val recipient = recipientUserId.toByteArray()
        val event = eventId.toByteArray()
        if (recipient.isEmpty() || recipient.size > 256 || event.isEmpty() || event.size > 256) return null
        return "lody-notification/v1\u0000".toByteArray() + u16(recipient.size) + recipient + u16(event.size) + event
    }

    private fun parse(plaintext: ByteArray): Content? {
        val json = JSONObject(String(plaintext, Charsets.UTF_8))
        if (json.optInt("v", 0) != 1) return null
        val title = json.optString("title", null) ?: return null
        val body = json.optString("body", null) ?: return null
        if (title.toByteArray().size > MAX_TITLE || body.toByteArray().size > MAX_BODY) return null
        return Content(title, body)
    }

    /** XChaCha20-Poly1305 = HChaCha20 subkey + the platform's IETF ChaCha20-Poly1305 (available from API 28; on API 26-27 opening fails and the generic fallback is shown). */
    internal fun xchacha20Poly1305Open(key: ByteArray, nonce24: ByteArray, aad: ByteArray, ciphertextAndTag: ByteArray): ByteArray? {
        val subkey = hChaCha20(key, nonce24.copyOfRange(0, 16))
        val nonce12 = ByteArray(4) + nonce24.copyOfRange(16, 24)
        val cipher = Cipher.getInstance("ChaCha20-Poly1305")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(subkey, "ChaCha20"), IvParameterSpec(nonce12))
        cipher.updateAAD(aad)
        return try { cipher.doFinal(ciphertextAndTag) } catch (_: Exception) { null }
    }

    internal fun hChaCha20(key: ByteArray, nonce16: ByteArray): ByteArray {
        val s = IntArray(16)
        s[0] = 0x61707865; s[1] = 0x3320646e; s[2] = 0x79622d32; s[3] = 0x6b206574
        val kb = ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 8) s[4 + i] = kb.getInt(i * 4)
        val nb = ByteBuffer.wrap(nonce16).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 4) s[12 + i] = nb.getInt(i * 4)
        fun quarter(a: Int, b: Int, c: Int, d: Int) {
            s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 16)
            s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 12)
            s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 8)
            s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 7)
        }
        repeat(10) {
            quarter(0, 4, 8, 12); quarter(1, 5, 9, 13); quarter(2, 6, 10, 14); quarter(3, 7, 11, 15)
            quarter(0, 5, 10, 15); quarter(1, 6, 11, 12); quarter(2, 7, 8, 13); quarter(3, 4, 9, 14)
        }
        val out = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 4) out.putInt(s[i])
        for (i in 12 until 16) out.putInt(s[i])
        return out.array()
    }

    private fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
    private fun u32(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
