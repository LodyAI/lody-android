package app.lody.android.auth

import app.lody.android.BackendEnvironment
import dev.convex.android.AuthTokenProvider
import dev.convex.android.MobileConvexClient
import dev.convex.android.QuerySubscriber
import dev.convex.android.SubscriptionHandle
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*

internal val membershipQueries = listOf("auth:getMyWorkspaceMembershipFingerprint", "e2eeMembers:workspaces")

/** One authenticated socket per foreground account, independent of the selected workspace. */
internal fun workspaceMembershipChanges(jwt: suspend () -> String): Flow<Unit> =
    LoopbackMembershipSocket.changes(BackendEnvironment.convex, jwt)?.flowOn(Dispatchers.IO)
        ?: sdkMembershipChanges(jwt)

private fun sdkMembershipChanges(jwt: suspend () -> String): Flow<Unit> = callbackFlow {
    val client = MobileConvexClient(BackendEnvironment.convex, "lody-android-0.9.0", null)
    val handles = mutableListOf<SubscriptionHandle>()
    try {
        val owner = coroutineContext.job
        client.setAuthCallback(object : AuthTokenProvider {
            override suspend fun fetchToken(forceRefresh: Boolean): String? {
                if (!owner.isActive) return null
                return try { jwt().takeIf { owner.isActive } }
                catch (_: Exception) {
                    close(AuthFailure("workspace_subscription_auth"))
                    null
                }
            }
        })
        // Each initial result also reconciles changes missed while backgrounded. Query data
        // is only an invalidation signal. The existing account reader handles admission.
        for (path in membershipQueries) {
            handles += client.subscribe(path, emptyMap(), object : QuerySubscriber {
                override fun onUpdate(value: String) {
                    if (value != "null") trySend(Unit)
                }
                override fun onError(message: String, value: String?) {
                    close(AuthFailure("workspace_subscription_failed"))
                }
            })
        }
        awaitClose()
    } finally {
        handles.forEach { it.cancel(); it.close() }
        client.close()
    }
}.conflate().flowOn(Dispatchers.IO)
