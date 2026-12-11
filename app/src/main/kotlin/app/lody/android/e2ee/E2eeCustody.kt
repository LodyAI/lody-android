package app.lody.android.e2ee

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class E2eeCustodyException(val code: String) : Exception(code)

/** Seals bytes for storage on this device only; opening anything altered or re-bound fails. */
internal interface CustodySealer {
    fun seal(plain: ByteArray, binding: ByteArray): ByteArray
    fun open(sealed: ByteArray, binding: ByteArray): ByteArray
    fun destroy()
}

/** The AES-GCM key lives in the Android Keystore and never leaves it (no export, no backup). */
internal class KeystoreCustodySealer(alias: String) : CustodySealer {
    private val alias = alias
    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }
    override fun seal(plain: ByteArray, binding: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(binding)
        return byteArrayOf(FORMAT) + cipher.iv + cipher.doFinal(plain)
    }
    override fun open(sealed: ByteArray, binding: ByteArray): ByteArray {
        require(sealed.size > 1 + IV_BYTES + 16 && sealed[0] == FORMAT)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false) ?: throw IllegalStateException("key_missing"), GCMParameterSpec(128, sealed.copyOfRange(1, 1 + IV_BYTES)))
        cipher.updateAAD(binding)
        return cipher.doFinal(sealed, 1 + IV_BYTES, sealed.size - 1 - IV_BYTES)
    }
    override fun destroy() { KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) } }
    private companion object { const val FORMAT: Byte = 1; const val IV_BYTES = 12 }
}

/**
 * Device-bound custody for the E2EE runtime's key-encryption key and sealed slots, mirroring iOS
 * `E2EEKeychain`: names are scoped by account (and workspace) digests, a slot holds opaque bytes,
 * and the key-encryption key is created on first use. Every file is sealed by a non-exportable
 * Keystore key and bound to its own name, so a copied, renamed or altered file reads as missing
 * or fails. There is no plaintext fallback; an unreadable slot is an error, not an empty slot.
 */
internal class E2eeCustody(private val directory: File, private val sealer: CustodySealer) {
    private val lock = Any()
    private val keks = HashMap<String, ByteArray>()

    constructor(context: Context) : this(
        File(context.noBackupFilesDir, "e2ee${app.lody.android.BackendEnvironment.storageSuffix}"),
        KeystoreCustodySealer("${context.packageName}.e2ee${app.lody.android.BackendEnvironment.storageSuffix}.v1"),
    )

    fun getOrCreateKek(accountId: String): ByteArray = synchronized(lock) {
        val name = "kek~${digest(accountId)}"
        keks[name]?.let { return it.copyOf() }
        read(name)?.let { stored ->
            if (stored.size == KEK_BYTES) { keks[name] = stored; return stored.copyOf() }
        }
        val fresh = ByteArray(KEK_BYTES).also { SecureRandom().nextBytes(it) }
        write(name, fresh)
        keks[name] = fresh
        fresh.copyOf()
    }

    fun readSlot(accountId: String, workspaceId: String?, slot: String): ByteArray? = synchronized(lock) {
        read(slotName(accountId, workspaceId, slot))
    }

    fun writeSlot(accountId: String, workspaceId: String?, slot: String, data: ByteArray) = synchronized(lock) {
        if (data.size > MAX_SLOT_BYTES) throw E2eeCustodyException("e2ee_custody_too_large")
        write(slotName(accountId, workspaceId, slot), data)
    }

    fun deleteSlot(accountId: String, workspaceId: String?, slot: String) = synchronized(lock) {
        file(slotName(accountId, workspaceId, slot)).delete()
        Unit
    }

    /** One workspace's slots, or (no workspace) every slot and the key-encryption key of the account. */
    fun clearScope(accountId: String, workspaceId: String?) = synchronized(lock) {
        val account = digest(accountId)
        val prefix = if (workspaceId != null) "slot~$account~w~${digest(workspaceId)}~" else "slot~$account~"
        directory.listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() }
        if (workspaceId == null) {
            keks.remove("kek~$account")?.fill(0)
            file("kek~$account").delete()
        }
        Unit
    }

    /** Sign-out of every account: no slot and no Keystore key remains. */
    fun clearAll() = synchronized(lock) {
        keks.values.forEach { it.fill(0) }
        keks.clear()
        directory.listFiles()?.forEach { it.delete() }
        sealer.destroy()
    }

    private fun slotName(accountId: String, workspaceId: String?, slot: String): String {
        validateSlot(slot)
        val account = digest(accountId)
        return if (workspaceId != null) "slot~$account~w~${digest(workspaceId)}~$slot" else "slot~$account~a~$slot"
    }

    private fun file(name: String) = File(directory, "$name.sealed")

    private fun read(name: String): ByteArray? {
        val target = file(name)
        if (!target.isFile) return null
        return try { sealer.open(target.readBytes(), name.toByteArray()) }
        catch (_: Exception) { throw E2eeCustodyException("e2ee_custody_unreadable") }
    }

    private fun write(name: String, data: ByteArray) {
        val sealed = try { sealer.seal(data, name.toByteArray()) } catch (_: Exception) { throw E2eeCustodyException("e2ee_custody_keystore_error") }
        if (!directory.isDirectory && !directory.mkdirs()) throw E2eeCustodyException("e2ee_custody_keystore_error")
        // Write beside the target and rename over it, so a crash never leaves half a slot.
        val temporary = File(directory, "${name}.tmp")
        try {
            java.io.FileOutputStream(temporary).use { it.write(sealed); it.fd.sync() }
            java.nio.file.Files.move(temporary.toPath(), file(name).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Exception) { temporary.delete(); throw E2eeCustodyException("e2ee_custody_keystore_error") }
    }

    private fun digest(identifier: String): String {
        if (identifier.isEmpty() || identifier.length > 200 ||
            !identifier.all { it.code in 0x21..0x7e && it != ':' && it != '/' }
        ) throw E2eeCustodyException("e2ee_custody_invalid_scope")
        return MessageDigest.getInstance("SHA-256").digest(identifier.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
    }

    private fun validateSlot(slot: String) {
        if (slot.isEmpty() || slot.length > 128 || !slot.all { it.code < 128 && (it.isLetterOrDigit() || it == '_' || it == '-' || it == '.') }) {
            throw E2eeCustodyException("e2ee_custody_invalid_scope")
        }
    }

    companion object {
        const val MAX_SLOT_BYTES = 256 * 1024
        private const val KEK_BYTES = 32
    }
}
