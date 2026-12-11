package app.lody.android.home

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.lody.android.R
import app.lody.android.create.CreationService
import app.lody.android.designsystem.*
import app.lody.android.navigation.BackGestureContent
import app.lody.android.navigation.pushTransition
import app.lody.android.navigation.rememberBackGesture
import app.lody.android.notifications.lodyNotificationsBlocked
import app.lody.android.notifications.postLodyNotification
import app.lody.android.runtime.RoostPreferences
import app.lody.android.runtime.RuntimeScope

/** Shared services backing Settings sub-pages across compact Home and regular-width modal hosts. */
@Immutable
class SettingsDependencies(
    val creation: CreationService? = null,
    val agentProviders: AgentProviderService? = null,
    val roleSettings: RoleSettingsService? = null,
    val shortcutSettings: ShortcutSettingsService? = null,
    val settingsCache: SettingsSnapshotStore? = null,
    val githubSettings: GitHubSettingsService? = null,
    val workspace: WorkspaceOrganizationService? = null,
    val machines: MachinesService? = null,
    val projectVisibility: ProjectVisibilityService? = null,
    val projectSettings: ProjectSettingsService? = null,
    val usage: UsageService? = null,
)

/** Active page inside Settings navigation; [Root] renders the caller's host root. */
enum class SettingsPage { Root, Preferences, General, Shortcuts, GitHub, Members, Machines, Projects, Roles, Agents, Usage, About }

/**
 * Shared push/back Settings sub-page navigator reused by both compact `ChatListScreen` and
 * regular-width `SettingsModalHost`, keeping every route in one place.
 */
@Composable
internal fun SettingsNavigator(
    page: SettingsPage,
    onPageChange: (SettingsPage) -> Unit,
    state: ChatListUiState,
    deps: SettingsDependencies,
    scope: RuntimeScope?,
    modifier: Modifier = Modifier,
    label: String = "settings-navigation",
    rootContent: @Composable () -> Unit,
) {
    val closePage = { onPageChange(SettingsPage.Root) }
    val back = rememberBackGesture(
        enabled = page != SettingsPage.Root,
        pages = { page.takeIf { it != SettingsPage.Root }?.let { it to SettingsPage.Root } },
        onBack = closePage,
    )
    BackGestureContent(
        page,
        back,
        isRoot = { it == SettingsPage.Root },
        modifier = modifier,
        transitionSpec = { pushTransition(popping = targetState == SettingsPage.Root) },
        label = label,
    ) { destination ->
        when (destination) {
            SettingsPage.Root -> rootContent()
            SettingsPage.Preferences -> PreferencesScreen(accountId = scope?.accountId, onBack = closePage)
            SettingsPage.General -> WorkspaceGeneralScreen(
                deps.workspace,
                scope,
                state.workspaces.firstOrNull { it.id == scope?.workspaceId },
                onBack = closePage,
            )
            SettingsPage.Shortcuts -> ShortcutsScreen(state, deps.shortcutSettings, scope, deps.settingsCache, onBack = closePage)
            SettingsPage.GitHub -> GitHubSettingsScreen(deps.githubSettings, scope, onBack = closePage)
            SettingsPage.Members -> WorkspaceMembersScreen(
                deps.workspace,
                scope,
                state.workspaces.firstOrNull { it.id == scope?.workspaceId },
                onBack = closePage,
            )
            SettingsPage.Machines -> MachinesScreen(
                deps.machines,
                scope,
                state.workspaces.firstOrNull { it.id == scope?.workspaceId },
                deps.settingsCache,
                onBack = closePage,
            )
            SettingsPage.Projects -> ProjectGroupsScreen(state, deps.creation, scope, deps.projectVisibility, deps.settingsCache, deps.projectSettings, onBack = closePage)
            SettingsPage.Roles -> RolesScreen(state, deps.roleSettings, scope, deps.settingsCache, onBack = closePage)
            SettingsPage.Agents -> AgentSettingsScreen(state, deps.agentProviders, scope, onBack = closePage)
            SettingsPage.Usage -> AIUsageScreen(deps.usage, scope, onBack = closePage)
            SettingsPage.About -> AboutScreen(onBack = closePage)
        }
    }
}

/** Replaces any previous test notification instead of stacking a new one per tap. */
private const val TEST_NOTIFICATION_ID = 1001

/** iOS SettingsSections ordering, with native General / Members pages and account sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsHome(
    state: ChatListUiState,
    padding: PaddingValues,
    onSignOut: () -> Unit,
    onAgents: () -> Unit,
    onPreferences: () -> Unit,
    onRoles: () -> Unit,
    onShortcuts: () -> Unit,
    onGitHub: () -> Unit,
    onProjects: () -> Unit,
    onMembers: () -> Unit,
    onUsage: () -> Unit,
    onAbout: () -> Unit,
    onGeneral: () -> Unit = {},
    onMachines: () -> Unit = {},
) {
    var sheet by remember { mutableStateOf<String?>(null) }
    val onCreateWorkspace = LocalCreateWorkspace.current
    val context = LocalContext.current
    val notificationTitle = stringResource(R.string.settings_test_notification_title)
    val notificationBody = stringResource(R.string.settings_test_notification_body)
    var developer by remember { mutableStateOf(RoostPreferences.developer(context)) }
    var roost by remember { mutableStateOf(RoostPreferences.experiment(context)) }
    var rustRuntime by remember { mutableStateOf(app.lody.android.runtime.rust.RustRuntimePreferences.experiment(context)) }
    val hasWorkspace = state.workspaceId != null && state.workspaces.any { it.id == state.workspaceId }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
        item {
            SettingsGroup {
                SettingsLine(state.accountName.ifEmpty { "—" }, LodyIcons.User, state.accountEmail, onClick = { sheet = "account" }, leading = {
                    Avatar(state.accountImage, state.accountName.ifEmpty { "?" }, LodySize.avatarLg)
                })
            }
        }
        item {
            SettingsGroup(stringResource(R.string.settings_personal)) {
                SettingsLine(stringResource(R.string.settings_preferences), LodyIcons.Settings, onClick = onPreferences)
            }
        }
        item {
            if (hasWorkspace) {
                SettingsGroup(stringResource(R.string.settings_workspace_named, state.workspaceName)) {
                    SettingsLine(stringResource(R.string.settings_workspace_general), LodyIcons.ProjectGroup, onClick = onGeneral)
                    SettingsLine(stringResource(R.string.workspace_members_title), LodyIcons.Users, onClick = onMembers)
                    SettingsLine(stringResource(R.string.machines_title), LodyIcons.Desktop, onClick = onMachines)
                    SettingsLine(stringResource(R.string.settings_agents), LodyIcons.Sparkles, onClick = onAgents)
                    SettingsLine(stringResource(R.string.settings_roles), LodyIcons.User, onClick = onRoles)
                    SettingsLine(stringResource(R.string.settings_shortcuts), LodyIcons.File, onClick = onShortcuts)
                    SettingsLine(stringResource(R.string.settings_projects), LodyIcons.Folder, onClick = onProjects)
                    SettingsLine(stringResource(R.string.settings_github), LodyIcons.Github, onClick = onGitHub)
                    SettingsLine(stringResource(R.string.settings_usage), LodyIcons.StateRunning, onClick = onUsage)
                }
            } else {
                SettingsGroup(stringResource(R.string.home_settings_workspace)) {
                    SettingsLine(stringResource(R.string.home_no_workspaces), LodyIcons.ProjectGroup)
                    if (onCreateWorkspace != null) {
                        SettingsLine(stringResource(R.string.workspace_create_title), LodyIcons.Plus, onClick = onCreateWorkspace)
                    }
                }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.settings_additional)) {
                SettingsLine(stringResource(R.string.settings_about), LodyIcons.Info, stringResource(R.string.settings_about_hint), onAbout)
            }
        }
        // Always the last group; the Roost beta switch follows Developer mode only while it is on.
        item {
            SettingsGroup {
                SettingsLine(stringResource(R.string.settings_developer_mode), LodyIcons.Settings, trailing = {
                    Switch(checked = developer, onCheckedChange = {
                        developer = it
                        RoostPreferences.setDeveloper(context, it)
                    })
                })
                if (developer) {
                    SettingsLine(stringResource(R.string.settings_roost_history), LodyIcons.Server,
                        subtitle = stringResource(R.string.settings_roost_history_hint), trailing = {
                            Switch(checked = roost, onCheckedChange = {
                                roost = it
                                RoostPreferences.setExperiment(context, it)
                            })
                        })
                    SettingsLine(stringResource(R.string.settings_rust_runtime), LodyIcons.Lock,
                        subtitle = stringResource(R.string.settings_rust_runtime_hint), trailing = {
                            Switch(checked = rustRuntime, onCheckedChange = {
                                rustRuntime = it
                                app.lody.android.runtime.rust.RustRuntimePreferences.setExperiment(context, it)
                            })
                        })
                    SettingsLine(stringResource(R.string.settings_test_notification), LodyIcons.Bell,
                        subtitle = stringResource(R.string.settings_test_notification_hint), onClick = {
                            if (lodyNotificationsBlocked(context)) {
                                Toast.makeText(context, R.string.settings_test_notification_blocked, Toast.LENGTH_LONG).show()
                            } else {
                                postLodyNotification(context, TEST_NOTIFICATION_ID, notificationTitle, notificationBody)
                            }
                        })
                }
            }
        }
    }
    if (sheet == "account") ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = LodyTheme.colors.bgBase) {
        SettingsHeading(state.accountName)
        TextButton(onClick = { sheet = null; onSignOut() }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.home_sign_out), color = LodyTheme.colors.dangerDefault)
        }
        Spacer(Modifier.height(LodySpacing.xxl))
    }
}

@Composable
internal fun SettingsHeading(title: String) {
    Text(title, style = LodyTheme.typography.footnote, color = LodyTheme.colors.textSecondary,
        modifier = Modifier.padding(horizontal = LodySpacing.xxl, vertical = LodySpacing.md))
}

@Composable
internal fun SettingsGroup(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm)) {
        if (title != null) Text(title, style = LodyTheme.typography.footnote, color = LodyTheme.colors.textSecondary,
            modifier = Modifier.padding(start = LodySpacing.sm, bottom = LodySpacing.sm))
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun SettingsLine(title: String, icon: ImageVector, subtitle: String? = null, onClick: (() -> Unit)? = null, leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = LodySize.controlLg)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
        if (leading != null) leading() else Icon(icon, null, Modifier.size(LodyIconSize.md), tint = LodyTheme.colors.textSecondary)
        Column(Modifier.weight(1f)) {
            Text(title, style = LodyTheme.typography.body, color = LodyTheme.colors.textPrimary)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = LodyTheme.typography.footnote, color = LodyTheme.colors.textSecondary)
        }
        if (trailing != null) trailing() else if (onClick != null) Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = LodyTheme.colors.textSecondary)
    }
}
