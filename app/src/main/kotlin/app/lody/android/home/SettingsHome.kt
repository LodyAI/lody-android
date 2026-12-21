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
import app.lody.android.auth.AccountController
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.cloud.WorkspaceBilling
import app.lody.android.create.CreationService
import app.lody.android.designsystem.*
import app.lody.android.e2ee.AndroidPasskeyBridge
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.create.CreateEncryptedWorkspaceScreen
import app.lody.android.e2ee.machines.E2eeMachinesScreen
import app.lody.android.e2ee.pairing.E2eePairingRole
import app.lody.android.e2ee.recovery.RecoveryVaultScreen
import app.lody.android.e2ee.settings.E2eeExtendedGateway
import app.lody.android.e2ee.settings.SecuritySettingsScreen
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
) {
    internal var e2eeStore: E2eeSessionStore? = null
        private set
    internal var passkeyBridge: AndroidPasskeyBridge? = null
        private set
    internal var e2eeExtendedGateway: E2eeExtendedGateway? = null
        private set
    internal var accountController: AccountController? = null
        private set
    internal var workspaceBilling: WorkspaceBilling? = null
        private set
    internal var onSelectWorkspace: ((Workspace) -> Unit)? = null
        private set
    internal var onPairDevice: ((E2eePairingRole) -> Unit)? = null
        private set

    internal constructor(
        creation: CreationService? = null,
        agentProviders: AgentProviderService? = null,
        roleSettings: RoleSettingsService? = null,
        shortcutSettings: ShortcutSettingsService? = null,
        settingsCache: SettingsSnapshotStore? = null,
        githubSettings: GitHubSettingsService? = null,
        workspace: WorkspaceOrganizationService? = null,
        machines: MachinesService? = null,
        projectVisibility: ProjectVisibilityService? = null,
        projectSettings: ProjectSettingsService? = null,
        usage: UsageService? = null,
        e2eeStore: E2eeSessionStore? = null,
        passkeyBridge: AndroidPasskeyBridge? = null,
        e2eeExtendedGateway: E2eeExtendedGateway? = null,
        accountController: AccountController? = null,
        workspaceBilling: WorkspaceBilling? = null,
        onSelectWorkspace: ((Workspace) -> Unit)? = null,
        onPairDevice: ((E2eePairingRole) -> Unit)? = null,
    ) : this(
        creation = creation,
        agentProviders = agentProviders,
        roleSettings = roleSettings,
        shortcutSettings = shortcutSettings,
        settingsCache = settingsCache,
        githubSettings = githubSettings,
        workspace = workspace,
        machines = machines,
        projectVisibility = projectVisibility,
        projectSettings = projectSettings,
        usage = usage,
    ) {
        this.e2eeStore = e2eeStore
        this.passkeyBridge = passkeyBridge
        this.e2eeExtendedGateway = e2eeExtendedGateway
        this.accountController = accountController
        this.workspaceBilling = workspaceBilling
        this.onSelectWorkspace = onSelectWorkspace
        this.onPairDevice = onPairDevice
    }
}

/** Active page inside Settings navigation; [Root] renders the caller's host root. */
enum class SettingsPage {
    Root,
    Preferences,
    General,
    Shortcuts,
    GitIntegrations,
    Members,
    Machines,
    Projects,
    Roles,
    Agents,
    Usage,
    About,
    Diagnostics,
    Security,
    RecoveryVault,
    CreateEncryptedWorkspace,
    MachineOffers,
}

/** Pages Security & Encryption pushes; Back from them returns to Security when opened there. */
private val SecuritySubpages = setOf(SettingsPage.RecoveryVault, SettingsPage.MachineOffers, SettingsPage.CreateEncryptedWorkspace)

/** Shared navigation trigger injected by [SettingsNavigator] so all Settings roots can push E2EE pages. */
internal val LocalSettingsNavigate = staticCompositionLocalOf<((SettingsPage) -> Unit)?>(defaultFactory = { null })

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
    onBackBlockedChange: (Boolean) -> Unit = {},
    rootContent: @Composable () -> Unit,
) {
    val accountState = deps.accountController?.state?.collectAsState()?.value
    val closePage = { onPageChange(SettingsPage.Root) }
    var returnToSecurity by remember { mutableStateOf(false) }
    var blockBackSwipe by remember { mutableStateOf(false) }
    LaunchedEffect(page) {
        if (page == SettingsPage.Root || page == SettingsPage.Security) {
            returnToSecurity = false
        }
        if (page != SettingsPage.CreateEncryptedWorkspace && page != SettingsPage.RecoveryVault) {
            blockBackSwipe = false
        }
    }
    LaunchedEffect(blockBackSwipe) {
        onBackBlockedChange(blockBackSwipe)
    }
    DisposableEffect(Unit) {
        onDispose { onBackBlockedChange(false) }
    }
    val navigateTo: (SettingsPage) -> Unit = { target ->
        returnToSecurity = (page == SettingsPage.Security) && target in SecuritySubpages
        onPageChange(target)
    }
    val closeSubOrRoot = {
        if (returnToSecurity) {
            returnToSecurity = false
            onPageChange(SettingsPage.Security)
        } else {
            closePage()
        }
    }
    val backTarget = if (returnToSecurity && page in SecuritySubpages) {
        SettingsPage.Security
    } else {
        SettingsPage.Root
    }
    val back = rememberBackGesture(
        enabled = page != SettingsPage.Root && !blockBackSwipe,
        pages = { page.takeIf { it != SettingsPage.Root }?.let { it to backTarget } },
        onBack = closeSubOrRoot,
    )
    CompositionLocalProvider(LocalSettingsNavigate provides navigateTo) {
    BackGestureContent(
        page,
        back,
        isRoot = { it == SettingsPage.Root },
        modifier = modifier,
        transitionSpec = { pushTransition(popping = targetState == SettingsPage.Root || targetState == backTarget) },
        label = label,
    ) { destination ->
        val activeWorkspace = state.workspaces.firstOrNull { it.id == (scope?.workspaceId ?: state.workspaceId) }
        val isEncrypted = activeWorkspace?.contentMode == WorkspaceContentMode.E2EE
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
            SettingsPage.GitIntegrations -> GitIntegrationsScreen(deps.githubSettings, scope, onBack = closePage)
            SettingsPage.Members -> WorkspaceMembersScreen(
                deps.workspace,
                scope,
                state.workspaces.firstOrNull { it.id == scope?.workspaceId },
                onBack = closePage,
                onOpenSecurity = if (isEncrypted) ({ navigateTo(SettingsPage.Security) }) else null,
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
            SettingsPage.Agents -> AgentSettingsScreen(state, deps.agentProviders, scope, deps.settingsCache, onBack = closePage)
            SettingsPage.Usage -> AIUsageScreen(deps.usage, scope, onBack = closePage)
            SettingsPage.About -> AboutScreen(onBack = closePage)
            SettingsPage.Diagnostics -> DiagnosticsScreen(onBack = closePage)
            SettingsPage.Security -> SecuritySettingsScreen(
                e2eeStore = deps.e2eeStore,
                workspaceId = activeWorkspace?.id ?: scope?.workspaceId,
                workspaceName = activeWorkspace?.name ?: state.workspaceName,
                isEncryptedWorkspace = isEncrypted,
                extendedGateway = deps.e2eeExtendedGateway,
                onOpenRecoveryVault = { navigateTo(SettingsPage.RecoveryVault) },
                onOpenMachineOffers = { navigateTo(SettingsPage.MachineOffers) },
                onOpenCreateEncrypted = { navigateTo(SettingsPage.CreateEncryptedWorkspace) },
                onApproveNewDevice = deps.onPairDevice?.let { open ->
                    { open(E2eePairingRole.Approver) }
                },
                onBack = closePage,
            )
            SettingsPage.RecoveryVault -> RecoveryVaultScreen(
                e2eeStore = deps.e2eeStore,
                passkeyBridge = deps.passkeyBridge,
                workspaceId = activeWorkspace?.id ?: scope?.workspaceId,
                userId = scope?.accountId ?: state.accountEmail,
                userDisplayName = state.accountName.ifBlank { state.accountEmail },
                extendedGateway = deps.e2eeExtendedGateway,
                onBackBlockedChange = { blockBackSwipe = it },
                onBack = closeSubOrRoot,
            )
            SettingsPage.CreateEncryptedWorkspace -> CreateEncryptedWorkspaceScreen(
                e2eeStore = deps.e2eeStore,
                passkeyBridge = deps.passkeyBridge,
                userId = scope?.accountId ?: accountState?.account?.id,
                userDisplayName = state.accountName.ifBlank { state.accountEmail },
                accountController = deps.accountController,
                workspaceBilling = deps.workspaceBilling,
                onSelectWorkspace = deps.onSelectWorkspace,
                onBackBlockedChange = { blockBackSwipe = it },
                onBack = closeSubOrRoot,
            )
            SettingsPage.MachineOffers -> E2eeMachinesScreen(
                e2eeStore = deps.e2eeStore,
                workspaceId = activeWorkspace?.id ?: scope?.workspaceId,
                isEncryptedWorkspace = isEncrypted,
                extendedGateway = deps.e2eeExtendedGateway,
                onBack = closeSubOrRoot,
            )
        }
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
    onGitIntegrations: () -> Unit,
    onProjects: () -> Unit,
    onMembers: () -> Unit,
    onUsage: () -> Unit,
    onAbout: () -> Unit,
    onDiagnostics: (() -> Unit)? = null,
    onGeneral: () -> Unit = {},
    onMachines: () -> Unit = {},
    onSecurity: (() -> Unit)? = null,
) {
    var sheet by remember { mutableStateOf<String?>(null) }
    val onCreateWorkspace = LocalCreateWorkspace.current
    val settingsNavigate = LocalSettingsNavigate.current
    val openSecurity: () -> Unit = onSecurity ?: { settingsNavigate?.let { it(SettingsPage.Security) } }
    val openDiagnostics: () -> Unit = onDiagnostics ?: { settingsNavigate?.let { it(SettingsPage.Diagnostics) } }
    val context = LocalContext.current
    val notificationTitle = stringResource(R.string.settings_test_notification_title)
    val notificationBody = stringResource(R.string.settings_test_notification_body)
    var developer by remember { mutableStateOf(RoostPreferences.developer(context)) }
    var roost by remember { mutableStateOf(RoostPreferences.experiment(context)) }
    var rustExposure by remember { mutableStateOf(app.lody.android.runtime.rust.RustRuntimePreferences.rustExposureEnabled(context)) }
    var webViewFallback by remember { mutableStateOf(app.lody.android.runtime.rust.RustRuntimePreferences.webViewFallback(context)) }
    val currentWorkspace = state.workspaces.firstOrNull { it.id == state.workspaceId }
    val hasWorkspace = state.workspaceId != null && currentWorkspace != null
    val isEncrypted = currentWorkspace?.contentMode == WorkspaceContentMode.E2EE
    // Rows scroll under the floating glass bars, which sample them; contentPadding keeps the ends clear.
    LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
        item {
            SettingsGroup {
                SettingsLine(state.accountName.ifEmpty { "—" }, LodyIcons.User, state.accountEmail, onClick = { sheet = "account" }, leading = {
                    Avatar(state.accountImage, state.accountName.ifEmpty { "?" }, LodySize.avatarLg)
                })
            }
        }
        // Desktop's personal group has no heading.
        item {
            SettingsGroup {
                SettingsLine(stringResource(R.string.settings_preferences), LodyIcons.Settings, onClick = onPreferences)
            }
        }
        item {
            if (hasWorkspace) {
                SettingsGroup(stringResource(R.string.settings_workspace_named, state.workspaceName)) {
                    SettingsLine(stringResource(R.string.settings_workspace_general), LodyIcons.ProjectGroup, onClick = onGeneral)
                    SettingsLine(stringResource(R.string.workspace_members_title), LodyIcons.Users, onClick = onMembers)
                    if (isEncrypted) {
                        SettingsLine(stringResource(R.string.e2ee_security_title), LodyIcons.PermissionDefault, onClick = openSecurity)
                    }
                    SettingsLine(stringResource(R.string.machines_title), LodyIcons.Desktop, onClick = onMachines)
                    SettingsLine(stringResource(R.string.settings_projects), LodyIcons.Folder, onClick = onProjects)
                    SettingsLine(stringResource(R.string.settings_git_integrations), LodyIcons.Branch, onClick = onGitIntegrations)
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
        if (hasWorkspace) {
            item {
                SettingsGroup(stringResource(R.string.settings_section_agent)) {
                    SettingsLine(stringResource(R.string.settings_agents), LodyIcons.Sparkles, onClick = onAgents)
                    SettingsLine(stringResource(R.string.settings_roles), LodyIcons.User, onClick = onRoles)
                    SettingsLine(stringResource(R.string.settings_shortcuts), LodyIcons.File, onClick = onShortcuts)
                }
            }
            item {
                SettingsGroup(stringResource(R.string.settings_section_usage_billing)) {
                    SettingsLine(stringResource(R.string.settings_usage), LodyIcons.ChartNoAxesCombined, onClick = onUsage)
                }
            }
        }
        item {
            SettingsGroup {
                SettingsLine(stringResource(R.string.settings_about), LodyIcons.Info, stringResource(R.string.settings_about_hint), onAbout)
                SettingsLine(stringResource(R.string.diagnostics_title), LodyIcons.Activity, onClick = openDiagnostics)
            }
        }
        // Always the last group; the Roost beta switch follows Developer mode only while it is on.
        item {
            SettingsGroup {
                SettingsLine(stringResource(R.string.settings_developer_mode), LodyIcons.Settings, trailing = {
                    LodySettingsSwitch(checked = developer, onCheckedChange = {
                        developer = it
                        RoostPreferences.setDeveloper(context, it)
                    })
                })
                if (developer) {
                    SettingsLine(stringResource(R.string.settings_roost_history), LodyIcons.Server,
                        subtitle = stringResource(R.string.settings_roost_history_hint), trailing = {
                            LodySettingsSwitch(checked = roost, onCheckedChange = {
                                roost = it
                                RoostPreferences.setExperiment(context, it)
                            })
                        })
                    SettingsLine(stringResource(R.string.settings_rust_runtime), LodyIcons.Lock,
                        subtitle = stringResource(R.string.settings_rust_runtime_hint), trailing = {
                            LodySettingsSwitch(checked = rustExposure, onCheckedChange = {
                                rustExposure = it
                                app.lody.android.runtime.rust.RustRuntimePreferences.setRustExposureEnabled(context, it)
                            })
                        })
                    SettingsLine(stringResource(R.string.settings_webview_fallback), LodyIcons.Lock,
                        subtitle = stringResource(R.string.settings_webview_fallback_hint), trailing = {
                            LodySettingsSwitch(checked = webViewFallback, onCheckedChange = {
                                webViewFallback = it
                                app.lody.android.runtime.rust.RustRuntimePreferences.setWebViewFallback(context, it)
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
