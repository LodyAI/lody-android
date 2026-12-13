package app.lody.android.cloud

import app.lody.android.diagnostics.DiagnosticsStore

/**
 * Firebase has one device-wide batch and one send/delete decision per process. Keep SDK
 * auto-upload off permanently. Only release a previous batch after a fresh preference
 * check for its owner. A logout or opt-out disqualifies this whole process's next report.
 * Called on the application main dispatcher, including the SDK completion listener.
 */
internal class CrashReports(
    private val previousOwner: String?,
    private val verifiedAccount: () -> String?,
    private val storeOwner: (String?) -> Unit,
    private val send: () -> Unit,
    private val discard: () -> Unit,
    private val context: (Boolean) -> Unit,
) {
    private var pending: Boolean? = null
    private var owner: String? = null
    private var closed = false
    private var decided = false
    private var foreground = false

    val needsPreference: Boolean get() = !closed && !decided

    fun onPending(available: Boolean) {
        pending = available
        decide()
    }

    fun onPreference(accountId: String, enabled: Boolean) {
        if (closed) return
        val key = DiagnosticsStore.correlation(accountId)
        if (!enabled || (owner != null && owner != key) || (previousOwner != null && previousOwner != key)) {
            revoke()
            return
        }
        owner = key
        decide()
    }

    fun onForeground(active: Boolean) {
        foreground = active
        if (decided && !closed) runCatching { context(active) }
    }

    fun clearAccount() {
        // Fresh sign-in also clears an empty credential store before installing the first account.
        if (owner != null || previousOwner != null) revoke()
    }

    private fun revoke() {
        closed = true
        owner = null
        runCatching { storeOwner(null) }
        decide()
    }

    private fun decide() {
        val available = pending ?: return
        if (decided) return
        if (closed || (available && previousOwner == null)) {
            // Deletion is asynchronous. Never relabel an unowned batch as the next user's.
            closed = true
            decided = true
            if (available) runCatching { discard() }
            return
        }
        val verifiedOwner = owner ?: return
        // Firebase may finish scanning after account teardown started, while the UI still
        // displays the previous profile. Recheck the credential-backed identity at handoff.
        if (verifiedAccount()?.let(DiagnosticsStore::correlation) != verifiedOwner) {
            revoke()
            return
        }
        decided = true
        runCatching {
            storeOwner(verifiedOwner)
            if (available) send()
            context(foreground)
        }
    }
}
