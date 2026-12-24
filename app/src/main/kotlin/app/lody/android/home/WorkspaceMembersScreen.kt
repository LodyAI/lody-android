package app.lody.android.home

import app.lody.android.rememberConfirmedActions
import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import app.lody.android.R
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.designsystem.*
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.launch

private val EMAIL = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

private fun roleLabel(role: String) = when (role) {
    "owner" -> R.string.workspace_members_role_owner
    "admin" -> R.string.workspace_members_role_admin
    else -> R.string.workspace_members_role_member
}

/**
 * Settings › Members (iOS `WorkspaceMembersController`, web Settings › Members): the signed-in member
 * first, roles, pending invitations, invite, role changes, removal and Leave. Encrypted workspaces
 * list their members read-only here; invitations, approvals and removal are managed in Security & Encryption.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceMembersScreen(
    service: WorkspaceOrganizationService?,
    scope: RuntimeScope?,
    workspace: Workspace?,
    onBack: () -> Unit,
    onOpenSecurity: (() -> Unit)? = null,
) {
    val state = remember(service, scope) { if (service != null && scope != null) WorkspaceMembersState(service, scope) else null }
    val colors = LodyTheme.colors
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val tasks = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val confirmed = rememberConfirmedActions(snackbar)
    var pulling by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<WorkspaceTeamMember?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var inviting by remember { mutableStateOf(false) }
    // An invitation that failed after its sheet closed; opening the sheet again restores it.
    var unsentInvite by remember(state) { mutableStateOf<UnsentInvite?>(null) }
    val encrypted = workspace?.contentMode == WorkspaceContentMode.E2EE
    val userId = scope?.accountId.orEmpty()
    val team = state?.team
    val failures = mapOf(
        R.string.workspace_members_role_failed to stringResource(R.string.workspace_members_role_failed),
        R.string.workspace_members_withdraw_failed to stringResource(R.string.workspace_members_withdraw_failed),
        R.string.workspace_members_remove_failed to stringResource(R.string.workspace_members_remove_failed),
        R.string.workspace_members_leave_failed to stringResource(R.string.workspace_members_leave_failed),
    )
    val copied = stringResource(R.string.workspace_members_link_copied)
    val invited = stringResource(R.string.workspace_members_invited)
    val left = stringResource(R.string.workspace_members_left)
    val inviteFailed = stringResource(R.string.workspace_members_invite_failed)
    val editInvite = stringResource(R.string.gitlab_edit)
    LaunchedEffect(state) { state?.refresh() }
    fun write(failure: Int, reread: Boolean = true, done: () -> Unit = {}, block: suspend (WorkspaceOrganizationService) -> Unit) {
        val current = state ?: return
        confirmed.run(failure = { failures.getValue(failure) }, onSuccess = done) {
            current.write(reread) { block(it) }?.let { throw WorkspaceMembersFailure(it) }
        }
    }
    Scaffold(containerColor = colors.bgBase, snackbarHost = { SnackbarHost(snackbar) }, topBar = {
        LodyGlassPageHeader(
            title = stringResource(R.string.workspace_members_title),
            backLabel = stringResource(R.string.settings_agent_back),
            onBack = onBack,
            pageColor = colors.bgBase,
        ) {
            if (team?.canInvite(userId, encrypted) == true) LodyRoundGlassButton(
                icon = LodyIcons.Plus,
                contentDescription = stringResource(R.string.workspace_members_invite),
                onClick = { inviting = true },
                fillAlpha = LodyOpacity.glassControlFill,
                enabled = state.busy.not(),
            )
        }
    }) { padding ->
        PullToRefreshBox(
            isRefreshing = pulling,
            onRefresh = { tasks.launch { pulling = true; try { state?.refresh() } finally { pulling = false } } },
            modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
        ) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + LodySpacing.xxl)) {
                if (state?.loading == true && team == null && !pulling) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (state?.failed == true) item(key = "notice") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                        Icon(LodyIcons.Alert, null, Modifier.size(LodyIconSize.md), tint = colors.textSecondary)
                        Text(stringResource(R.string.workspace_members_unavailable), Modifier.weight(1f), style = LodyTheme.typography.footnote, color = colors.textSecondary)
                        TextButton(onClick = { tasks.launch { state.refresh() } }) { Text(stringResource(R.string.chat_retry)) }
                    }
                }
                if (team == null) return@LazyColumn
                item(key = "members") {
                    SettingsGroup(stringResource(R.string.workspace_members_title)) {
                        team.sorted(userId).forEach { member ->
                            val name = member.name.ifBlank { member.email }
                            val title = if (member.userId == userId) "$name (${stringResource(R.string.workspace_members_you)})" else name
                            val manageable = !state.busy && team.canManage(member, userId, encrypted)
                            val key = "member:${member.id}"
                            Box {
                                SettingsLine(title, LodyIcons.User, member.email.takeIf { member.name.isNotBlank() },
                                    onClick = if (manageable) ({ menu = key }) else null,
                                    leading = { Avatar(member.image, name.ifEmpty { "?" }, LodySize.avatarMd) },
                                    trailing = { Text(stringResource(roleLabel(member.displayRole)), style = LodyTheme.typography.footnote, color = colors.textSecondary) })
                                DropdownMenu(expanded = menu == key, onDismissRequest = { menu = null }) {
                                    WorkspaceTeamRole.entries.forEach { role ->
                                        DropdownMenuItem(text = { Text(stringResource(roleLabel(role.wire))) },
                                            trailingIcon = { if (member.displayRole == role.wire) Icon(LodyIcons.Check, null, Modifier.size(LodyIconSize.sm)) },
                                            onClick = {
                                                menu = null
                                                if (member.displayRole != role.wire) write(R.string.workspace_members_role_failed) { it.updateRole(state.scope, member.id, role) }
                                            })
                                    }
                                    HorizontalDivider()
                                    DropdownMenuItem(text = { Text(stringResource(R.string.workspace_members_remove), color = colors.dangerDefault) },
                                        onClick = { menu = null; removing = member })
                                }
                            }
                        }
                    }
                    if (encrypted) {
                        MembersHint(stringResource(R.string.workspace_members_encrypted))
                        if (onOpenSecurity != null) {
                            SettingsGroup {
                                SettingsLine(stringResource(R.string.e2ee_security_title), LodyIcons.PermissionDefault, onClick = onOpenSecurity)
                            }
                        }
                    }
                }
                val pending = team.pending()
                if (pending.isNotEmpty() && !encrypted) item(key = "invitations") {
                    SettingsGroup(stringResource(R.string.workspace_members_invitations)) {
                        pending.forEach { invitation ->
                            val key = "invitation:${invitation.id}"
                            Box {
                                SettingsLine(invitation.email, LodyIcons.Mail, stringResource(roleLabel(if (invitation.role == "admin") "admin" else "member")),
                                    onClick = if (state.busy) null else ({ menu = key }), trailing = {})
                                DropdownMenu(expanded = menu == key, onDismissRequest = { menu = null }) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.workspace_members_copy_link)) },
                                        leadingIcon = { Icon(LodyIcons.Link, null, Modifier.size(LodyIconSize.sm)) },
                                        onClick = {
                                            menu = null
                                            clipboard.setText(AnnotatedString(invitation.link))
                                            tasks.launch { snackbar.showSnackbar(copied) }
                                        })
                                    if (team.canInvite(userId, encrypted)) DropdownMenuItem(
                                        text = { Text(stringResource(R.string.workspace_members_withdraw), color = colors.dangerDefault) },
                                        leadingIcon = { Icon(LodyIcons.Close, null, Modifier.size(LodyIconSize.sm), tint = colors.dangerDefault) },
                                        onClick = { menu = null; write(R.string.workspace_members_withdraw_failed) { it.cancelInvitation(state.scope, invitation.id) } })
                                }
                            }
                        }
                    }
                }
                val me = team.me(userId)
                if (!encrypted && me != null) item(key = "leave") {
                    SettingsGroup {
                        SettingsLine(stringResource(R.string.workspace_members_leave), LodyIcons.LogOut,
                            onClick = if (team.canLeave(userId, encrypted) && !state.busy) ({ leaving = true }) else null, trailing = {})
                    }
                    MembersHint(stringResource(if (me.isOwner) R.string.workspace_members_owner_hint else R.string.workspace_members_leave_hint))
                }
            }
        }
    }
    removing?.let { member ->
        ConfirmDialog(stringResource(R.string.workspace_members_remove_title), stringResource(R.string.workspace_members_remove_message),
            stringResource(R.string.workspace_members_remove), onDismiss = { removing = null }) {
            removing = null
            write(R.string.workspace_members_remove_failed) { it.remove(state!!.scope, member.id) }
        }
    }
    if (leaving) ConfirmDialog(stringResource(R.string.workspace_members_leave_title),
        stringResource(R.string.workspace_members_leave_message, workspace?.name.orEmpty()),
        stringResource(R.string.workspace_members_leave_confirm), onDismiss = { leaving = false }) {
        leaving = false
        write(R.string.workspace_members_leave_failed, reread = false, done = {
            android.widget.Toast.makeText(context, left, android.widget.Toast.LENGTH_SHORT).show()
            onBack()
        }) { it.leave(state!!.scope) }
    }
    if (inviting && state != null) InviteDialog(workspace?.name.orEmpty(), unsentInvite, onDismiss = { inviting = false; unsentInvite = null }) { address, role ->
        inviting = false
        unsentInvite = null
        confirmed.run(
            failure = { inviteFailed },
            action = editInvite,
            onAction = { inviting = true },
            onFailure = { unsentInvite = UnsentInvite(address, role, (it as? WorkspaceMembersFailure)?.code ?: "request_failed") },
            onSuccess = { tasks.launch { snackbar.showSnackbar(invited) } },
        ) {
            state.write { it.invite(state.scope, address, role) }?.let { throw WorkspaceMembersFailure(it) }
        }
    }
}

private data class UnsentInvite(val email: String, val role: WorkspaceTeamRole, val failure: String)

@Composable
private fun InviteDialog(workspaceName: String, unsent: UnsentInvite?, onDismiss: () -> Unit, onInvite: (String, WorkspaceTeamRole) -> Unit) {
    val colors = LodyTheme.colors
    var email by remember { mutableStateOf(unsent?.email.orEmpty()) }
    var role by remember { mutableStateOf(unsent?.role ?: WorkspaceTeamRole.MEMBER) }
    var failure by remember { mutableStateOf(unsent?.failure) }
    val valid = EMAIL.matches(email.trim())
    val limitReached = failure == "free_workspace_member_limit_reached"

    fun submit() {
        if (valid) onInvite(email.trim(), role)
    }

    LodyGlassFormSheet(
        title = stringResource(if (limitReached) R.string.workspace_members_limit_title else R.string.workspace_members_invite_title, workspaceName),
        closeLabel = stringResource(R.string.settings_agent_cancel),
        onDismiss = { if (limitReached) failure = null else onDismiss() },
    ) {
        if (limitReached) {
            LodyFormNotice(listOf(stringResource(R.string.workspace_members_limit_message)), LodyNoticeTone.Warning)
            LodyGlassCapsuleButton(stringResource(R.string.preview_ok), { failure = null }, Modifier.fillMaxWidth())
            return@LodyGlassFormSheet
        }
        LodyFormSection(header = stringResource(R.string.workspace_members_email)) {
            LodyFormTextField(
                value = email,
                onValueChange = { email = it.take(320); failure = null },
                placeholder = stringResource(R.string.workspace_members_email_placeholder),
                autoFocus = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(LodySize.touchTarget)
                .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill)
                .padding(LodySpacing.xs)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            WorkspaceTeamRole.entries.forEach { option ->
                val selected = role == option
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .then(if (selected) Modifier.lodyFloatingSelection() else Modifier)
                        .clip(CircleShape)
                        .selectable(selected = selected, role = Role.RadioButton) { role = option },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(roleLabel(option.wire)),
                        style = if (selected) LodyTheme.typography.bodyEmphasis else LodyTheme.typography.body,
                        color = if (selected) colors.textPrimary else colors.textSecondary,
                    )
                }
            }
        }
        Text(
            stringResource(if (role == WorkspaceTeamRole.ADMIN) R.string.workspace_members_role_hint_admin else R.string.workspace_members_role_hint_member),
            style = LodyTheme.typography.footnote,
            color = colors.textSecondary,
            modifier = Modifier.padding(horizontal = LodySpacing.sm),
        )
        if (failure != null) {
            LodyFormNotice(listOf(stringResource(R.string.workspace_members_invite_failed)), LodyNoticeTone.Danger)
        }
        LodyGlassCapsuleButton(
            text = stringResource(R.string.workspace_members_invite_action),
            onClick = ::submit,
            modifier = Modifier.fillMaxWidth(),
            enabled = valid,
        )
    }
}

@Composable
private fun ConfirmDialog(title: String, message: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    LodyGlassFormSheet(
        title = title,
        closeLabel = stringResource(R.string.settings_agent_cancel),
        onDismiss = onDismiss,
    ) {
        Text(
            message,
            style = LodyTheme.typography.footnote,
            color = LodyTheme.colors.textSecondary,
            modifier = Modifier.padding(horizontal = LodySpacing.xs),
        )
        LodyGlassCapsuleButton(
            text = confirm,
            onClick = onConfirm,
            modifier = Modifier.fillMaxWidth(),
            role = LodyGlassButtonRole.Destructive,
        )
    }
}

@Composable
private fun MembersHint(text: String) {
    Text(text, style = LodyTheme.typography.footnote, color = LodyTheme.colors.textSecondary,
        modifier = Modifier.padding(horizontal = LodySpacing.xxl, vertical = LodySpacing.xs))
}
