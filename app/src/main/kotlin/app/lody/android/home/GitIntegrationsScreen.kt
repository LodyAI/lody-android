package app.lody.android.home

import android.text.format.DateUtils
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarHost
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.lody.android.ConfirmedActions
import app.lody.android.rememberConfirmedActions
import app.lody.android.LodyApplication
import app.lody.android.R
import app.lody.android.designsystem.*
import app.lody.android.home.GitLabModel.acceptsToken
import app.lody.android.navigation.BackGestureContent
import app.lody.android.navigation.pushTransition
import app.lody.android.navigation.rememberBackGesture
import app.lody.android.runtime.GitHostAuthMode
import app.lody.android.runtime.GitHostCandidate
import app.lody.android.runtime.GitHostMachine
import app.lody.android.runtime.GitHostSummary
import app.lody.android.runtime.GitHostTestResult
import app.lody.android.runtime.GitHostsAction
import app.lody.android.runtime.GitHostsOutcome
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Settings › Git integrations: GitHub (workspace-wide, through Lody Cloud) and GitLab (per
 * computer). Phones go one level at a time, as iOS Settings does: providers, then GitHub's
 * identity/App or a computer's GitLab instances, then one instance or the repositories list.
 */
private sealed interface GitRoute {
    val depth: Int
    data object Root : GitRoute { override val depth = 0 }
    data object GitHub : GitRoute { override val depth = 1 }
    data object GitHubRepositories : GitRoute { override val depth = 2 }
    data object GitLab : GitRoute { override val depth = 1 }
    data class Computer(val machine: GitHostMachine) : GitRoute { override val depth = 2 }
    data class Host(val machine: GitHostMachine, val hostId: String) : GitRoute { override val depth = 3 }
    /** [hostId] null adds a new instance. */
    data class Editor(val machine: GitHostMachine, val hostId: String?) : GitRoute { override val depth = 4 }
}

private fun GitRoute.parent(): GitRoute? = when (this) {
    GitRoute.Root -> null
    GitRoute.GitHub, GitRoute.GitLab -> GitRoute.Root
    GitRoute.GitHubRepositories -> GitRoute.GitHub
    is GitRoute.Computer -> GitRoute.GitLab
    is GitRoute.Host -> GitRoute.Computer(machine)
    is GitRoute.Editor -> if (hostId == null) GitRoute.Computer(machine) else GitRoute.Host(machine, hostId)
}

@Composable
internal fun GitIntegrationsScreen(github: GitHubSettingsService?, scope: RuntimeScope?, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as? LodyApplication
    val gitHosts = remember(app) { app?.let { runCatching { LiveGitHostsService(it.runtimeOwner) }.getOrNull() } }
    GitIntegrationsHost(github, gitHosts, scope, onBack)
}

@Composable
internal fun GitIntegrationsHost(github: GitHubSettingsService?, gitHosts: GitHostsService?, scope: RuntimeScope?, onBack: () -> Unit) {
    var route by remember(scope) { mutableStateOf<GitRoute>(GitRoute.Root) }
    val snackbar = remember { SnackbarHostState() }
    // Owned here, not by a pushed page: leaving an instance's page never cancels its write.
    val confirmed = rememberConfirmedActions(snackbar)
    val githubState = remember(github, scope) { if (github != null && scope != null) GitHubSettingsState(github, scope) else null }
    val gitlab = remember(gitHosts, scope) { if (gitHosts != null && scope != null) GitLabState(gitHosts, scope) else null }
    LaunchedEffect(githubState) { githubState?.refresh() }
    var editorDirty by remember(scope) { mutableStateOf(false) }
    // A refused save, token included, held in memory only until its editor opens again.
    var refused by remember(scope) { mutableStateOf<GitLabEntry?>(null) }
    val editLabel = stringResource(R.string.gitlab_edit)
    val failureMessage = gitFailureMessage()
    val back = rememberBackGesture(
        enabled = route != GitRoute.Root && !(route is GitRoute.Editor && editorDirty),
        pages = { route.parent()?.let { route to it } },
        onBack = { route.parent()?.let { route = it } },
    )
    val pageColor = LodyTheme.colors.bgBase
    Box(Modifier.fillMaxSize().background(pageColor)) {
        BackGestureContent(
            route,
            back,
            isRoot = { it == GitRoute.Root },
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { pushTransition(popping = targetState.depth < initialState.depth) },
            label = "git-integrations-navigation",
        ) { current ->
            when (current) {
                GitRoute.Root -> GitIntegrationsRootPage(githubState, onGitHub = { route = GitRoute.GitHub }, onGitLab = { route = GitRoute.GitLab }, onBack = onBack)
                GitRoute.GitHub -> GitHubSettingsPage(githubState, onOpenRepositories = { route = GitRoute.GitHubRepositories }, onBack = { route = GitRoute.Root })
                GitRoute.GitHubRepositories -> GitHubRepositoriesPage(githubState, onBack = { route = GitRoute.GitHub })
                GitRoute.GitLab -> GitLabComputersPage(gitlab, onOpen = { route = GitRoute.Computer(it) }, onBack = { route = GitRoute.Root })
                is GitRoute.Computer -> GitLabComputerPage(
                    gitlab, current.machine,
                    onOpenHost = { route = GitRoute.Host(current.machine, it) },
                    onAdd = { route = GitRoute.Editor(current.machine, null) },
                    onBack = { route = GitRoute.GitLab },
                )
                is GitRoute.Host -> GitLabHostPage(
                    gitlab, current.machine, current.hostId,
                    onEdit = { route = GitRoute.Editor(current.machine, current.hostId) },
                    confirmed = confirmed,
                    onRemoved = { if (route == current) route = GitRoute.Computer(current.machine) },
                    onBack = { route = GitRoute.Computer(current.machine) },
                )
                is GitRoute.Editor -> GitLabEditorPage(
                    gitlab, current.machine, current.hostId,
                    entered = refused,
                    onDirtyChange = { editorDirty = it },
                    onSave = { action, entry ->
                        editorDirty = false
                        refused = null
                        route = current.parent() ?: GitRoute.Root
                        confirmed.run(
                            failure = failureMessage,
                            action = editLabel,
                            onAction = {
                                if (route !is GitRoute.Editor) {
                                    refused = entry
                                    route = current
                                }
                            },
                        ) { gitlab?.write(current.machine.id, action)?.error?.let { throw GitHostWriteFailure(it) } }
                    },
                    onBack = { editorDirty = false; refused = null; route = current.parent() ?: GitRoute.Root },
                )
            }
        }
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides pageColor) {
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = LodySpacing.lg)) { data ->
                app.lody.android.designsystem.LodyGlassNotice(data)
            }
        }
    }
}

// region State

/**
 * The GitLab pages' shared reads: the user's computers, and per computer its instances and what
 * discovery found. A write answers with the computer's fresh list, which replaces the read.
 */
internal class GitLabState(private val service: GitHostsService, val scope: RuntimeScope) {
    var machines by mutableStateOf<List<GitHostMachine>?>(null); private set
    var machinesLoading by mutableStateOf(false); private set
    var machinesFailure by mutableStateOf<GitLabFailure?>(null); private set
    val hosts = mutableStateMapOf<String, List<GitHostSummary>>()
    val discovered = mutableStateMapOf<String, List<GitHostCandidate>>()
    val loading = mutableStateMapOf<String, Boolean>()
    val failures = mutableStateMapOf<String, GitLabFailure>()
    /** Computers with a save or removal still running; its editor has already closed. */
    val writing = mutableStateMapOf<String, Boolean>()
    private var machinesVersion = 0
    private val versions = mutableMapOf<String, Int>()

    suspend fun refreshMachines() {
        val id = ++machinesVersion
        machinesLoading = true
        try {
            val next = service.run(scope, GitHostsAction.Machines)
            if (id == machinesVersion) { machines = next.machines.orEmpty(); machinesFailure = null }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { if (id == machinesVersion) machinesFailure = GitLabFailure.of(error) }
        finally { if (id == machinesVersion) machinesLoading = false }
    }

    suspend fun refresh(machineId: String) {
        val id = (versions[machineId] ?: 0) + 1
        versions[machineId] = id
        loading[machineId] = true
        try {
            val next = service.run(scope, GitHostsAction.List(machineId))
            if (versions[machineId] != id) return
            if (next.error != null) failures[machineId] = GitLabFailure.Message(next.error)
            else { accept(machineId, next); failures.remove(machineId) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { if (versions[machineId] == id) failures[machineId] = GitLabFailure.of(error) }
        finally { if (versions[machineId] == id) loading[machineId] = false }
    }

    /** A write; its result supersedes any read in flight for that computer. Never replayed. */
    suspend fun write(machineId: String, action: GitHostsAction): GitHostsOutcome {
        versions[machineId] = (versions[machineId] ?: 0) + 1
        loading[machineId] = false
        writing[machineId] = true
        try {
            val next = service.run(scope, action)
            if (next.error == null) accept(machineId, next)
            return next
        } finally { writing[machineId] = false }
    }

    private fun accept(machineId: String, next: GitHostsOutcome) {
        next.hosts?.let { hosts[machineId] = it }
        next.discovered?.let { discovered[machineId] = it }
        // A saved or removed instance changes what discovery should still offer.
        val configured = hosts[machineId].orEmpty().map { it.id }.toSet()
        discovered[machineId]?.let { found -> discovered[machineId] = found.map { if (it.id in configured) it.copy(alreadyConfigured = true) else it } }
    }

    fun host(machineId: String, hostId: String): GitHostSummary? = hosts[machineId]?.firstOrNull { it.id == hostId }
}

// endregion

// region Pages

@Composable
private fun GitIntegrationsRootPage(github: GitHubSettingsState?, onGitHub: () -> Unit, onGitLab: () -> Unit, onBack: () -> Unit) {
    val data = github?.shown ?: github?.scope?.let { GitHubSettingsState.cached(it) }
    val repositories = data?.repositories
    val login = data?.personal?.identity?.takeIf { it.state == "authorized" }?.login
    val githubSubtitle = when {
        repositories == null -> login?.let { "@$it" }
        login != null -> stringResource(R.string.git_integrations_github_subtitle, login, repositories.count { it.enabled }, repositories.size)
        else -> stringResource(R.string.git_integrations_github_repositories, repositories.count { it.enabled }, repositories.size)
    }
    GitGlassPage(stringResource(R.string.settings_git_integrations), onBack) { padding ->
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding)) {
            SettingsGroup {
                SettingsLine("GitHub", LodyIcons.Github, githubSubtitle, onClick = onGitHub)
                SettingsLine("GitLab", LodyIcons.Gitlab, stringResource(R.string.git_integrations_gitlab_subtitle), onClick = onGitLab)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GitLabComputersPage(state: GitLabState?, onOpen: (GitHostMachine) -> Unit, onBack: () -> Unit) {
    val tasks = rememberCoroutineScope()
    var pulling by remember { mutableStateOf(false) }
    LaunchedEffect(state) { state?.refreshMachines() }
    GitGlassPage("GitLab", onBack) { padding ->
        PullToRefreshBox(
            isRefreshing = pulling,
            onRefresh = { tasks.launch { pulling = true; try { state?.refreshMachines() } finally { pulling = false } } },
            modifier = Modifier.fillMaxSize(),
        ) {
            val machines = state?.machines
            LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
                if (state == null || (state.machinesLoading && machines == null && !pulling)) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                state?.machinesFailure?.let { failure -> item(key = "failure") { GitNotice(failureText(failure)) { tasks.launch { state.refreshMachines() } } } }
                if (machines != null && machines.isEmpty()) item(key = "empty") { GitEmpty(LodyIcons.Machine, stringResource(R.string.gitlab_computers_empty)) }
                if (!machines.isNullOrEmpty()) item(key = "machines") {
                    SettingsGroup {
                        machines.forEach { machine ->
                            val subtitle = when {
                                machine.outdated -> stringResource(R.string.gitlab_computer_outdated)
                                !machine.online -> stringResource(R.string.settings_agent_offline)
                                else -> null
                            }
                            SettingsLine(
                                machine.name, LodyIcons.Machine, subtitle,
                                onClick = if (GitLabModel.openable(machine)) { { onOpen(machine) } } else null,
                                leading = { MachineGlyph(machine) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GitLabComputerPage(state: GitLabState?, machine: GitHostMachine, onOpenHost: (String) -> Unit, onAdd: () -> Unit, onBack: () -> Unit) {
    val tasks = rememberCoroutineScope()
    var pulling by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<GitLabFailure?>(null) }
    LaunchedEffect(state, machine.id) { if (state != null && state.hosts[machine.id] == null) state.refresh(machine.id) }
    failure?.let { GitFailureDialog(it) { failure = null } }
    GitGlassPage(machine.name, onBack) { padding ->
        PullToRefreshBox(
            isRefreshing = pulling,
            onRefresh = { tasks.launch { pulling = true; try { state?.refresh(machine.id) } finally { pulling = false } } },
            modifier = Modifier.fillMaxSize(),
        ) {
            val hosts = state?.hosts?.get(machine.id)
            val offered = GitLabModel.offered(state?.discovered?.get(machine.id))
            LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
                if (state == null || state.writing[machine.id] == true || (state.loading[machine.id] == true && hosts == null && !pulling)) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                state?.failures?.get(machine.id)?.let { current -> item(key = "failure") { GitNotice(failureText(current)) { tasks.launch { state.refresh(machine.id) } } } }
                if (hosts != null) item(key = "hosts") {
                    SettingsGroup(stringResource(R.string.gitlab_instances)) {
                        if (hosts.isEmpty()) GitHint(stringResource(R.string.gitlab_instances_empty))
                        hosts.forEach { host ->
                            SettingsLine(
                                GitLabModel.title(host), LodyIcons.Gitlab,
                                listOfNotNull(host.account, statusText(host.status)).joinToString(" · "),
                                onClick = { onOpenHost(host.id) },
                            )
                        }
                    }
                }
                if (offered.isNotEmpty()) item(key = "found") {
                    SettingsGroup(stringResource(R.string.gitlab_found)) {
                        offered.forEach { candidate ->
                            SettingsLine(
                                GitLabModel.title(candidate), LodyIcons.Gitlab,
                                candidate.account?.let { "@$it" } ?: candidate.projectNames.take(2).joinToString(", ").ifEmpty { null },
                                trailing = {
                                    LodyGlassCapsuleButton(
                                        stringResource(R.string.gitlab_add_found),
                                        enabled = adding == null,
                                        loading = adding == candidate.id,
                                        onClick = {
                                            val current = state ?: return@LodyGlassCapsuleButton
                                            adding = candidate.id
                                            tasks.launch {
                                                try {
                                                    val result = current.write(machine.id, GitHostsAction.Upsert(machine.id, GitLabModel.quickAdd(candidate)))
                                                    result.error?.let { failure = GitLabFailure.Message(it) }
                                                } catch (cancelled: CancellationException) { throw cancelled }
                                                catch (error: Exception) { failure = GitLabFailure.of(error) }
                                                finally { adding = null }
                                            }
                                        },
                                    )
                                },
                            )
                        }
                    }
                }
                if (state != null) item(key = "add") {
                    SettingsGroup {
                        SettingsLine(stringResource(R.string.gitlab_add_instance), LodyIcons.Plus, onClick = onAdd)
                    }
                }
            }
        }
    }
}

@Composable
private fun GitLabHostPage(
    state: GitLabState?,
    machine: GitHostMachine,
    hostId: String,
    onEdit: () -> Unit,
    confirmed: ConfirmedActions,
    onRemoved: () -> Unit,
    onBack: () -> Unit,
) {
    val tasks = rememberCoroutineScope()
    val host = state?.host(machine.id, hostId)
    var testing by remember { mutableStateOf(false) }
    var tested by remember(hostId) { mutableStateOf<GitHostTestResult?>(null) }
    val failureMessage = gitFailureMessage()
    var confirmRemove by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<GitLabFailure?>(null) }
    if (host == null) {
        LaunchedEffect(hostId) { onBack() }
        Box(Modifier.fillMaxSize().background(LodyTheme.colors.bgBase))
        return
    }
    failure?.let { GitFailureDialog(it) { failure = null } }
    if (confirmRemove) {
        GitGlassDialog(
            title = stringResource(R.string.gitlab_remove_title, GitLabModel.title(host)),
            message = stringResource(R.string.gitlab_remove_body),
            confirmLabel = stringResource(R.string.gitlab_remove),
            dismissLabel = stringResource(R.string.settings_agent_cancel),
            destructive = true,
            onDismiss = { confirmRemove = false },
            onConfirm = {
                confirmRemove = false
                removing = true
                confirmed.run(failure = failureMessage, onFailure = { removing = false }, onSuccess = { removing = false; onRemoved() }) {
                    state.write(machine.id, GitHostsAction.Remove(machine.id, hostId)).error?.let { throw GitHostWriteFailure(it) }
                }
            },
        )
    }
    GitGlassPage("", onBack) { padding ->
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.xxl, vertical = LodySpacing.lg), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
                Box(Modifier.size(56.dp).background(LodyTheme.colors.fillSecondary, RoundedCornerShape(LodyRadius.lg)), contentAlignment = Alignment.Center) {
                    Icon(LodyIcons.Gitlab, null, Modifier.size(LodyIconSize.lg), tint = LodyTheme.colors.textPrimary)
                }
                Text(GitLabModel.title(host), style = LodyTheme.typography.headline, color = LodyTheme.colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(host.baseUrl, style = LodyTheme.typography.footnote, color = LodyTheme.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val result = tested
            val status = result?.status ?: host.status
            SettingsGroup {
                GitValueLine(stringResource(R.string.gitlab_status), statusText(status), tone = statusTone(status))
                (result?.account ?: host.account)?.let { GitValueLine(stringResource(R.string.gitlab_account), it) }
                (result?.serverVersion ?: host.serverVersion)?.let { GitValueLine(stringResource(R.string.gitlab_server_version), it) }
                GitValueLine(stringResource(R.string.gitlab_auth), authText(host.authMode))
                if (result == null) host.checkedAtMs?.let {
                    GitValueLine(stringResource(R.string.gitlab_last_checked), DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString())
                }
                (result?.error ?: host.lastError?.takeIf { result == null && status != "connected" })?.let { GitHint(it) }
            }
            SettingsGroup {
                SettingsLine(
                    stringResource(R.string.gitlab_test), LodyIcons.Refresh,
                    onClick = if (testing) null else {
                        {
                            testing = true
                            tasks.launch {
                                try {
                                    val outcome = state.write(machine.id, GitHostsAction.Test(machine.id, hostId))
                                    if (outcome.error != null) failure = GitLabFailure.Message(outcome.error) else tested = outcome.testResult
                                } catch (cancelled: CancellationException) { throw cancelled }
                                catch (error: Exception) { failure = GitLabFailure.of(error) }
                                finally { testing = false }
                            }
                        }
                    },
                    trailing = if (testing) { { LodyLoadingIndicator(Modifier.size(LodyIconSize.md)) } } else { {} },
                )
                SettingsLine(stringResource(R.string.gitlab_edit), LodyIcons.Edit, onClick = onEdit)
            }
            SettingsGroup {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = LodySize.controlLg).clickable(enabled = !removing) { confirmRemove = true }
                        .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Icon(LodyIcons.Trash, null, Modifier.size(LodyIconSize.md), tint = LodyTheme.colors.dangerDefault)
                    Text(stringResource(R.string.gitlab_remove), style = LodyTheme.typography.body, color = LodyTheme.colors.dangerDefault)
                }
            }
        }
    }
}

/** What the editor held when it was saved. */
private class GitLabEntry(
    val baseUrl: String, val displayName: String, val authMode: GitHostAuthMode, val envVar: String, val token: String, val clearToken: Boolean,
)

@Composable
private fun GitLabEditorPage(
    state: GitLabState?,
    machine: GitHostMachine,
    hostId: String?,
    entered: GitLabEntry?,
    onDirtyChange: (Boolean) -> Unit,
    onSave: (GitHostsAction, GitLabEntry) -> Unit,
    onBack: () -> Unit,
) {
    val existing = hostId?.let { state?.host(machine.id, it) }
    var baseUrl by remember(hostId) { mutableStateOf(entered?.baseUrl ?: existing?.baseUrl.orEmpty()) }
    var displayName by remember(hostId) { mutableStateOf(entered?.displayName ?: existing?.displayName.orEmpty()) }
    var authMode by remember(hostId) { mutableStateOf(entered?.authMode ?: existing?.authMode ?: GitHostAuthMode.Auto) }
    var envVar by remember(hostId) { mutableStateOf(entered?.envVar ?: existing?.envVar.orEmpty()) }
    // Write-only: never prefilled from the computer, never saved, cleared when the page leaves.
    var token by remember(hostId) { mutableStateOf(entered?.token.orEmpty()) }
    var clearToken by remember(hostId) { mutableStateOf(entered?.clearToken == true) }
    var confirmDiscard by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { token = ""; onDirtyChange(false) } }
    val dirty = baseUrl != existing?.baseUrl.orEmpty() || displayName != existing?.displayName.orEmpty() ||
        authMode != (existing?.authMode ?: GitHostAuthMode.Auto) || envVar != existing?.envVar.orEmpty() || token.isNotEmpty() || clearToken
    LaunchedEffect(dirty) { onDirtyChange(dirty) }
    val leave = { if (dirty) confirmDiscard = true else onBack() }
    androidx.activity.compose.BackHandler(enabled = dirty) { leave() }
    if (confirmDiscard) {
        GitGlassDialog(
            title = stringResource(R.string.gitlab_discard_title),
            message = null,
            confirmLabel = stringResource(R.string.gitlab_discard),
            dismissLabel = stringResource(R.string.settings_agent_cancel),
            destructive = true,
            onDismiss = { confirmDiscard = false },
            onConfirm = { confirmDiscard = false; token = ""; onBack() },
        )
    }
    val canSave = state != null && GitLabModel.canSave(existing, baseUrl, authMode, envVar) && (existing == null || dirty)
    val save = {
        if (canSave) {
            val input = GitLabModel.editInput(existing, baseUrl, displayName, authMode, token, clearToken, envVar)
            onSave(GitHostsAction.Upsert(machine.id, input), GitLabEntry(baseUrl, displayName, authMode, envVar, token, clearToken))
        }
    }
    GitGlassPage(
        stringResource(if (existing == null) R.string.gitlab_editor_add_title else R.string.gitlab_editor_edit_title),
        onBack = leave,
        actions = {
            LodyRoundGlassButton(LodyIcons.Check, stringResource(R.string.gitlab_save), onClick = save, enabled = canSave, fillAlpha = LodyOpacity.glassControlFill)
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(horizontal = LodyLayout.screenPaddingX),
            verticalArrangement = Arrangement.spacedBy(LodyLayout.stackGap),
        ) {
            LodyFormSection(header = stringResource(R.string.gitlab_url)) {
                LodyFormTextField(
                    baseUrl, { baseUrl = it }, stringResource(R.string.gitlab_url_placeholder),
                    enabled = existing == null, autoFocus = existing == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                )
            }
            LodyFormSection(header = stringResource(R.string.gitlab_display_name)) {
                LodyFormTextField(displayName, { displayName = it }, stringResource(R.string.gitlab_display_name_placeholder))
            }
            LodyFormSection(header = stringResource(R.string.gitlab_auth)) {
                GitHostAuthMode.entries.forEachIndexed { index, mode ->
                    if (index > 0) LodyFormDivider()
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = LodySize.controlLg).clickable { authMode = mode }
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(authText(mode), Modifier.weight(1f), style = LodyTheme.typography.body, color = LodyTheme.colors.textPrimary)
                        if (mode == authMode) Icon(LodyIcons.Check, null, Modifier.size(LodyIconSize.sm), tint = LodyTheme.colors.accentDefault)
                    }
                }
            }
            if (authMode.acceptsToken) LodyFormSection(header = stringResource(R.string.gitlab_token)) {
                LodyFormTextField(
                    token, { token = it; if (it.isNotEmpty()) clearToken = false },
                    stringResource(if (existing?.hasToken == true) R.string.gitlab_token_saved_placeholder else R.string.gitlab_token_placeholder),
                    enabled = !clearToken,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    visualTransformation = PasswordVisualTransformation(),
                )
                if (existing?.hasToken == true) {
                    LodyFormDivider()
                    GitSwitchLine(stringResource(R.string.gitlab_token_clear), null, clearToken, enabled = token.isEmpty(), leading = {}) { clearToken = it }
                }
            }
            if (authMode == GitHostAuthMode.Env) LodyFormSection(header = stringResource(R.string.gitlab_env_var)) {
                LodyFormTextField(
                    envVar, { envVar = it }, stringResource(R.string.gitlab_env_var_placeholder),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                )
            }
        }
    }
}

// endregion

// region Pieces

@Composable
private fun MachineGlyph(machine: GitHostMachine) {
    val glyph = when (machine.os) {
        "darwin" -> LodyIcons.Machine
        "win32", "windows" -> LodyIcons.Desktop
        else -> LodyIcons.Server
    }
    Box(Modifier.size(LodyIconSize.md + 4.dp)) {
        Icon(glyph, null, Modifier.size(LodyIconSize.md).align(Alignment.Center), tint = LodyTheme.colors.textSecondary)
        Box(
            Modifier.align(Alignment.BottomEnd).size(LodySize.dot + 2.dp).background(LodyTheme.colors.bgBase, CircleShape).padding(1.dp)
                .background(if (machine.online) LodyTheme.colors.successDefault else LodyTheme.colors.textTertiary, CircleShape),
        )
    }
}

@Composable
private fun GitValueLine(title: String, value: String, tone: Color? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = LodySize.controlLg).padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Text(title, style = LodyTheme.typography.body, color = LodyTheme.colors.textPrimary)
        Text(value, Modifier.weight(1f), style = LodyTheme.typography.body, color = tone ?: LodyTheme.colors.textSecondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

@Composable
private fun GitEmpty(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.xxl, vertical = LodySpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
        Icon(icon, null, Modifier.size(28.dp), tint = LodyTheme.colors.iconTertiary)
        Text(text, style = LodyTheme.typography.body, color = LodyTheme.colors.textSecondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun statusText(status: String): String = stringResource(when (status) {
    "connected" -> R.string.gitlab_status_connected
    "unauthenticated" -> R.string.gitlab_status_unauthenticated
    "unreachable" -> R.string.gitlab_status_unreachable
    else -> R.string.gitlab_status_unconfigured
})

@Composable
private fun statusTone(status: String): Color? = when (status) {
    "connected" -> LodyTheme.colors.successDefault
    "unauthenticated", "unreachable" -> LodyTheme.colors.warningDefault
    else -> null
}

@Composable
private fun authText(mode: GitHostAuthMode): String = stringResource(when (mode) {
    GitHostAuthMode.Auto -> R.string.gitlab_auth_auto
    GitHostAuthMode.Pat -> R.string.gitlab_auth_pat
    GitHostAuthMode.Env -> R.string.gitlab_auth_env
    GitHostAuthMode.Cli -> R.string.gitlab_auth_cli
})

@Composable
private fun failureText(failure: GitLabFailure): String = when (failure) {
    is GitLabFailure.Message -> failure.text
    is GitLabFailure.Code -> stringResource(when (failure.code) {
        "machine_unavailable" -> R.string.gitlab_failure_offline
        "machine_outdated" -> R.string.gitlab_failure_outdated
        "e2ee_feature_unavailable" -> R.string.gitlab_failure_encrypted
        else -> R.string.gitlab_failure_generic
    })
}

private class GitHostWriteFailure(val text: String) : Exception(text)

/** The same words as [GitFailureDialog], for a write whose dialog has closed. */
@Composable
private fun gitFailureMessage(): (Exception) -> String {
    val offline = stringResource(R.string.gitlab_failure_offline)
    val outdated = stringResource(R.string.gitlab_failure_outdated)
    val encrypted = stringResource(R.string.gitlab_failure_encrypted)
    val generic = stringResource(R.string.gitlab_failure_generic)
    return { error ->
        when (val failure = (error as? GitHostWriteFailure)?.let { GitLabFailure.Message(it.text) } ?: GitLabFailure.of(error)) {
            is GitLabFailure.Message -> failure.text
            is GitLabFailure.Code -> when (failure.code) {
                "machine_unavailable" -> offline
                "machine_outdated" -> outdated
                "e2ee_feature_unavailable" -> encrypted
                else -> generic
            }
        }
    }
}

@Composable
private fun GitFailureDialog(failure: GitLabFailure, onDismiss: () -> Unit) {
    GitGlassDialog(
        title = stringResource(if (failure is GitLabFailure.Message) R.string.gitlab_failure_title else R.string.gitlab_failure_unreached_title),
        message = failureText(failure),
        confirmLabel = stringResource(R.string.gitlab_ok),
        onDismiss = onDismiss,
        onConfirm = onDismiss,
    )
}

private val GitHeaderHeight = LodySize.controlLg + LodySpacing.sm * 2
private val GitBelowHeight = LodySize.controlMd + LodySpacing.md

/**
 * A pushed Git integrations page: content scrolls under a live backdrop; the round glass Back, the
 * title, [actions] and an optional [below] control (search) float above it, outside the source.
 */
@Composable
internal fun GitGlassPage(
    title: String,
    onBack: () -> Unit,
    below: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val pageColor = LodyTheme.colors.bgBase
    val backdrop = rememberLodyBackdrop(pageColor)
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val padding = PaddingValues(
        top = statusTop + GitHeaderHeight + (if (below != null) GitBelowHeight else 0.dp),
        bottom = navBottom + LodySpacing.xxl,
    )
    CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
        Box(Modifier.fillMaxSize().background(pageColor)) {
            Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) { content(padding) }
            Column(
                Modifier.align(Alignment.TopStart).fillMaxWidth()
                    .background(Brush.verticalGradient(0f to pageColor, 0.75f to pageColor.copy(alpha = 0.88f), 1f to Color.Transparent))
                    .statusBarsPadding(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = LodySpacing.sm, vertical = LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    LodyRoundGlassButton(LodyIcons.Back, stringResource(R.string.settings_agent_back), onBack, fillAlpha = LodyOpacity.glassControlFill)
                    Text(title, Modifier.weight(1f).padding(start = LodySpacing.xs), style = LodyTheme.typography.headline,
                        color = LodyTheme.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    actions()
                }
                below?.invoke()
            }
        }
    }
}

/** A floating glass dialog ([lodyFloatingSurface] + [LodyGlassCapsuleButton]); never a Material AlertDialog. */
@Composable
internal fun GitGlassDialog(
    title: String,
    message: String?,
    confirmLabel: String,
    dismissLabel: String? = null,
    destructive: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val colors = LodyTheme.colors
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgBase) {
            Box(
                Modifier.fillMaxSize()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() }
                    .padding(horizontal = LodySpacing.xxl),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier.widthIn(max = 360.dp).fillMaxWidth()
                        .lodyFloatingSurface(shape = RoundedCornerShape(LodyRadius.xl), elevation = LodyElevations.lg, fillAlpha = LodyOpacity.glassControlFill)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                        .padding(LodySpacing.xl),
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Text(title, style = LodyTheme.typography.headline, color = colors.textPrimary)
                    if (message != null) Text(message, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm, Alignment.End)) {
                        if (dismissLabel != null) LodyGlassCapsuleButton(dismissLabel, onDismiss)
                        LodyGlassCapsuleButton(
                            confirmLabel, onConfirm,
                            role = if (destructive) LodyGlassButtonRole.Destructive else LodyGlassButtonRole.Primary,
                        )
                    }
                }
            }
        }
    }
}

// endregion
