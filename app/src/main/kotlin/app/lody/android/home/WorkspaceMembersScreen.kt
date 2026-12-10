package app.lody.android.home

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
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
 * list their members read-only; their management stays on desktop.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceMembersScreen(service: WorkspaceOrganizationService?, scope: RuntimeScope?, workspace: Workspace?, onBack: () -> Unit) {
    val state = remember(service, scope) { if (service != null && scope != null) WorkspaceMembersState(service, scope) else null }
    val colors = LodyTheme.colors
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val tasks = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var pulling by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<WorkspaceTeamMember?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var inviting by remember { mutableStateOf(false) }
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
    LaunchedEffect(state) { state?.refresh() }
    fun write(failure: Int, reread: Boolean = true, done: () -> Unit = {}, block: suspend (WorkspaceOrganizationService) -> Unit) {
        val current = state ?: return
        tasks.launch {
            if (current.write(reread) { block(it) } == null) done()
            else snackbar.showSnackbar(failures.getValue(failure))
        }
    }
    Scaffold(containerColor = colors.bgBase, snackbarHost = { SnackbarHost(snackbar) }, topBar = {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = LodySpacing.sm), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(LodyIcons.Back, stringResource(R.string.settings_agent_back)) }
            Text(stringResource(R.string.workspace_members_title), Modifier.weight(1f), style = LodyTheme.typography.headline, color = colors.textPrimary)
            if (team?.canInvite(userId, encrypted) == true) IconButton(onClick = { inviting = true }, enabled = state.busy.not()) {
                Icon(LodyIcons.Plus, stringResource(R.string.workspace_members_invite))
            }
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
                    if (encrypted) MembersHint(stringResource(R.string.workspace_members_encrypted))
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
    if (inviting && state != null) InviteDialog(workspace?.name.orEmpty(), state, onDismiss = { inviting = false }) {
        inviting = false
        tasks.launch { snackbar.showSnackbar(invited) }
    }
}

@Composable
private fun InviteDialog(workspaceName: String, state: WorkspaceMembersState, onDismiss: () -> Unit, onInvited: () -> Unit) {
    val tasks = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var role by remember { mutableStateOf(WorkspaceTeamRole.MEMBER) }
    var failure by remember { mutableStateOf<String?>(null) }
    val valid = EMAIL.matches(email.trim())
    if (failure == "free_workspace_member_limit_reached") {
        AlertDialog(onDismissRequest = { failure = null }, containerColor = LodyTheme.colors.bgOverlay,
            title = { Text(stringResource(R.string.workspace_members_limit_title)) },
            text = { Text(stringResource(R.string.workspace_members_limit_message)) },
            confirmButton = { LodyTextButton(onClick = { failure = null }) { Text(stringResource(R.string.preview_ok)) } })
        return
    }
    AlertDialog(
        onDismissRequest = { if (!state.busy) onDismiss() },
        containerColor = LodyTheme.colors.bgOverlay,
        title = { Text(stringResource(R.string.workspace_members_invite_title, workspaceName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                OutlinedTextField(email, { email = it.take(320); failure = null }, Modifier.fillMaxWidth(), enabled = !state.busy, singleLine = true,
                    label = { Text(stringResource(R.string.workspace_members_email)) },
                    placeholder = { Text(stringResource(R.string.workspace_members_email_placeholder)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                Text(stringResource(R.string.workspace_members_role_label), style = LodyTheme.typography.footnote, color = LodyTheme.colors.textSecondary)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    WorkspaceTeamRole.entries.forEachIndexed { index, option ->
                        SegmentedButton(selected = role == option, onClick = { role = option }, enabled = !state.busy,
                            shape = SegmentedButtonDefaults.itemShape(index, WorkspaceTeamRole.entries.size)) {
                            Text(stringResource(roleLabel(option.wire)))
                        }
                    }
                }
                Text(stringResource(if (role == WorkspaceTeamRole.ADMIN) R.string.workspace_members_role_hint_admin else R.string.workspace_members_role_hint_member),
                    style = LodyTheme.typography.footnote, color = LodyTheme.colors.textSecondary)
                if (failure != null) Text(stringResource(R.string.workspace_members_invite_failed), style = LodyTheme.typography.footnote, color = LodyTheme.colors.dangerDefault)
            }
        },
        confirmButton = {
            LodyTextButton(enabled = valid && !state.busy, onClick = {
                tasks.launch {
                    val address = email.trim()
                    val result = state.write { it.invite(state.scope, address, role) }
                    if (result == null) onInvited() else failure = result
                }
            }) { Text(stringResource(R.string.workspace_members_invite_action)) }
        },
        dismissButton = { LodyTextButton(onClick = onDismiss, enabled = !state.busy) { Text(stringResource(R.string.settings_agent_cancel)) } },
    )
}

@Composable
private fun ConfirmDialog(title: String, message: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = LodyTheme.colors.bgOverlay,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { LodyTextButton(onClick = onConfirm) { Text(confirm, color = LodyTheme.colors.dangerDefault) } },
        dismissButton = { LodyTextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_agent_cancel)) } },
    )
}

@Composable
private fun MembersHint(text: String) {
    Text(text, style = LodyTheme.typography.footnote, color = LodyTheme.colors.textSecondary,
        modifier = Modifier.padding(horizontal = LodySpacing.xxl, vertical = LodySpacing.xs))
}
