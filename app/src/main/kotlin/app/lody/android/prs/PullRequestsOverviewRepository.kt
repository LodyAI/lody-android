package app.lody.android.prs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.lody.android.auth.AccountController
import app.lody.android.auth.AuthFailure
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.chat.GitHubPullRequestWrites
import app.lody.android.chat.GitHubWriteFailure
import app.lody.android.create.GitHubBranches
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.GitHostPullRequestSummary
import app.lody.android.runtime.GitHostsAction
import app.lody.android.runtime.GitHostsOutcome
import app.lody.android.runtime.ReadBackoffPolicy
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeException
import app.lody.android.runtime.RuntimeOwner
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.retryRead
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

internal interface PullRequestsOverviewBackend {
    suspend fun listHostedRepos(scope: RuntimeScope): List<String>
    suspend fun fetchHostedPrs(scope: RuntimeScope, repo: String, states: PrOverviewStateFilter): List<RemotePrSummary>
    suspend fun fetchPublicPrs(scope: RuntimeScope, repo: String, states: PrOverviewStateFilter): List<RemotePrSummary>
    suspend fun gitHosts(scope: RuntimeScope, action: GitHostsAction): GitHostsOutcome
    suspend fun archiveSession(scope: RuntimeScope, sessionId: String)
}

internal class LivePullRequestsOverviewBackend(
    private val account: AccountController,
    private val runtimeOwner: RuntimeOwner,
    private val writes: GitHubPullRequestWrites = GitHubPullRequestWrites(),
    private val branches: GitHubBranches = GitHubBranches(),
) : PullRequestsOverviewBackend {
    override suspend fun listHostedRepos(scope: RuntimeScope): List<String> =
        account.withVerifiedAccount(scope) { cred ->
            branches.repositories(cred, scope.workspaceId).mapNotNull { it.repoFullName }
        }

    override suspend fun fetchHostedPrs(
        scope: RuntimeScope,
        repo: String,
        states: PrOverviewStateFilter,
    ): List<RemotePrSummary> = account.withVerifiedAccount(scope) { cred ->
        writes.fetchRepoPullRequests(cred, scope.workspaceId, repo, states, limit = 50)
    }

    override suspend fun fetchPublicPrs(
        scope: RuntimeScope,
        repo: String,
        states: PrOverviewStateFilter,
    ): List<RemotePrSummary> = account.withVerifiedAccount(scope) {
        writes.fetchPublicRepoPullRequests(repo, states, limit = 30)
    }

    override suspend fun gitHosts(scope: RuntimeScope, action: GitHostsAction): GitHostsOutcome =
        runtimeOwner.use(scope) { runtime ->
            (runtime.execute(RuntimeCommand.GitHosts(action)) as RuntimeResult.GitHosts).value
        }

    override suspend fun archiveSession(scope: RuntimeScope, sessionId: String) {
        runtimeOwner.use(scope) { runtime ->
            runtime.execute(RuntimeCommand.ArchiveSession(sessionId, true))
        }
    }
}

@Stable
internal class PullRequestsOverviewState(
    val scope: RuntimeScope,
    private val backend: PullRequestsOverviewBackend,
    private val backoffPolicy: ReadBackoffPolicy = ReadBackoffPolicy.TransientRead,
) {
    var filter by mutableStateOf(PrOverviewFilter())
    var groupMode by mutableStateOf(PrOverviewGroupMode.Repo)
    var sortMode by mutableStateOf(PrOverviewSortMode.Attention)

    var hostedRepos by mutableStateOf<List<String>>(emptyList())
        private set
    var hostedRepoKeys by mutableStateOf<Set<String>>(emptySet())
        private set
    var discoveredGitLabRepos by mutableStateOf<List<PrOverviewKnownRepo>>(emptyList())
        private set
    var remotePrs by mutableStateOf<List<RemotePrSummary>>(emptyList())
        private set
    var loadingRemote by mutableStateOf(false)
        private set
    var remoteError by mutableStateOf<String?>(null)
        private set
    var archivingKeys by mutableStateOf<Set<String>>(emptySet())
        private set

    private var generation = 0L
    private var lastFetchedSignature: String? = null
    private var activeRefreshJob: Job? = null

    /** Cancels any in-flight refresh and wipes plaintext-derived caches when mode degrades or locks. */
    fun clearRemoteForRestrictedMode() {
        generation++
        activeRefreshJob?.cancel()
        activeRefreshJob = null
        hostedRepos = emptyList()
        hostedRepoKeys = emptySet()
        discoveredGitLabRepos = emptyList()
        remotePrs = emptyList()
        loadingRemote = false
        remoteError = null
        lastFetchedSignature = null
    }

    suspend fun refreshRemote(
        mode: WorkspaceContentMode,
        e2eeUnlocked: Boolean,
        snapshot: CatalogSnapshot?,
        onlineMachineIds: Set<String>,
        sessionItems: List<PrOverviewItem>,
        force: Boolean = false,
    ) {
        if (mode == WorkspaceContentMode.UNKNOWN || (mode == WorkspaceContentMode.E2EE && !e2eeUnlocked)) {
            clearRemoteForRestrictedMode()
            return
        }
        if (mode != WorkspaceContentMode.PLAINTEXT && (hostedRepos.isNotEmpty() || hostedRepoKeys.isNotEmpty())) {
            hostedRepos = emptyList()
            hostedRepoKeys = emptySet()
        }
        val knownRepoKeys = (PullRequestsOverviewModel.knownRepos(snapshot).map { it.repoKey } + sessionItems.map { it.repoKey })
            .toSortedSet()
            .joinToString(",")
        val signature = "${scope.accountId}:${scope.workspaceId}|$mode|${filter.state.wire}|${filter.repoKey}|${onlineMachineIds.sorted().joinToString(",")}|$knownRepoKeys"
        if (!force && signature == lastFetchedSignature && !loadingRemote) return

        val ticket = ++generation
        val previousJob = activeRefreshJob
        activeRefreshJob = null
        previousJob?.cancel()
        loadingRemote = true
        remoteError = null
        try {
            val batch = coroutineScope {
                val job = async {
                    retryRead(policy = backoffPolicy) {
                        executeFetchBatch(
                            mode = mode,
                            e2eeUnlocked = e2eeUnlocked,
                            snapshot = snapshot,
                            onlineMachineIds = onlineMachineIds,
                            sessionItems = sessionItems,
                            selectedRepoKey = filter.repoKey,
                            requestedState = filter.state,
                        )
                    }
                }
                activeRefreshJob = job
                try {
                    job.await()
                } finally {
                    if (activeRefreshJob === job) activeRefreshJob = null
                }
            }
            if (ticket != generation) return
            hostedRepos = batch.hostedRepos
            hostedRepoKeys = batch.hostedRepos.mapTo(hashSetOf()) {
                PullRequestsOverviewModel.remoteRepoKey(
                    PrOverviewProvider.GitHub,
                    PullRequestsOverviewModel.DEFAULT_GITHUB_BASE_URL,
                    it,
                )
            }
            discoveredGitLabRepos = batch.discoveredGitLabRepos
            if (batch.prs.isNotEmpty() || batch.hadAnySuccess) {
                remotePrs = batch.prs
            }
            remoteError = batch.softError
            lastFetchedSignature = signature
        } catch (cancelled: CancellationException) {
            if (!currentCoroutineContext().isActive) throw cancelled
        } catch (_: AuthFailure) {
            if (ticket == generation) clearRemoteForRestrictedMode()
        } catch (error: Exception) {
            if (ticket != generation) return
            // Preserve previously loaded remotePrs on transient failure.
            remoteError = error.message?.takeIf { it.isNotBlank() } ?: "unavailable"
        } finally {
            if (ticket == generation) loadingRemote = false
        }
    }

    /** One-shot non-retried archive for all active conversations linked to a merged/closed PR. */
    suspend fun archiveActiveSessions(item: PrOverviewItem): Boolean {
        val activeIds = item.linkedSessions.filter { !it.isArchived }.map { it.sessionId }
        if (activeIds.isEmpty() || item.key in archivingKeys) return false
        archivingKeys = archivingKeys + item.key
        return try {
            var allOk = true
            for (sessionId in activeIds) {
                try {
                    backend.archiveSession(scope, sessionId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    allOk = false
                }
            }
            allOk
        } finally {
            archivingKeys = archivingKeys - item.key
        }
    }

    private data class FetchBatch(
        val hostedRepos: List<String>,
        val discoveredGitLabRepos: List<PrOverviewKnownRepo>,
        val prs: List<RemotePrSummary>,
        val hadAnySuccess: Boolean,
        val softError: String?,
    )

    private suspend fun executeFetchBatch(
        mode: WorkspaceContentMode,
        e2eeUnlocked: Boolean,
        snapshot: CatalogSnapshot?,
        onlineMachineIds: Set<String>,
        sessionItems: List<PrOverviewItem>,
        selectedRepoKey: String,
        requestedState: PrOverviewStateFilter,
    ): FetchBatch {
        val isPlaintext = mode == WorkspaceContentMode.PLAINTEXT
        val isEncrypted = mode == WorkspaceContentMode.E2EE && e2eeUnlocked

        var hosted = emptyList<String>()
        var hostedSettled = !isPlaintext
        if (isPlaintext) {
            try {
                hosted = backend.listHostedRepos(scope)
                hostedSettled = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (auth: AuthFailure) {
                throw auth
            } catch (_: Exception) {
                // Keep hostedSettled = false so private repos are never probed anonymously.
                hostedSettled = false
            }
        }

        val localRepoKeysByMachine = buildLocalRepoKeysByMachine(snapshot)
        val machineCandidates = mutableListOf<PrMachineCandidate>()
        val discoveredGitLab = mutableListOf<PrOverviewKnownRepo>()

        val machinesOutcome = try {
            backend.gitHosts(scope, GitHostsAction.MachinesOverview(includeEncrypted = isEncrypted))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

        val machines = machinesOutcome?.machines
        if (machines != null) {
            for (machine in machines) {
                if (!machine.online || !machine.prListSupported) continue
                if (isEncrypted && !machine.e2eeRemoteControl) continue
                machineCandidates += PrMachineCandidate(
                    machineId = machine.id,
                    canListGitHubPrs = isEncrypted && machine.e2eeRemoteControl,
                    canListGitLabMrs = true,
                    localRepoKeys = localRepoKeysByMachine[machine.id].orEmpty(),
                )
            }
            val firstGitLabMachine = machineCandidates.firstOrNull { it.canListGitLabMrs }
            if (firstGitLabMachine != null) {
                val reposOutcome = try {
                    backend.gitHosts(scope, GitHostsAction.ListRepos(firstGitLabMachine.machineId, perPage = 30))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                reposOutcome?.repos.orEmpty().forEach { repo ->
                    discoveredGitLab += PrOverviewKnownRepo(PrOverviewProvider.GitLab, repo.baseUrl, repo.repoPath)
                }
            }
        } else if (snapshot != null && onlineMachineIds.isNotEmpty()) {
            for (machineId in onlineMachineIds) {
                val owner = snapshot.machineOwners[machineId].orEmpty()
                if (owner != scope.accountId || owner.startsWith("svc_ws_")) continue
                val caps = snapshot.machineCapabilities[machineId].orEmpty()
                val gitHostV3 = (caps["gitHostControl"] ?: 0) >= 3
                val rpcV2 = (caps["rpcSecretV2"] ?: 0) >= 1
                val e2eeCtrl = (caps["e2eeRemoteControl"] ?: 0) >= 1
                if (isEncrypted && !(gitHostV3 && e2eeCtrl)) continue
                if (isPlaintext && !(gitHostV3 && rpcV2)) continue
                machineCandidates += PrMachineCandidate(
                    machineId = machineId,
                    canListGitHubPrs = isEncrypted && e2eeCtrl,
                    canListGitLabMrs = true,
                    localRepoKeys = localRepoKeysByMachine[machineId].orEmpty(),
                )
            }
        }

        val candidateRepos = mutableListOf<PrOverviewKnownRepo>()
        val preferredMachineByRepo = hashMapOf<String, String>()
        for (item in sessionItems) {
            candidateRepos += PrOverviewKnownRepo(item.provider, item.baseUrl, item.repoFullName)
            val machineId = item.primarySession?.machineId
            if (machineId != null && item.repoKey !in preferredMachineByRepo) {
                preferredMachineByRepo[item.repoKey] = machineId
            }
        }
        candidateRepos += PullRequestsOverviewModel.knownRepos(snapshot)
        candidateRepos += discoveredGitLab

        val plans = PullRequestsOverviewModel.planRemoteFetches(
            mode = mode,
            e2eeUnlocked = e2eeUnlocked,
            hostedReposSettled = hostedSettled,
            hostedRepos = hosted,
            candidateRepos = candidateRepos,
            machineCandidates = machineCandidates,
            preferredMachineByRepoKey = preferredMachineByRepo,
            selectedRepoKey = selectedRepoKey,
        )

        if (plans.isEmpty()) {
            return FetchBatch(hosted, discoveredGitLab, emptyList(), hadAnySuccess = true, softError = null)
        }

        val collected = mutableListOf<RemotePrSummary>()
        var hadAnySuccess = false
        var firstTransientError: Exception? = null

        for (plan in plans) {
            try {
                val (prs, counted) = executeSinglePlan(plan, requestedState)
                collected += prs
                if (counted) hadAnySuccess = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (auth: AuthFailure) {
                throw auth
            } catch (error: Exception) {
                val unsupported = (error as? RuntimeException)?.fault?.category == RuntimeErrorCategory.UNSUPPORTED
                val code = error.message.orEmpty().lowercase()
                val benign = unsupported ||
                    code.contains("not_found") ||
                    code.contains("forbidden") ||
                    code.contains("authorization_required") ||
                    code.contains("permission_denied") ||
                    code.contains("unsupported")
                if (!benign && firstTransientError == null) {
                    firstTransientError = error
                }
            }
        }

        if (!hadAnySuccess && firstTransientError != null) {
            throw firstTransientError
        }

        return FetchBatch(
            hostedRepos = hosted,
            discoveredGitLabRepos = discoveredGitLab,
            prs = collected,
            hadAnySuccess = hadAnySuccess,
            softError = firstTransientError?.message?.takeIf { it.isNotBlank() },
        )
    }

    private suspend fun executeSinglePlan(
        plan: PrRemoteFetchPlan,
        requestedState: PrOverviewStateFilter,
    ): Pair<List<RemotePrSummary>, Boolean> = when (plan) {
        is PrRemoteFetchPlan.Hosted -> backend.fetchHostedPrs(scope, plan.repoFullName, requestedState) to true
        is PrRemoteFetchPlan.PublicGitHub -> try {
            backend.fetchPublicPrs(scope, plan.repoFullName, requestedState) to true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (auth: AuthFailure) {
            throw auth
        } catch (_: Exception) {
            emptyList<RemotePrSummary>() to false
        }
        is PrRemoteFetchPlan.MachineGitHub -> {
            val res = backend.gitHosts(
                scope,
                GitHostsAction.ListGitHubPrs(plan.machineId, plan.repoFullName, states = requestedState.wire, limit = 50),
            )
            if (res.pullRequestsUnavailableReason != null) {
                emptyList<RemotePrSummary>() to false
            } else if (!res.error.isNullOrBlank()) {
                throw GitHubWriteFailure(res.error)
            } else {
                res.pullRequests.orEmpty().mapNotNull(::convertGitHostSummary) to true
            }
        }
        is PrRemoteFetchPlan.MachineGitLab -> {
            val res = backend.gitHosts(
                scope,
                GitHostsAction.ListGitLabMrs(plan.machineId, plan.repoFullName, baseUrl = plan.baseUrl, states = requestedState.wire, limit = 50),
            )
            if (res.pullRequestsUnavailableReason != null) {
                emptyList<RemotePrSummary>() to false
            } else if (!res.error.isNullOrBlank()) {
                throw GitHubWriteFailure(res.error)
            } else {
                res.pullRequests.orEmpty().mapNotNull(::convertGitHostSummary) to true
            }
        }
    }

    private fun buildLocalRepoKeysByMachine(snapshot: CatalogSnapshot?): Map<String, Set<String>> {
        if (snapshot == null) return emptyMap()
        val out = hashMapOf<String, MutableSet<String>>()
        for (project in snapshot.projects) {
            if (project.machineId.isEmpty()) continue
            val remote = project.remoteRepo
            if (remote != null) {
                val provider = PrOverviewProvider.of(remote.provider)
                if (provider != null) {
                    val key = PullRequestsOverviewModel.remoteRepoKey(provider, remote.baseUrl, remote.repoPath)
                    out.getOrPut(project.machineId) { hashSetOf() }.add(key)
                    continue
                }
            }
            project.repoFullName?.takeIf { it.isNotBlank() }?.let { repo ->
                val key = PullRequestsOverviewModel.remoteRepoKey(
                    PrOverviewProvider.GitHub,
                    PullRequestsOverviewModel.DEFAULT_GITHUB_BASE_URL,
                    repo,
                )
                out.getOrPut(project.machineId) { hashSetOf() }.add(key)
            }
        }
        return out
    }

    private fun convertGitHostSummary(raw: GitHostPullRequestSummary): RemotePrSummary? {
        val provider = if (raw.provider == "gitlab") PrOverviewProvider.GitLab else PrOverviewProvider.GitHub
        val status = PrOverviewStatus.of(raw.status)
        val merge = if (status.isTerminal) null else raw.merge
        val display = PullRequestsOverviewModel.displayStatus(status, merge)
        val safeUrl = PullRequestsOverviewModel.safeHttpUrl(
            PullRequestsOverviewModel.canonicalPullRequestUrl(provider, raw.baseUrl, raw.repoFullName, raw.number),
        ) ?: return null
        return RemotePrSummary(
            key = safeUrl.lowercase(),
            provider = provider,
            baseUrl = raw.baseUrl,
            repoFullName = raw.repoFullName,
            repoKey = PullRequestsOverviewModel.remoteRepoKey(provider, raw.baseUrl, raw.repoFullName),
            number = raw.number,
            url = safeUrl,
            title = raw.title,
            status = status,
            displayStatus = display,
            authorLogin = raw.authorLogin,
            authorAvatarUrl = PullRequestsOverviewModel.safeHttpUrl(raw.authorAvatarUrl),
            headRefName = raw.headRefName,
            baseRefName = raw.baseRefName,
            updatedAtMs = raw.updatedAtMs,
            createdAtMs = raw.createdAtMs,
            ci = raw.ci,
            merge = merge,
            reviewDecision = PrOverviewReviewDecision.of(raw.reviewDecision),
            commentCount = raw.commentCount,
            additions = raw.additions,
            deletions = raw.deletions,
        )
    }
}

@Composable
internal fun rememberPullRequestsOverviewState(
    scope: RuntimeScope?,
    backend: PullRequestsOverviewBackend?,
): PullRequestsOverviewState? = remember(scope, backend) {
    if (scope != null && backend != null) PullRequestsOverviewState(scope, backend) else null
}
