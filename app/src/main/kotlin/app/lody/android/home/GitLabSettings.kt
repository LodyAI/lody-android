package app.lody.android.home

import app.lody.android.runtime.GitHostAuthMode
import app.lody.android.runtime.GitHostCandidate
import app.lody.android.runtime.GitHostInput
import app.lody.android.runtime.GitHostMachine
import app.lody.android.runtime.GitHostSummary
import app.lody.android.runtime.GitHostsAction
import app.lody.android.runtime.GitHostsOutcome
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeException
import app.lody.android.runtime.RuntimeOwner
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import java.net.URI

/** GitLab instances live on each computer; the phone reads and writes them through the runtime. */
internal fun interface GitHostsService {
    suspend fun run(scope: RuntimeScope, action: GitHostsAction): GitHostsOutcome
}

internal class LiveGitHostsService(private val owner: RuntimeOwner) : GitHostsService {
    override suspend fun run(scope: RuntimeScope, action: GitHostsAction): GitHostsOutcome =
        owner.use(scope) { (it.execute(RuntimeCommand.GitHosts(action)) as RuntimeResult.GitHosts).value }
}

/** Why a GitLab request did not reach the computer: a runtime code, or the computer's own words. */
internal sealed interface GitLabFailure {
    data class Code(val code: String) : GitLabFailure
    data class Message(val text: String) : GitLabFailure

    companion object {
        fun of(error: Throwable): GitLabFailure = Code((error as? RuntimeException)?.fault?.code ?: "git_hosts_failed")
    }
}

internal object GitLabModel {
    /** Computers you can open: online and new enough. Others stay listed but explain why not. */
    fun openable(machine: GitHostMachine): Boolean = machine.online && !machine.outdated

    fun title(host: GitHostSummary): String = host.displayName ?: hostName(host.baseUrl)

    fun title(candidate: GitHostCandidate): String = candidate.displayName ?: hostName(candidate.baseUrl)

    fun hostName(url: String): String = runCatching { URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: url

    /** Discovered instances worth offering: not yet configured on this computer. */
    fun offered(discovered: List<GitHostCandidate>?): List<GitHostCandidate> = discovered.orEmpty().filter { !it.alreadyConfigured }

    /** Quick add of a discovered instance keeps what discovery found and lets the computer pick credentials. */
    fun quickAdd(candidate: GitHostCandidate) = GitHostInput(
        baseUrl = candidate.baseUrl,
        displayName = candidate.displayName,
        sshHosts = candidate.sshHosts,
        authMode = GitHostAuthMode.Auto,
    )

    /**
     * Saving an edited host resends what the phone does not edit: the computer drops omitted SSH
     * aliases, names and variable names (and keeps its TLS settings when they are omitted).
     */
    fun editInput(
        existing: GitHostSummary?,
        baseUrl: String,
        displayName: String,
        authMode: GitHostAuthMode,
        token: String,
        clearToken: Boolean,
        envVar: String,
    ) = GitHostInput(
        baseUrl = existing?.baseUrl ?: baseUrl.trim(),
        displayName = displayName.trim().ifEmpty { null },
        sshHosts = existing?.sshHosts.orEmpty(),
        authMode = authMode,
        envVar = envVar.trim().ifEmpty { null },
        token = token.trim().ifEmpty { null }.takeIf { authMode.acceptsToken },
        clearToken = clearToken && existing?.hasToken == true && token.isBlank(),
    )

    fun canSave(existing: GitHostSummary?, baseUrl: String, authMode: GitHostAuthMode, envVar: String): Boolean {
        val url = (existing?.baseUrl ?: baseUrl).trim()
        if (url.isEmpty()) return false
        return authMode != GitHostAuthMode.Env || envVar.isNotBlank()
    }

    val GitHostAuthMode.acceptsToken: Boolean get() = this == GitHostAuthMode.Auto || this == GitHostAuthMode.Pat
}
