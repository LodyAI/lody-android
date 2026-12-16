package app.lody.android.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.lody.android.R
import app.lody.android.designsystem.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Settings › Git integrations › GitHub (iOS `GitHubSettingsController`): who acts on GitHub for
 * you and the workspace's GitHub App, then one Repositories row that opens the (possibly long)
 * repository list on its own page. Members see the switches but only owners and admins change them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GitHubSettingsPage(state: GitHubSettingsState?, onOpenRepositories: () -> Unit, onBack: () -> Unit) {
    val colors = LodyTheme.colors
    val tasks = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    var pulling by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf(false) }
    var authorizationRequired by remember(state) { mutableStateOf(false) }
    var installFailed by remember(state) { mutableStateOf(false) }
    // Returning from the GitHub App's page re-reads, as iOS does on becoming active.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && opened) { opened = false; tasks.launch { state?.refresh() } }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    if (authorizationRequired) {
        GitGlassDialog(
            title = stringResource(R.string.github_settings_authorization_required),
            message = stringResource(R.string.github_settings_authorization_hint),
            confirmLabel = stringResource(R.string.github_settings_authorize_in_web),
            dismissLabel = stringResource(R.string.settings_agent_cancel),
            onDismiss = { authorizationRequired = false },
            onConfirm = {
                authorizationRequired = false
                opened = true
                uriHandler.openUri(GitHubSettingsCloud.authorizationUrl())
            },
        )
    }
    if (installFailed) {
        GitGlassDialog(
            title = stringResource(R.string.github_settings_install_failed),
            message = null,
            confirmLabel = stringResource(R.string.gitlab_ok),
            onDismiss = { installFailed = false },
            onConfirm = { installFailed = false },
        )
    }
    GitGlassPage(stringResource(R.string.settings_github), onBack) { padding ->
        PullToRefreshBox(
            isRefreshing = pulling,
            onRefresh = { tasks.launch { pulling = true; try { state?.refresh() } finally { pulling = false } } },
            modifier = Modifier.fillMaxSize(),
        ) {
            val data = state?.shown
            val editable = state?.editable == true
            LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
                if (state?.loading == true && state.data == null && !pulling) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                state?.let { current -> GitHubNotice(current)?.let { notice -> item(key = "notice") { GitNotice(stringResource(notice)) { tasks.launch { current.refresh() } } } } }
                if (data == null) return@LazyColumn
                item(key = "personal") {
                    SettingsGroup(stringResource(R.string.github_settings_personal)) {
                        IdentityLine(data.personal)
                        data.personal?.let { personal ->
                            GitSwitchLine(
                                stringResource(R.string.github_settings_act_as_you), null, personal.enabled,
                                enabled = editable && GitHubSettingsModel.personalEditable(personal),
                                leading = { Icon(LodyIcons.User, null, Modifier.size(LodyIconSize.md), tint = colors.textSecondary) },
                            ) { tasks.launch { state?.setPersonal(it) } }
                        }
                        GitHint(stringResource(R.string.github_settings_personal_hint))
                    }
                }
                if (data.canManage) item(key = "install") {
                    SettingsGroup(stringResource(R.string.github_settings_app)) {
                        SettingsLine(stringResource(R.string.github_settings_manage_app), LodyIcons.Github, onClick = {
                            val current = state
                            if (!editable || current == null) return@SettingsLine
                            tasks.launch {
                                try { val url = current.installUrl(); opened = true; uriHandler.openUri(url) }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (failure: GitHubSettingsFailure) {
                                    if (failure.code == "authorization_required") authorizationRequired = true else installFailed = true
                                }
                                catch (_: Exception) { installFailed = true }
                            }
                        }, trailing = { Icon(LodyIcons.ExternalLink, null, Modifier.size(LodyIconSize.sm), tint = colors.textSecondary) })
                        GitHint(stringResource(R.string.github_settings_browser_hint))
                    }
                }
                item(key = "repositories") {
                    SettingsGroup {
                        val all = data.repositories
                        val count = all?.let { stringResource(R.string.github_settings_enabled_count, it.count { repo -> repo.enabled }, it.size) }
                        SettingsLine(
                            stringResource(R.string.github_settings_repositories), LodyIcons.Branch,
                            subtitle = if (all == null) stringResource(R.string.github_settings_repositories_unavailable) else count,
                            onClick = if (all == null) null else onOpenRepositories,
                        )
                    }
                }
            }
        }
    }
}

/** Level 3: the workspace's repositories as switches with the owner's logo, filtered by a glass search capsule. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GitHubRepositoriesPage(state: GitHubSettingsState?, onBack: () -> Unit) {
    val tasks = rememberCoroutineScope()
    var query by rememberSaveable(state?.scope) { mutableStateOf("") }
    var pulling by remember { mutableStateOf(false) }
    val data = state?.shown
    val searchable = !data?.repositories.isNullOrEmpty()
    GitGlassPage(
        stringResource(R.string.github_settings_repositories),
        onBack,
        below = if (searchable) { { SearchCapsule(query) { query = it } } } else null,
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = pulling,
            onRefresh = { tasks.launch { pulling = true; try { state?.refresh() } finally { pulling = false } } },
            modifier = Modifier.fillMaxSize(),
        ) {
            val editable = state?.editable == true
            LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
                state?.let { current -> GitHubNotice(current)?.let { notice -> item(key = "notice") { GitNotice(stringResource(notice)) { tasks.launch { current.refresh() } } } } }
                if (data == null) return@LazyColumn
                val searching = query.isNotBlank()
                val repositories = GitHubSettingsModel.repositories(data, query)
                when {
                    data.repositories == null -> item(key = "repositories-unavailable") { GitHint(stringResource(R.string.github_settings_repositories_unavailable)) }
                    searching && repositories.isEmpty() -> item(key = "no-match") { GitHint(stringResource(R.string.github_settings_no_match, query.trim())) }
                    else -> items(repositories, key = { "repo:${it.fullName}" }) { repo ->
                        Box(Modifier.padding(horizontal = LodySpacing.lg)) {
                            GitSwitchLine(
                                repo.name, listOf(repo.owner, stringResource(if (repo.private) R.string.github_settings_private else R.string.github_settings_public)).joinToString(" · "),
                                repo.enabled, enabled = editable && data.canManage,
                                leading = { RepositoryIcon(repo.fullName, LodyIconSize.lg, opacity = 0.8f) },
                            ) { tasks.launch { state?.setRepository(repo.fullName, it) } }
                        }
                    }
                }
                if (!searching && data.repositories != null) item(key = "repositories-hint") {
                    val hint = when {
                        !data.roleKnown -> R.string.github_settings_role_unknown
                        data.canManage -> R.string.github_settings_repositories_hint
                        else -> R.string.github_settings_read_only
                    }
                    Column(Modifier.padding(horizontal = LodySpacing.lg)) {
                        if (data.repositories.isEmpty()) GitHint(stringResource(R.string.github_settings_empty))
                        GitHint(stringResource(hint))
                    }
                }
            }
        }
    }
}

private fun GitHubNotice(state: GitHubSettingsState): Int? = when {
    state.unconfirmed -> R.string.github_settings_unconfirmed
    state.failed && state.data == null -> R.string.github_settings_load_failed
    state.failed -> R.string.github_settings_stale
    state.data?.errors?.isNotEmpty() == true -> R.string.github_settings_partial
    else -> null
}

/** The floating glass search capsule under the page header (outside the backdrop source). */
@Composable
private fun SearchCapsule(query: String, onChange: (String) -> Unit) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(
        Modifier.padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs).fillMaxWidth()
            .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill)
            .heightIn(min = LodySize.controlMd).padding(horizontal = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Icon(LodyIcons.Search, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.sm))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text(stringResource(R.string.github_settings_search), style = type.body, color = colors.textPlaceholder)
            BasicTextField(query, onChange, singleLine = true, textStyle = type.body.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accentDefault), modifier = Modifier.fillMaxWidth())
        }
        if (query.isNotEmpty()) LodyRoundGlassButton(
            LodyIcons.Close, stringResource(R.string.github_settings_search_clear), onClick = { onChange("") },
            touchSize = LodySize.controlMd, visualSize = LodySize.controlSm, iconSize = LodyIconSize.sm, outline = false,
        )
    }
}

@Composable
private fun IdentityLine(personal: GitHubPersonalSettings?) {
    val identity = personal?.identity
    val login = identity?.login?.takeIf { identity.state == "authorized" }
    val title = login ?: stringResource(when (identity?.state) {
        "missing" -> R.string.github_settings_identity_missing
        "expired" -> R.string.github_settings_identity_expired
        "authorized" -> R.string.github_settings_identity_authorized
        else -> R.string.github_settings_identity_unknown
    })
    val subtitle = when {
        identity == null -> null
        login != null -> stringResource(R.string.github_settings_identity_authorized)
        identity.state == "expired" -> stringResource(R.string.github_settings_identity_expired_hint)
        identity.state == "missing" -> stringResource(R.string.github_settings_identity_missing_hint)
        else -> null
    }
    val avatar = GitHubSettingsModel.avatarUrl(login)
    val leading: (@Composable () -> Unit)? = if (avatar == null) null else { { Avatar(avatar, login.orEmpty(), LodySize.avatarMd) } }
    SettingsLine(title, LodyIcons.Github, subtitle, leading = leading)
}

/** A Settings row whose whole line toggles; the switch only draws the state. */
@Composable
internal fun GitSwitchLine(title: String, subtitle: String?, checked: Boolean, enabled: Boolean, leading: @Composable () -> Unit, onChange: (Boolean) -> Unit) {
    val colors = LodyTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (subtitle == null) LodySize.controlLg else LodySize.listRowTwoLine)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        leading()
        Column(Modifier.weight(1f)) {
            Text(title, style = LodyTheme.typography.body, color = if (enabled || checked) colors.textPrimary else colors.textSecondary)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = LodyTheme.typography.footnote, color = colors.textSecondary)
        }
        LodySettingsSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun GitHint(text: String) {
    Text(text, style = LodyTheme.typography.footnote, color = LodyTheme.colors.textSecondary,
        modifier = Modifier.padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm))
}

@Composable
internal fun GitNotice(text: String, onRetry: (() -> Unit)?) {
    val colors = LodyTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
        Icon(LodyIcons.Alert, null, Modifier.size(LodyIconSize.md), tint = colors.textSecondary)
        Text(text, Modifier.weight(1f), style = LodyTheme.typography.footnote, color = colors.textSecondary)
        if (onRetry != null) LodyGlassCapsuleButton(stringResource(R.string.chat_retry), onRetry)
    }
}
