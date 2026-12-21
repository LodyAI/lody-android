package app.lody.android.e2ee.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.lody.android.R

/**
 * Localized text for a recorded E2EE security event, chosen at render time from its [kind].
 * The stored [E2eeSecurityEventItem.summary] stays as recorded (English diagnostics, or whatever
 * the runtime reported) and is shown verbatim for kinds this table does not know.
 */
internal data class E2eeSecurityEventText(@StringRes val res: Int, val arg: String? = null) {
    companion object {
        private val Simple = mapOf(
            "pair_initiated" to R.string.e2ee_event_pair_initiated,
            "vault_created" to R.string.e2ee_event_vault_created,
            "device_approved" to R.string.e2ee_event_device_approved,
            "device_rejected" to R.string.e2ee_event_device_rejected,
            "member_admitted" to R.string.e2ee_event_member_admitted,
            "epoch_rotated" to R.string.e2ee_event_epoch_rotated,
            "machine_rejected" to R.string.e2ee_event_machine_rejected,
            "workspace_locked" to R.string.e2ee_event_workspace_locked,
            "invite_accepted" to R.string.e2ee_event_invite_accepted,
            "group_created" to R.string.e2ee_event_group_created,
            "passkey_added" to R.string.e2ee_event_passkey_added,
            "passkey_removed" to R.string.e2ee_event_passkey_removed,
            "recovery_file_exported" to R.string.e2ee_event_recovery_file_exported,
            "invite_created" to R.string.e2ee_event_invite_created,
            "invite_revoked" to R.string.e2ee_event_invite_revoked,
            "safety_verified" to R.string.e2ee_event_safety_verified,
            "sharing_policy_updated" to R.string.e2ee_event_sharing_policy_updated,
        )

        /** The short id a summary such as `Device revoked (1a2b3c4d)` ends with. */
        private val TrailingId = Regex("""\(([^()\s]+)\)\s*$""")

        fun of(kind: String, summary: String): E2eeSecurityEventText? {
            Simple[kind]?.let { return E2eeSecurityEventText(it) }
            return when (kind) {
                "vault_unlocked" -> E2eeSecurityEventText(
                    when {
                        summary.contains("passkey", ignoreCase = true) -> R.string.e2ee_event_vault_unlocked_passkey
                        summary.contains("recovery file", ignoreCase = true) -> R.string.e2ee_event_vault_unlocked_file
                        summary.contains("password", ignoreCase = true) -> R.string.e2ee_event_vault_unlocked_password
                        else -> R.string.e2ee_event_vault_unlocked
                    },
                )
                "device_revoked" -> withId(summary, R.string.e2ee_event_device_revoked_id, R.string.e2ee_event_device_revoked)
                "member_removed" -> withId(summary, R.string.e2ee_event_member_removed_id, R.string.e2ee_event_member_removed)
                else -> null
            }
        }

        private fun withId(summary: String, @StringRes withId: Int, @StringRes plain: Int): E2eeSecurityEventText =
            TrailingId.find(summary)?.groupValues?.get(1)?.let { E2eeSecurityEventText(withId, it) }
                ?: E2eeSecurityEventText(plain)
    }
}

@Composable
internal fun E2eeSecurityEventItem.localizedSummary(): String {
    val text = E2eeSecurityEventText.of(kind, summary) ?: return summary
    return if (text.arg != null) stringResource(text.res, text.arg) else stringResource(text.res)
}
