package app.lody.android.notifications

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 32-byte notification subkeys of workspace epochs, keyed by workspace genesis hash and epoch. */
interface SealedNotificationKeys {
    /** Every installed key for `epoch`; the frame header carries no workspace, so callers try each. */
    fun candidates(epoch: Long): List<Pair<String, ByteArray>>
    fun put(genesisHex: String, epoch: Long, key: ByteArray)
    /** Makes `keys` (epoch to subkey; the newest two or three epochs) the workspace's whole set, dropping its other epochs. */
    fun replace(genesisHex: String, keys: Map<Long, ByteArray>)
    /** The workspace was revoked or deleted: forget its keys. */
    fun remove(genesisHex: String)
    /** Account teardown: forget every key. */
    fun clear()
}

/**
 * Subkeys wrapped by a non-exportable Android Keystore AES-GCM key. Only the notification
 * subkey is stored here, never a workspace epoch key. Whoever holds the account's E2EE custody
 * installs a key with `put` after deriving it (`deriveNotificationKey` in the public e2ee-core);
 * until then every sealed push shows the generic fallback.
 */
class KeystoreSealedNotificationKeys(context: Context) : SealedNotificationKeys {
    private val prefs = context.getSharedPreferences("sealed-notification-keys-v1", Context.MODE_PRIVATE)

    private fun wrappingKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    @Synchronized override fun candidates(epoch: Long): List<Pair<String, ByteArray>> =
        prefs.all.mapNotNull { (name, value) ->
            val (genesis, e) = name.split(":").takeIf { it.size == 2 } ?: return@mapNotNull null
            if (e.toLongOrNull() != epoch || value !is String) return@mapNotNull null
            try {
                val raw = Base64.getDecoder().decode(value)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
                genesis to cipher.doFinal(raw, 12, raw.size - 12)
            } catch (_: Exception) { null }
        }

    @Synchronized override fun put(genesisHex: String, epoch: Long, key: ByteArray) {
        require(key.size == 32 && Regex("[0-9a-f]{64}").matches(genesisHex))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, wrappingKey()) }
        prefs.edit().putString("$genesisHex:$epoch", Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(key))).apply()
    }

    @Synchronized override fun replace(genesisHex: String, keys: Map<Long, ByteArray>) {
        keys.forEach { (epoch, key) -> put(genesisHex, epoch, key) }
        val keep = keys.keys.map { "$genesisHex:$it" }.toSet()
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith("$genesisHex:") && it !in keep }.forEach { edit.remove(it) }
        edit.apply()
    }

    @Synchronized override fun remove(genesisHex: String) {
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith("$genesisHex:") }.forEach { edit.remove(it) }
        edit.apply()
    }

    @Synchronized override fun clear() { prefs.edit().clear().apply() }

    private companion object { const val ALIAS = "lody-sealed-notification-wrap-v1" }
}
