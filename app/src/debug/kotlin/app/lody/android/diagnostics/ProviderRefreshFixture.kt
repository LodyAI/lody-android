package app.lody.android.diagnostics

import app.lody.android.runtime.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow

/** Offline probe events, slow enough to inspect the production refresh controls between models. */
internal class ProviderRefreshFixture {
    val progress = MutableSharedFlow<RuntimeEvent.ProviderRefreshProgress>()
    var refreshed = false
        private set

    suspend fun run(machineId: String, id: String): ProviderProbe {
        val models = listOf("GPT-5.4", "GPT-5.4 mini", "GPT-5.3-Codex")
        models.forEachIndexed { index, model ->
            progress.emit(RuntimeEvent.ProviderRefreshProgress(machineId, id, model, index + 1, models.size))
            delay(2500)
        }
        refreshed = true
        return ProviderProbe(true, false, ProviderCapabilities(models = models.map { ProviderChoice(it, it) }))
    }
}
