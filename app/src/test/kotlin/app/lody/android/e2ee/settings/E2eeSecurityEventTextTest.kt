package app.lody.android.e2ee.settings

import app.lody.android.R
import org.junit.Assert.*
import org.junit.Test

class E2eeSecurityEventTextTest {
    @Test fun knownKindsMapToResourcesRegardlessOfStoredText() {
        assertEquals(E2eeSecurityEventText(R.string.e2ee_event_pair_initiated), E2eeSecurityEventText.of("pair_initiated", "Device pairing started"))
        assertEquals(E2eeSecurityEventText(R.string.e2ee_event_epoch_rotated), E2eeSecurityEventText.of("epoch_rotated", ""))
        // A lock records its reason code as the summary; the row still reads as a localized lock.
        assertEquals(E2eeSecurityEventText(R.string.e2ee_event_workspace_locked), E2eeSecurityEventText.of("workspace_locked", "account_changed"))
        assertEquals(E2eeSecurityEventText(R.string.e2ee_event_sharing_policy_updated), E2eeSecurityEventText.of("sharing_policy_updated", "x"))
    }

    @Test fun vaultUnlockKeepsTheMethod() {
        assertEquals(R.string.e2ee_event_vault_unlocked_passkey, E2eeSecurityEventText.of("vault_unlocked", "Vault unlocked with passkey")?.res)
        assertEquals(R.string.e2ee_event_vault_unlocked_file, E2eeSecurityEventText.of("vault_unlocked", "Vault unlocked with recovery file")?.res)
        assertEquals(R.string.e2ee_event_vault_unlocked_password, E2eeSecurityEventText.of("vault_unlocked", "Vault unlocked with password")?.res)
        assertEquals(R.string.e2ee_event_vault_unlocked, E2eeSecurityEventText.of("vault_unlocked", "")?.res)
    }

    @Test fun revocationsCarryTheShortIdWhenRecorded() {
        assertEquals(E2eeSecurityEventText(R.string.e2ee_event_device_revoked_id, "1a2b3c4d"), E2eeSecurityEventText.of("device_revoked", "Device revoked (1a2b3c4d)"))
        assertEquals(E2eeSecurityEventText(R.string.e2ee_event_member_removed_id, "user1234"), E2eeSecurityEventText.of("member_removed", "Member removed (user1234)"))
        assertEquals(E2eeSecurityEventText(R.string.e2ee_event_device_revoked), E2eeSecurityEventText.of("device_revoked", "Device revoked"))
    }

    @Test fun unknownKindsFallBackToTheStoredSummary() {
        assertNull(E2eeSecurityEventText.of("event", "Something the runtime reported"))
        assertNull(E2eeSecurityEventText.of("future_kind", "Future"))
    }
}
