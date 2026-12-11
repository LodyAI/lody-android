package app.lody.android.e2ee

import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Local wrapping v1 (`0x01 || nonce[12] || ciphertext || tag[16]`) and canonical DAG-CBOR AAD
 * encoder matching `specs/e2ee/client-custody.md` and `client-custody-vector.json`.
 */
internal object LocalCustodyWrapV1 {
    const val VERSION: Byte = 0x01
    const val NONCE_BYTES = 12
    const val TAG_BYTES = 16
    const val HEADER_BYTES = 1 + NONCE_BYTES
    const val MIN_BLOB_BYTES = HEADER_BYTES + TAG_BYTES
    const val TAG_BITS = TAG_BYTES * 8
    const val MAX_PLAINTEXT_BYTES = 256 * 1024

    /**
     * Wraps [plaintext] under [key] and [aad] into `0x01 || nonce[12] || ciphertext || tag[16]`.
     *
     * In production, [explicitNonce] is `null` so `AndroidKeyStore` (with
     * `setRandomizedEncryptionRequired(true)`) generates a fresh 96-bit nonce per wrap.
     * Tests may supply [explicitNonce] only with software keys to verify golden vectors.
     */
    @Throws(GeneralSecurityException::class)
    fun wrap(
        key: SecretKey,
        aad: ByteArray,
        plaintext: ByteArray,
        explicitNonce: ByteArray? = null,
    ): ByteArray {
        require(plaintext.size <= MAX_PLAINTEXT_BYTES) { "custody_payload_too_large" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        if (explicitNonce != null) {
            require(explicitNonce.size == NONCE_BYTES) { "custody_invalid_nonce_length" }
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, explicitNonce))
        } else {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        }
        val iv = cipher.iv
        require(iv != null && iv.size == NONCE_BYTES) { "custody_invalid_generated_iv" }
        cipher.updateAAD(aad)
        val ciphertextAndTag = cipher.doFinal(plaintext)
        val out = ByteArray(1 + NONCE_BYTES + ciphertextAndTag.size)
        out[0] = VERSION
        System.arraycopy(iv, 0, out, 1, NONCE_BYTES)
        System.arraycopy(ciphertextAndTag, 0, out, HEADER_BYTES, ciphertextAndTag.size)
        return out
    }

    /** Unwraps a v1 blob `0x01 || nonce[12] || ciphertext || tag[16]`, verifying [aad]. */
    @Throws(GeneralSecurityException::class)
    fun unwrap(
        key: SecretKey,
        aad: ByteArray,
        blob: ByteArray,
    ): ByteArray {
        if (blob.size < MIN_BLOB_BYTES || blob[0] != VERSION) {
            throw InvalidCustodyBlobException()
        }
        val iv = blob.copyOfRange(1, HEADER_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(blob, HEADER_BYTES, blob.size - HEADER_BYTES)
    }
}

internal class InvalidCustodyBlobException : GeneralSecurityException("custody_invalid_blob")

/**
 * Canonical DAG-CBOR encoder for client-custody AAD:
 * `["lody-e2ee/client-custody/v1\0", 1, accountId, workspaceId, genesis, device, installationId, purpose]`
 */
internal object ClientCustodyAad {
    val DOMAIN_UTF8: ByteArray = "lody-e2ee/client-custody/v1\u0000".toByteArray(Charsets.UTF_8)

    val ALLOWED_PURPOSES: Set<String> = setOf(
        "signature-seed",
        "transport-private-key",
        "encryption-private-key",
        "device-credential",
        "installed-epoch-key",
        "rotation-candidate",
    )

    fun encode(
        accountId: String,
        workspaceId: String,
        genesis: ByteArray,
        device: ByteArray,
        installationId: String,
        purpose: String,
    ): ByteArray {
        require(accountId.isNotEmpty()) { "accountId must not be empty" }
        require(workspaceId.isNotEmpty()) { "workspaceId must not be empty" }
        require(genesis.size == 32) { "genesis must be 32 bytes" }
        require(device.size == 32) { "device must be 32 bytes" }
        require(installationId.matches(Regex("[0-9a-f]{64}"))) { "installationId must be 64 lowercase hex chars" }
        require(purpose in ALLOWED_PURPOSES) { "unsupported custody purpose: $purpose" }

        val out = ByteArrayOutputStream(256)
        // CBOR major type 4 (array), length 8
        writeHeader(out, 4, 8L)
        writeTextBytes(out, DOMAIN_UTF8)
        writeHeader(out, 0, 1L)
        writeText(out, accountId)
        writeText(out, workspaceId)
        writeBytes(out, genesis)
        writeBytes(out, device)
        writeText(out, installationId)
        writeText(out, purpose)
        return out.toByteArray()
    }

    private fun writeText(out: ByteArrayOutputStream, value: String) {
        writeTextBytes(out, value.toByteArray(Charsets.UTF_8))
    }

    private fun writeTextBytes(out: ByteArrayOutputStream, utf8: ByteArray) {
        writeHeader(out, 3, utf8.size.toLong())
        out.write(utf8)
    }

    private fun writeBytes(out: ByteArrayOutputStream, bytes: ByteArray) {
        writeHeader(out, 2, bytes.size.toLong())
        out.write(bytes)
    }

    private fun writeHeader(out: ByteArrayOutputStream, majorType: Int, value: Long) {
        val prefix = majorType shl 5
        when {
            value < 24 -> out.write(prefix or value.toInt())
            value <= 0xFF -> {
                out.write(prefix or 24)
                out.write(value.toInt())
            }
            value <= 0xFFFF -> {
                out.write(prefix or 25)
                out.write((value ushr 8).toInt() and 0xFF)
                out.write(value.toInt() and 0xFF)
            }
            else -> {
                out.write(prefix or 26)
                out.write((value ushr 24).toInt() and 0xFF)
                out.write((value ushr 16).toInt() and 0xFF)
                out.write((value ushr 8).toInt() and 0xFF)
                out.write(value.toInt() and 0xFF)
            }
        }
    }
}
