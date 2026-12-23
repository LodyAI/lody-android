package app.lody.android.e2ee.gate

import app.lody.android.e2ee.E2eeWorkspaceState
import app.lody.android.e2ee.E2eeWorkspaceStateKind
import app.lody.android.runtime.rust.RecoveryBackupSupport
import java.text.DateFormat
import java.util.Date

/**
 * Redaction utilities ensuring `#s=` invite ciphertexts, 28-character Crockford pairing codes,
 * and safety numbers are never emitted in logs, error summaries, or exception messages.
 */
object E2eeRedaction {
    private val fragmentSecretRegex = Regex("(?i)([#&?])(s|secret|code|offer|e2ee)=[^&#\\s]+")
    private val pairUriRegex = Regex("(?i)lody://pair/[^?#\\s]+")
    private val crockfordCodeRegex = Regex("(?i)\\b[0-9a-hjkmnp-tv-z]{4}(?:[-\\s]?[0-9a-hjkmnp-tv-z]{4}){6}\\b")
    private val safetyDigitsRegex = Regex("\\b\\d{5}(?:\\s+\\d{5})+\\b")
    private val longTokenRegex = Regex("[A-Za-z0-9_-]{32,}")

    /** Strips sensitive fragment secrets, pairing codes, and long opaque tokens from URIs or error text. */
    fun sanitize(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        var cleaned = trimmed
            .replace(pairUriRegex, "lody://pair/<redacted>")
            .replace(fragmentSecretRegex, "$1$2=<redacted>")
            .replace(crockfordCodeRegex, "<redacted>")
            .replace(safetyDigitsRegex, "<redacted>")
            .replace(longTokenRegex, "<redacted>")
        if (cleaned.length > 240) {
            cleaned = cleaned.take(240).trimEnd() + "…"
        }
        return cleaned
    }

    /** Formats a safety number into readable groups for visual comparison without persisting or logging it. */
    fun formatSafetyNumber(raw: String?): String? {
        val cleaned = raw?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() } ?: return null
        if (' ' in cleaned) return cleaned
        return if (cleaned.length > 5 && cleaned.all { it.isDigit() }) {
            cleaned.chunked(5).joinToString(" ")
        } else {
            cleaned
        }
    }
}

enum class E2eeGateTone {
    Neutral,
    Accent,
    Info,
    Warning,
    Danger,
    Success,
}

enum class E2eeGateReason {
    DEVICE_REVOKED,
    MEMBER_REMOVED,
    USER_LOCKED,
    ACCOUNT_CHANGED,
    CHECKPOINT_REPLACED,
    PENDING_WIPE,
    SEALING_HELD,
    NETWORK_ERROR,
    PIN_MISMATCH,
    UPGRADE_REQUIRED,
    RUNTIME_UNAVAILABLE,
    UNKNOWN,
    ;

    companion object {
        fun fromCode(raw: String?): E2eeGateReason? {
            val normalized = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return when (normalized) {
                "device_revoked", "revoked" -> DEVICE_REVOKED
                "member_removed" -> MEMBER_REMOVED
                "user_locked", "locked", "manual" -> USER_LOCKED
                "account_changed" -> ACCOUNT_CHANGED
                "checkpoint_replace", "checkpoint_replaced" -> CHECKPOINT_REPLACED
                "pending_wipe" -> PENDING_WIPE
                "sealing_held" -> SEALING_HELD
                "network_error", "network_unavailable", "offline", "timeout", "unavailable" -> NETWORK_ERROR
                "pin_mismatch", "pin_rejected", "genesis_mismatch" -> PIN_MISMATCH
                "upgrade_required", "upgrade_blocked", "unsupported_version", "protocol_mismatch" -> UPGRADE_REQUIRED
                "e2ee_runtime_unavailable", "runtime_unavailable", "rust_native_unavailable" -> RUNTIME_UNAVAILABLE
                else -> UNKNOWN
            }
        }
    }
}

enum class E2eeGateAction {
    UnlockWithRecovery,
    PairDevice,
    ReplaceCheckpoint,
    OpenStore,
    Retry,
}

/**
 * Pure UI projection for [E2eeGateStateView] covering all 8 [E2eeWorkspaceStateKind] values.
 */
data class E2eeGateUiModel(
    val workspaceId: String,
    val kind: E2eeWorkspaceStateKind,
    val tone: E2eeGateTone,
    val allowsContent: Boolean,
    val showSafetyNumber: Boolean,
    val safetyNumberFormatted: String?,
    val reasonCode: E2eeGateReason?,
    val sanitizedReason: String?,
    val requiredAtFormatted: String?,
    val primaryAction: E2eeGateAction?,
    val secondaryActions: List<E2eeGateAction>,
) {
    override fun toString(): String =
        "E2eeGateUiModel(workspaceId=$workspaceId, kind=$kind, tone=$tone, allowsContent=$allowsContent, hasSafetyNumber=${safetyNumberFormatted != null}, reasonCode=$reasonCode, primaryAction=$primaryAction)"
}

object E2eeGateMapper {
    fun map(
        state: E2eeWorkspaceState,
        todayContext: Boolean = false,
    ): E2eeGateUiModel {
        // Hidden while recovery cannot restore keys; Retry still reopens with keys this device holds.
        val recovery = E2eeGateAction.UnlockWithRecovery.takeIf { RecoveryBackupSupport.isAvailable }
        val reasonCode = E2eeGateReason.fromCode(state.reason)
        // Never surface raw/unknown native error text to the UI; only keep known mapped codes.
        val sanitizedReason = if (reasonCode != null && reasonCode != E2eeGateReason.UNKNOWN) {
            E2eeRedaction.sanitize(state.reason)
        } else {
            null
        }
        val safetyFormatted = E2eeRedaction.formatSafetyNumber(state.safetyNumber)
        val requiredAt = state.requiredAtMs?.takeIf { it > 0L }?.let { ms ->
            runCatching { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms)) }.getOrNull()
        }

        return when (state.kind) {
            E2eeWorkspaceStateKind.LOCKED -> E2eeGateUiModel(
                workspaceId = state.workspaceId,
                kind = state.kind,
                tone = E2eeGateTone.Accent,
                allowsContent = false,
                showSafetyNumber = false,
                safetyNumberFormatted = null,
                reasonCode = reasonCode,
                sanitizedReason = sanitizedReason,
                requiredAtFormatted = null,
                primaryAction = recovery ?: E2eeGateAction.PairDevice,
                secondaryActions = listOf(if (recovery != null) E2eeGateAction.PairDevice else E2eeGateAction.Retry),
            )

            E2eeWorkspaceStateKind.AWAITING_APPROVAL -> E2eeGateUiModel(
                workspaceId = state.workspaceId,
                kind = state.kind,
                tone = E2eeGateTone.Warning,
                allowsContent = false,
                showSafetyNumber = safetyFormatted != null,
                safetyNumberFormatted = safetyFormatted,
                reasonCode = reasonCode,
                sanitizedReason = sanitizedReason,
                requiredAtFormatted = null,
                primaryAction = E2eeGateAction.PairDevice,
                secondaryActions = listOf(E2eeGateAction.Retry),
            )

            E2eeWorkspaceStateKind.AWAITING_KEYS -> E2eeGateUiModel(
                workspaceId = state.workspaceId,
                kind = state.kind,
                tone = E2eeGateTone.Info,
                allowsContent = false,
                showSafetyNumber = false,
                safetyNumberFormatted = null,
                reasonCode = reasonCode,
                sanitizedReason = sanitizedReason,
                requiredAtFormatted = null,
                primaryAction = E2eeGateAction.Retry,
                secondaryActions = listOfNotNull(recovery, E2eeGateAction.PairDevice),
            )

            E2eeWorkspaceStateKind.REVOKED -> E2eeGateUiModel(
                workspaceId = state.workspaceId,
                kind = state.kind,
                tone = E2eeGateTone.Danger,
                allowsContent = false,
                showSafetyNumber = false,
                safetyNumberFormatted = null,
                reasonCode = reasonCode,
                sanitizedReason = sanitizedReason,
                requiredAtFormatted = null,
                primaryAction = E2eeGateAction.ReplaceCheckpoint,
                secondaryActions = listOfNotNull(recovery),
            )

            E2eeWorkspaceStateKind.UPGRADE_REQUIRED -> E2eeGateUiModel(
                workspaceId = state.workspaceId,
                kind = state.kind,
                tone = E2eeGateTone.Warning,
                allowsContent = false,
                showSafetyNumber = false,
                safetyNumberFormatted = null,
                reasonCode = reasonCode,
                sanitizedReason = sanitizedReason,
                requiredAtFormatted = requiredAt,
                primaryAction = E2eeGateAction.OpenStore,
                secondaryActions = emptyList(),
            )

            E2eeWorkspaceStateKind.ERROR -> E2eeGateUiModel(
                workspaceId = state.workspaceId,
                kind = state.kind,
                tone = E2eeGateTone.Danger,
                allowsContent = false,
                showSafetyNumber = false,
                safetyNumberFormatted = null,
                reasonCode = reasonCode,
                sanitizedReason = sanitizedReason,
                requiredAtFormatted = null,
                primaryAction = E2eeGateAction.Retry,
                secondaryActions = listOfNotNull(recovery, E2eeGateAction.PairDevice),
            )

            E2eeWorkspaceStateKind.READY -> E2eeGateUiModel(
                workspaceId = state.workspaceId,
                kind = state.kind,
                tone = if (todayContext) E2eeGateTone.Neutral else E2eeGateTone.Success,
                allowsContent = !todayContext,
                showSafetyNumber = false,
                safetyNumberFormatted = null,
                reasonCode = null,
                sanitizedReason = null,
                requiredAtFormatted = null,
                primaryAction = null,
                secondaryActions = emptyList(),
            )

            E2eeWorkspaceStateKind.PLAINTEXT -> E2eeGateUiModel(
                workspaceId = state.workspaceId,
                kind = state.kind,
                tone = E2eeGateTone.Neutral,
                allowsContent = true,
                showSafetyNumber = false,
                safetyNumberFormatted = null,
                reasonCode = null,
                sanitizedReason = null,
                requiredAtFormatted = null,
                primaryAction = null,
                secondaryActions = emptyList(),
            )
        }
    }
}
