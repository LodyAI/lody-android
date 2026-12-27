package app.lody.android.e2ee.settings

import app.lody.android.e2ee.E2eeMachineOffer
import java.text.Normalizer

/**
 * Ephemeral character buffer for passwords and `#s=` invite links.
 * Redacts its contents in [toString] and zeroes the backing array on [close].
 */
internal class SensitiveCharBuffer(initial: CharArray) : AutoCloseable {
    private var buffer: CharArray = initial.copyOf()
    @Volatile
    private var cleared = false

    val isCleared: Boolean get() = cleared

    fun borrow(): CharArray = if (cleared) CharArray(0) else buffer

    fun copyChars(): CharArray = if (cleared) CharArray(0) else buffer.copyOf()

    override fun close() {
        buffer.fill('\u0000')
        cleared = true
    }

    override fun toString(): String = "SensitiveCharBuffer(<redacted>, cleared=$cleared)"
}

/**
 * Ephemeral byte buffer for recovery files and PRF outputs.
 * Redacts its contents in [toString] and zeroes the backing array on [close].
 */
internal class SensitiveByteBuffer(initial: ByteArray) : AutoCloseable {
    private var buffer: ByteArray = initial.copyOf()
    @Volatile
    private var cleared = false

    val isCleared: Boolean get() = cleared
    val size: Int get() = if (cleared) 0 else buffer.size

    fun copyBytes(): ByteArray = if (cleared) ByteArray(0) else buffer.copyOf()

    fun writeTo(block: (ByteArray) -> Unit) {
        if (cleared) return
        block(buffer)
    }

    override fun close() {
        buffer.fill(0)
        cleared = true
    }

    override fun toString(): String = "SensitiveByteBuffer(size=${if (cleared) 0 else buffer.size}, cleared=$cleared)"
}

/** Validation outcome for Recovery Vault passwords after Unicode NFC normalization. */
internal sealed interface PasswordValidationResult {
    data object Empty : PasswordValidationResult
    data class TooShort(val normalizedLength: Int, val requiredLength: Int = MIN_LENGTH) : PasswordValidationResult
    data object Valid : PasswordValidationResult

    companion object {
        const val MIN_LENGTH = 12
    }
}

/**
 * Validates Recovery Vault passwords using Unicode NFC normalization (`>= 12` code points),
 * matching Lody desktop/web/iOS `LodyKit` semantics. Never logs password values.
 */
internal object NfcPasswordValidator {
    const val MIN_LENGTH = PasswordValidationResult.MIN_LENGTH

    fun normalizeToChars(raw: String): CharArray {
        if (raw.isEmpty()) return CharArray(0)
        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFC)
        return normalized.toCharArray()
    }

    fun normalizedCodePointCount(raw: String): Int {
        if (raw.isEmpty()) return 0
        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFC)
        return normalized.codePointCount(0, normalized.length)
    }

    fun validate(raw: String): PasswordValidationResult {
        if (raw.isEmpty()) return PasswordValidationResult.Empty
        val count = normalizedCodePointCount(raw)
        return if (count < MIN_LENGTH) {
            PasswordValidationResult.TooShort(count, MIN_LENGTH)
        } else {
            PasswordValidationResult.Valid
        }
    }
}

/** Registered passkey credential stored in the Recovery Vault. */
internal data class E2eePasskeyVaultItem(
    val credentialId: String,
    val label: String,
    val createdAtMs: Long? = null,
    val lastUsedAtMs: Long? = null,
    val prfEnabled: Boolean = true,
)

/** Chronological security audit entry for Recovery Vault / workspace security history. */
internal data class E2eeSecurityEventItem(
    val id: String,
    val kind: String,
    val summary: String,
    val actorName: String? = null,
    val deviceName: String? = null,
    val timestampMs: Long,
)

/** Active or pending workspace invite metadata (never stores the `#s=` secret). */
internal data class E2eeInviteRecord(
    val inviteId: String,
    val role: String,
    val createdByName: String? = null,
    val createdAtMs: Long? = null,
    val expiresAtMs: Long? = null,
    val status: String = "pending",
)

/** Ephemeral `#s=` invite payload held strictly in memory until copied or dismissed. */
internal class E2eeCreatedInvite(
    val inviteId: String,
    urlChars: CharArray,
) : AutoCloseable {
    private val secretBuffer = SensitiveCharBuffer(urlChars)

    val isCleared: Boolean get() = secretBuffer.isCleared

    fun copyUrlString(): String = String(secretBuffer.borrow())

    override fun close() {
        secretBuffer.close()
    }

    override fun toString(): String = "E2eeCreatedInvite(inviteId=$inviteId, link=<redacted>, cleared=$isCleared)"
}

/** Workspace-wide Machine Sharing v4 default access mode. */
internal enum class MachineSharingAccessMode(val wire: String) {
    PRIVATE("private"),
    WORKSPACE_MEMBERS("workspace_members"),
    SELECTED_MACHINES("selected_machines"),
    ;

    companion object {
        fun fromWire(raw: String?): MachineSharingAccessMode = when (raw?.trim()?.lowercase()) {
            "workspace_members", "team", "shared" -> WORKSPACE_MEMBERS
            "selected_machines", "custom" -> SELECTED_MACHINES
            else -> PRIVATE
        }
    }
}

internal data class MachineSharingRule(
    val machineId: String,
    val machineName: String,
    val sharedWithWorkspace: Boolean,
    val allowAgentExecution: Boolean = true,
)

/** v4 Machine Sharing policy document synced with the E2EE runtime. */
internal data class E2eeMachineSharingPolicy(
    val version: Int = POLICY_VERSION_V4,
    val workspaceId: String,
    val defaultAccess: MachineSharingAccessMode,
    val autoShareNewMachines: Boolean,
    val allowMemberMachineCreation: Boolean,
    val machineRules: List<MachineSharingRule>,
    val updatedAtMs: Long? = null,
) {
    companion object {
        const val POLICY_VERSION_V4 = 4
    }
}

internal data class E2eeMachineSharingPolicyUpdate(
    val version: Int = E2eeMachineSharingPolicy.POLICY_VERSION_V4,
    val defaultAccess: MachineSharingAccessMode,
    val autoShareNewMachines: Boolean,
    val allowMemberMachineCreation: Boolean,
    val machineRules: List<MachineSharingRule>,
)

/**
 * Extended E2EE operations consumed by T15-PR3 UI modules without breaking existing
 * [app.lody.android.e2ee.E2eeCommandGateway] implementors.
 */
internal interface E2eeExtendedGateway {
    suspend fun listRecoveryPasskeys(workspaceId: String?): List<E2eePasskeyVaultItem>
    suspend fun addRecoveryPasskey(workspaceId: String?, label: String?, credentialId: String, prfFirst: ByteArray)
    suspend fun removeRecoveryPasskey(workspaceId: String?, credentialId: String)
    suspend fun exportRecoveryFile(workspaceId: String?): ByteArray
    suspend fun listSecurityEvents(workspaceId: String?): List<E2eeSecurityEventItem>
    suspend fun listPendingInvites(workspaceId: String): List<E2eeInviteRecord>
    suspend fun createInviteLink(workspaceId: String, role: String): E2eeCreatedInvite
    suspend fun revokeInvite(workspaceId: String, inviteId: String)
    suspend fun verifySafetyNumber(workspaceId: String, peerId: String?, deviceId: String?, safetyNumber: String): Boolean
    suspend fun submitMachineOfferCode(workspaceId: String, offerCode: String): E2eeMachineOffer
    suspend fun getMachineSharingPolicy(workspaceId: String): E2eeMachineSharingPolicy
    suspend fun updateMachineSharingPolicy(
        workspaceId: String,
        update: E2eeMachineSharingPolicyUpdate,
    ): E2eeMachineSharingPolicy
    suspend fun getLedgerHistory(workspaceId: String): E2eeLedgerHistorySnapshot? = null
    suspend fun auditLedgerHistory(workspaceId: String): E2eeLedgerHistorySnapshot =
        throw app.lody.android.e2ee.E2eeCommandFailure("e2ee_ledger_audit_unavailable")
}
