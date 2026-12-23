package app.lody.android.runtime.rust

import org.junit.rules.ExternalResource

/** Turns recovery backup on for tests of the hidden feature; restores the shipped default after. */
class RecoveryBackupRule : ExternalResource() {
    override fun before() {
        RecoveryBackupSupport.availableOverride = true
    }

    override fun after() = useShippedDefault()

    fun useShippedDefault() {
        RecoveryBackupSupport.availableOverride = null
    }
}
