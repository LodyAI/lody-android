package app.lody.android.runtime.rust

import androidx.annotation.VisibleForTesting

/**
 * The one switch for recovery backup on Android: creating, changing, exporting or unlocking a
 * Recovery Vault, and creating an encrypted workspace, which requires a backup.
 *
 * OFF until [RustCloudRuntime] stores the workspace keys in the vault and restores them from it.
 * A vault without those keys is not a backup, so the runtime, the state holders and the screens all
 * refuse with [UNAVAILABLE_CODE] instead of reporting one. Opening a workspace this device already
 * belongs to and device pairing do not depend on it.
 */
internal object RecoveryBackupSupport {
    const val UNAVAILABLE_CODE = "e2ee_recovery_backup_unavailable"

    private const val AVAILABLE = false

    @Volatile
    @VisibleForTesting
    internal var availableOverride: Boolean? = null

    val isAvailable: Boolean get() = availableOverride ?: AVAILABLE
}
