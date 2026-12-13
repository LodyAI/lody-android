package app.lody.android.create

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.runtime.AgentProviders
import app.lody.android.runtime.CreationAgent
import app.lody.android.runtime.CreationOptions
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException

/**
 * New chat's "Refresh <agent>": the selected agent's capabilities refreshed on its computer
 * through Settings › Agents' path (every model's options), one at a time and never replayed.
 * The page then reads its options again so model, mode and reasoning reflect the result.
 */
internal class CreationAgentRefresh(private val service: CreationService, private val scope: RuntimeScope) {
    sealed interface Outcome {
        val agentId: String
        data class Done(override val agentId: String) : Outcome
        data class AuthRequired(override val agentId: String) : Outcome
        /** [code] is a runtime fault code, shown through Settings' provider error text. */
        data class Failed(override val agentId: String, val code: String) : Outcome
    }

    /** The agent being refreshed; set until its options were read again. */
    var running by mutableStateOf<CreationAgent?>(null); private set
    var progress by mutableStateOf<RuntimeEvent.ProviderRefreshProgress?>(null); private set
    var outcome by mutableStateOf<Outcome?>(null); private set

    fun onProgress(frame: RuntimeEvent.ProviderRefreshProgress) {
        val agent = running ?: return
        if (frame.machineId == agent.machineId && frame.id == agent.id) progress = frame
    }

    /** Returns fresh options after a successful refresh; null when refused, failed or already running. */
    suspend fun refresh(agent: CreationAgent): CreationOptions? {
        if (running != null) return null
        running = agent; progress = null; outcome = null
        try {
            val result = try { service.refreshAgent(scope, agent.machineId, agent.id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                outcome = Outcome.Failed(agent.id, (failure as? app.lody.android.runtime.RuntimeException)?.fault?.code ?: "provider_refresh_failed")
                return null
            }
            outcome = when {
                result.authRequired -> Outcome.AuthRequired(agent.id)
                !result.success -> Outcome.Failed(agent.id, "provider_refresh_failed")
                else -> Outcome.Done(agent.id)
            }
            if (outcome !is Outcome.Done) return null
            // The stream event follows on its own; read now so the form changes without waiting.
            return try { service.options(scope, null).takeIf { it.availability == "online" } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        } finally {
            running = null; progress = null
        }
    }

    companion object {
        /** Agents the account may refresh on [machineId]: Settings' conditions for the refresh button. */
        fun refreshable(list: AgentProviders, machineId: String): Set<String> {
            val machine = list.machines.firstOrNull { it.id == machineId }?.takeIf { it.canManage } ?: return emptySet()
            return list.providers.filter { it.machineId == machine.id && !it.readOnly && !it.needsReview }.map { it.id }.toSet()
        }
    }
}
