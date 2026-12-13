package app.lody.android.cloud

import app.lody.android.BackendEnvironment
import app.lody.android.auth.AccountController
import app.lody.android.auth.AuthFailure
import app.lody.android.auth.Credential
import app.lody.android.chat.GitHubHttp
import app.lody.android.chat.GitHubHttpClient
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal enum class MachinePairingStatus {
    Pending, Claimed, Registered, Cancelled, Expired;

    val active: Boolean get() = this == Pending || this == Claimed

    companion object {
        fun parse(value: String): MachinePairingStatus? = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

// Keep the credential out of the object's string representation.
internal class MachinePairingRequest(val id: String, val expiresAt: Long, val token: String?)

internal data class MachinePairingUpdate(val status: MachinePairingStatus, val expiresAt: Long? = null)

internal class MachinePairingCloud(
    private val convex: ConvexCloud,
    private val http: GitHubHttp = GitHubHttpClient(retryOnConnectionFailure = false),
) {
    suspend fun create(credential: Credential, workspaceId: String): MachinePairingRequest {
        val (status, body) = http.request(
            "POST", "${BackendEnvironment.site}/api/cli/machine-pairing/create",
            credential.token, JSONObject().put("workspaceId", workspaceId),
        )
        if (status !in 200..299) throw AuthFailure("machine_pairing_create_failed")
        val response = JSONObject(body)
        val request = response.getJSONObject("request")
        val id = (request.opt("id") as? String)?.takeIf { it.isNotBlank() }
            ?: throw AuthFailure("invalid_machine_pairing_request")
        return MachinePairingRequest(id, request.optLong("expiresAt"), response.opt("token") as? String)
    }

    suspend fun status(credential: Credential, requestId: String): MachinePairingUpdate? {
        val value = convex.queryValue(credential, "machinePairing:getRequest", args(requestId))
        return when {
            value === JSONObject.NULL -> MachinePairingUpdate(MachinePairingStatus.Expired)
            value is JSONObject -> MachinePairingStatus.parse(value.optString("status"))?.let {
                MachinePairingUpdate(it, value.optLong("expiresAt").takeIf { time -> time > 0 })
            }
            else -> null
        }
    }

    suspend fun cancel(credential: Credential, requestId: String) {
        convex.mutation(credential, "machinePairing:cancelRequest", args(requestId))
    }

    private fun args(requestId: String) = JSONObject().put("requestId", requestId)
}

/** The stable channel used by the Android onboarding installer. */
internal const val ONBOARDING_INSTALL_COMMAND = "curl -fsSL 'https://api.lody.ai/install.sh' | sh -s -- --channel 'stable'"

internal fun pairingInstallCommand(token: String?): String? {
    if (token.isNullOrEmpty() || token.any { it < ' ' || it == '\u007f' }) return null
    return "$ONBOARDING_INSTALL_COMMAND --auth '${token.replace("'", "'\"'\"'")}'"
}

internal sealed interface MachinePairingState {
    data object Loading : MachinePairingState
    data object Fallback : MachinePairingState
    class Waiting(val command: String, val expiresAt: Long) : MachinePairingState
    data object Claimed : MachinePairingState
    data object Connected : MachinePairingState
    data object Expired : MachinePairingState
}

/** One request per collection. Its account/workspace owner controls cancellation. */
internal class MachinePairing(
    private val account: AccountController,
    private val cloud: MachinePairingCloud,
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun connect(scope: RuntimeScope, awaitVisible: suspend () -> Unit = {}): Flow<MachinePairingState> = flow {
        var owner: Credential? = null
        var request: MachinePairingRequest? = null
        var status = MachinePairingStatus.Pending
        try {
            try {
                account.withVerifiedAccount(scope) { credential ->
                    owner = credential
                    // Finish the bounded, non-retried POST so cancellation can revoke the exact
                    // request even if creation finishes after the account changes.
                    withContext(NonCancellable) {
                        request = cloud.create(credential, scope.workspaceId)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emit(MachinePairingState.Fallback)
                return@flow
            }
            val created = checkNotNull(request)
            val command = pairingInstallCommand(created.token)
            if (command == null || created.expiresAt <= 0) {
                emit(MachinePairingState.Fallback)
                return@flow
            }
            var expiresAt = created.expiresAt
            if (expiresAt > now()) emit(MachinePairingState.Waiting(command, expiresAt))

            // Convex's public query is polled only while this request is active and visible.
            while (status.active) {
                val remaining = expiresAt - now()
                if (remaining <= 0) break
                val next = try {
                    withTimeoutOrNull(remaining) {
                        awaitVisible()
                        // The wall-clock deadline can pass while Android is asleep.
                        if (now() >= expiresAt) return@withTimeoutOrNull null
                        account.withVerifiedAccount(scope) { cloud.status(it, created.id) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: AuthFailure) {
                    break
                } catch (_: Exception) {
                    null // A temporary read failure leaves the last known state in place.
                }
                if (next != null) {
                    val deadline = next.expiresAt ?: expiresAt
                    val changed = next.status != status || deadline != expiresAt
                    expiresAt = deadline
                    status = next.status
                    if (changed) when (status) {
                        MachinePairingStatus.Pending -> if (expiresAt > now()) emit(MachinePairingState.Waiting(command, expiresAt))
                        MachinePairingStatus.Claimed -> emit(MachinePairingState.Claimed)
                        MachinePairingStatus.Registered -> emit(MachinePairingState.Connected)
                        MachinePairingStatus.Cancelled, MachinePairingStatus.Expired -> emit(MachinePairingState.Expired)
                    }
                }
                if (status.active) {
                    delay((expiresAt - now()).coerceIn(0, POLL_INTERVAL_MS))
                }
            }
            if (status.active) emit(MachinePairingState.Expired)
        } finally {
            val openRequest = request
            val requestOwner = owner
            if (status.active && openRequest != null && requestOwner != null) {
                withContext(NonCancellable) {
                    // Use the original owner's credential after a workspace/account switch.
                    // The server also expires requests that cannot be reached at dismissal.
                    withTimeoutOrNull(5_000) {
                        try {
                            cloud.cancel(requestOwner, openRequest.id)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            Unit
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 2_000L
    }
}
