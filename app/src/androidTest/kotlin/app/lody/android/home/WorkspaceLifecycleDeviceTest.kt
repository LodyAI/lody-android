package app.lody.android.home

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.R
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceRole
import app.lody.android.cloud.WorkspaceCreationAvailability
import app.lody.android.cloud.WorkspaceDeleteBillingGuard
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.ComposerMotionProbeActivity
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class WorkspaceLifecycleDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ui = instrumentation.uiAutomation
    private val context = instrumentation.targetContext

    private fun rootNodes(): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        fun collect(node: AccessibilityNodeInfo?) {
            if (node == null) return
            out += node
            for (i in 0 until node.childCount) collect(node.getChild(i))
        }
        val windows = ui.windows
        if (windows.isNotEmpty()) {
            windows.forEach { collect(it.root) }
        } else {
            collect(ui.rootInActiveWindow)
        }
        return out
    }

    private fun waitForNode(
        description: String,
        timeoutMs: Long = 5_000L,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            val match = rootNodes().firstOrNull(predicate)
            if (match != null) return match
            Thread.sleep(60)
        }
        val dump = rootNodes().mapNotNull { node ->
            val t = node.text?.toString()?.takeIf { it.isNotBlank() }
            val cd = node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            if (t == null && cd == null) null else "text=$t cd=$cd cls=${node.className} click=${node.isClickable} enabled=${node.isEnabled}"
        }.joinToString("\n")
        fail("Timed out waiting for $description\nNodes:\n$dump")
        error("unreachable")
    }

    private fun waitForText(text: String, timeoutMs: Long = 5_000L): AccessibilityNodeInfo =
        waitForNode("text '$text'", timeoutMs) { it.text?.toString() == text }

    private fun waitForClickableWithText(text: String, timeoutMs: Long = 5_000L): AccessibilityNodeInfo =
        waitForNode("clickable '$text'", timeoutMs) { node ->
            node.isClickable && node.isEnabled && (
                node.text?.toString() == text ||
                    node.contentDescription?.toString() == text ||
                    hasDescendantText(node, text)
                )
        }

    private fun hasDescendantText(node: AccessibilityNodeInfo, target: String): Boolean {
        if (node.text?.toString() == target || node.contentDescription?.toString() == target) return true
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (hasDescendantText(child, target)) return true
        }
        return false
    }

    private fun setText(node: AccessibilityNodeInfo, value: String) {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        assertTrue("ACTION_SET_TEXT failed", node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
        instrumentation.waitForIdleSync()
    }

    private fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var cur: AccessibilityNodeInfo? = node
        while (cur != null) {
            if (cur.isClickable) return cur
            cur = cur.parent
        }
        return node
    }

    @Test
    fun createRenameDeleteAndLeaveWorkspaceFlowsWorkThroughNormalEntries() {
        val composed = CountDownLatch(1)
        var createdCount = 0
        val deletedIds = mutableListOf<String>()
        val leftIds = mutableListOf<String>()

        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        SideEffect { composed.countDown() }
                        var workspaces by remember {
                            mutableStateOf(
                                listOf(
                                    Workspace("ws_1", "Alpha Team", contentMode = WorkspaceContentMode.PLAINTEXT),
                                    Workspace("ws_2", "Beta Team", contentMode = WorkspaceContentMode.PLAINTEXT),
                                ),
                            )
                        }
                        var selectedId by remember { mutableStateOf("ws_1") }
                        var activeTab by remember { mutableStateOf(HomeTab.Chats) }
                        var settingsPage by remember { mutableStateOf(SettingsPage.Root) }
                        var creating by remember { mutableStateOf(false) }

                        val active = workspaces.firstOrNull { it.id == selectedId }
                        // Consistent role model across General and Members:
                        // ws_1 & newly created workspaces -> OWNER; ws_2 -> MEMBER (can leave, read-only General).
                        val organizationService = remember {
                            object : WorkspaceOrganizationService {
                                private fun roleFor(workspaceId: String) =
                                    if (workspaceId == "ws_2") WorkspaceRole.MEMBER else WorkspaceRole.OWNER

                                override suspend fun team(scope: RuntimeScope): WorkspaceTeam {
                                    val myRole = roleFor(scope.workspaceId)
                                    val members = if (myRole == WorkspaceRole.OWNER) {
                                        listOf(WorkspaceTeamMember("m_me", "u1", "Alice", "alice@lody.ai", null, "owner"))
                                    } else {
                                        listOf(
                                            WorkspaceTeamMember("m_owner", "u_other", "Owner", "owner@lody.ai", null, "owner"),
                                            WorkspaceTeamMember("m_me", "u1", "Alice", "alice@lody.ai", null, "member"),
                                        )
                                    }
                                    return WorkspaceTeam(members = members, invitations = emptyList())
                                }

                                override suspend fun invite(scope: RuntimeScope, email: String, role: WorkspaceTeamRole) {}
                                override suspend fun cancelInvitation(scope: RuntimeScope, invitationId: String) {}
                                override suspend fun updateRole(scope: RuntimeScope, memberId: String, role: WorkspaceTeamRole) {}
                                override suspend fun remove(scope: RuntimeScope, memberId: String) {}
                                override suspend fun leave(scope: RuntimeScope) {
                                    leftIds += scope.workspaceId
                                    val remaining = workspaces.filter { it.id != scope.workspaceId }
                                    workspaces = remaining
                                    selectedId = remaining.firstOrNull()?.id.orEmpty()
                                }

                                override suspend fun creationAvailability(userId: String) =
                                    WorkspaceCreationAvailability(canCreateFree = true, current = workspaces.size, limit = 5, hasPendingWorkspace = false)

                                override suspend fun createWorkspace(userId: String, name: String): Workspace {
                                    createdCount += 1
                                    val next = Workspace("ws_new_$createdCount", name, contentMode = WorkspaceContentMode.PLAINTEXT)
                                    workspaces = workspaces + next
                                    selectedId = next.id
                                    return next
                                }

                                override suspend fun loadGeneralAccess(scope: RuntimeScope) =
                                    WorkspaceGeneralAccess.resolve(roleFor(scope.workspaceId), guard = null)

                                override suspend fun renameWorkspace(scope: RuntimeScope, name: String) {
                                    workspaces = workspaces.map { if (it.id == scope.workspaceId) it.copy(name = name) else it }
                                }

                                override suspend fun uploadWorkspaceIcon(scope: RuntimeScope, jpegBytes: ByteArray): String {
                                    val url = "https://worker.lody.ai/api/avatars/uploaded"
                                    workspaces = workspaces.map { if (it.id == scope.workspaceId) it.copy(image = url) else it }
                                    return url
                                }

                                override suspend fun deleteWorkspace(scope: RuntimeScope, encrypted: Boolean) {
                                    deletedIds += scope.workspaceId
                                    val remaining = workspaces.filter { it.id != scope.workspaceId }
                                    workspaces = remaining
                                    selectedId = remaining.firstOrNull()?.id.orEmpty()
                                }
                            }
                        }

                        val state = ChatListUiState(
                            workspaceName = active?.name ?: "Lody",
                            initial = (active?.name ?: "L").take(1),
                            sync = HomeSyncState.Live,
                            accountName = "Alice",
                            accountEmail = "alice@lody.ai",
                            timeline = emptyList(),
                            snapshot = null,
                            userId = "u1",
                            projects = emptyList(),
                            placeholder = "",
                            workspaces = workspaces,
                            workspaceId = active?.id,
                        )
                        val deps = SettingsDependencies(workspace = organizationService)

                        if (creating) {
                            CreateWorkspaceScreen(
                                userId = "u1",
                                service = organizationService,
                                onBack = { creating = false },
                            )
                        } else {
                            CompositionLocalProvider(LocalCreateWorkspace provides { creating = true }) {
                                ChatListScreen(
                                    state = state,
                                    onSelectWorkspace = { selectedId = it.id },
                                    onSignOut = {},
                                    onOpenChat = {},
                                    onNewChat = {},
                                    settingsDeps = deps,
                                    scope = active?.let { RuntimeScope("u1", it.id) },
                                    hostMode = HomeListHostMode.Compact(
                                        activeTab = activeTab,
                                        onSelectTab = { activeTab = it },
                                        settingsPage = settingsPage,
                                        onSettingsPageChange = { settingsPage = it },
                                    ),
                                )
                            }
                        }
                    }
                }
            }

            assertTrue("Home composed", composed.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()

            // 1. Open Workspace Switcher from normal top-bar capsule (LocalCreateWorkspace) and create "Gamma Lab".
            val capsule = clickableAncestor(
                waitForNode("workspace capsule Alpha Team") {
                    it.contentDescription?.toString()?.contains("Alpha Team") == true
                },
            )
            assertTrue(capsule.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            val createMenuItem = waitForClickableWithText(context.getString(R.string.workspace_create_title))
            assertTrue(createMenuItem.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            val createInput = waitForNode("create name field") { it.isEditable }
            setText(createInput, "Gamma Lab")
            val submitCreate = waitForClickableWithText(context.getString(R.string.workspace_create_submit))
            assertTrue(submitCreate.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            // Verify switcher capsule immediately updated to "Gamma Lab".
            waitForNode("capsule updated to Gamma Lab") {
                it.contentDescription?.toString()?.contains("Gamma Lab") == true
            }

            // 2. Open Settings tab -> General -> verify avatar menu (no static "Change Icon" button) and rename "Gamma Lab" -> "Gamma Studio".
            val settingsTab = waitForNode("Settings tab") {
                it.isClickable && it.contentDescription?.toString() == context.getString(R.string.home_tab_settings)
            }
            assertTrue(settingsTab.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            val generalRow = waitForClickableWithText(context.getString(R.string.settings_workspace_general))
            assertTrue(generalRow.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            val renameInput = waitForNode("general name input") { it.isEditable && it.text?.toString() == "Gamma Lab" }
            assertFalse(
                "Change Icon must live in avatar tap menu, not as a permanent text button",
                rootNodes().any { it.text?.toString() == context.getString(R.string.workspace_edit_change_icon_button) },
            )
            val avatarButton = clickableAncestor(
                waitForNode("workspace avatar") {
                    it.contentDescription?.toString() == context.getString(R.string.workspace_edit_change_icon)
                },
            )
            assertTrue(avatarButton.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            waitForText(context.getString(R.string.workspace_edit_change_icon_button))
            // Dismiss avatar glass menu via Back and continue renaming.
            ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            instrumentation.waitForIdleSync()

            val renameInputAfterMenu = waitForNode("general name input after menu") { it.isEditable && it.text?.toString() == "Gamma Lab" }
            setText(renameInputAfterMenu, "Gamma Studio")
            val saveButton = waitForClickableWithText(context.getString(R.string.workspace_edit_save))
            assertTrue(saveButton.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            waitForText(context.getString(R.string.workspace_edit_saved))

            // 3. Push next-level Delete Workspace page and confirm with exact name -> unwinds straight to Settings.
            val deleteRow = waitForClickableWithText(context.getString(R.string.workspace_delete_button))
            assertTrue(deleteRow.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            waitForText(context.getString(R.string.workspace_delete_type_to_confirm, "Gamma Studio"))

            val confirmButtonLabel = context.getString(R.string.workspace_delete_confirm_button)
            val confirmBtnBefore = clickableAncestor(waitForText(confirmButtonLabel))
            assertFalse("Confirm must stay disabled before typing exact name", confirmBtnBefore.isEnabled)

            val confirmInput = waitForNode("delete confirm input") { it.isEditable }
            setText(confirmInput, "Gamma")
            assertFalse("Wrong name must keep confirm disabled", clickableAncestor(waitForText(confirmButtonLabel)).isEnabled)

            setText(confirmInput, "Gamma Studio")
            val confirmBtnEnabled = waitForClickableWithText(confirmButtonLabel)
            assertTrue(confirmBtnEnabled.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            // Fallback workspace "Alpha Team" is now active in Settings.
            waitForText(context.getString(R.string.settings_workspace_named, "Alpha Team"))
            assertEquals(listOf("ws_new_1"), deletedIds)

            // 4. Switch to "Beta Team" (member role) via Chats capsule, verify read-only General and Leave fallback to "Alpha Team".
            val chatsTab = waitForNode("Chats tab") {
                it.isClickable && it.contentDescription?.toString() == context.getString(R.string.home_tab_chats)
            }
            assertTrue(chatsTab.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            val alphaCapsule = clickableAncestor(
                waitForNode("workspace capsule Alpha Team") {
                    it.contentDescription?.toString()?.contains("Alpha Team") == true
                },
            )
            assertTrue(alphaCapsule.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            val betaItem = waitForClickableWithText("Beta Team")
            assertTrue(betaItem.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            waitForNode("capsule updated to Beta Team") {
                it.contentDescription?.toString()?.contains("Beta Team") == true
            }

            val settingsTab2 = waitForNode("Settings tab") {
                it.isClickable && it.contentDescription?.toString() == context.getString(R.string.home_tab_settings)
            }
            assertTrue(settingsTab2.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            val generalBeta = waitForClickableWithText(context.getString(R.string.settings_workspace_general))
            assertTrue(generalBeta.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            waitForText(context.getString(R.string.workspace_edit_read_only_hint))
            assertFalse(
                "Non-owner must not see Delete Workspace",
                rootNodes().any { it.text?.toString() == context.getString(R.string.workspace_delete_button) },
            )
            val backFromGeneral = clickableAncestor(
                waitForNode("back from General") {
                    it.contentDescription?.toString() == context.getString(R.string.settings_agent_back)
                },
            )
            assertTrue(backFromGeneral.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            // 5. Open Members on "Beta Team" (member role) and leave -> falls back to "Alpha Team".
            val membersRow = waitForClickableWithText(context.getString(R.string.workspace_members_title))
            assertTrue(membersRow.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            val leaveRow = waitForClickableWithText(context.getString(R.string.workspace_members_leave))
            assertTrue(leaveRow.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            val leaveConfirm = waitForClickableWithText(context.getString(R.string.workspace_members_leave_confirm))
            assertTrue(leaveConfirm.performAction(AccessibilityNodeInfo.ACTION_CLICK))

            waitForText(context.getString(R.string.settings_workspace_named, "Alpha Team"))
            assertEquals(listOf("ws_2"), leftIds)
        }
    }

    @Test
    fun deleteStaysHiddenUntilAccessLoadsAndActiveSubscriptionBlocksDelete() {
        val composed = CountDownLatch(1)
        val accessGate = CompletableDeferred<WorkspaceGeneralAccess.Ready>()
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        SideEffect { composed.countDown() }
                        val service = remember {
                            object : WorkspaceOrganizationService {
                                override suspend fun team(scope: RuntimeScope) = WorkspaceTeam(emptyList(), emptyList())
                                override suspend fun invite(scope: RuntimeScope, email: String, role: WorkspaceTeamRole) {}
                                override suspend fun cancelInvitation(scope: RuntimeScope, invitationId: String) {}
                                override suspend fun updateRole(scope: RuntimeScope, memberId: String, role: WorkspaceTeamRole) {}
                                override suspend fun remove(scope: RuntimeScope, memberId: String) {}
                                override suspend fun leave(scope: RuntimeScope) {}
                                override suspend fun creationAvailability(userId: String) = null
                                override suspend fun createWorkspace(userId: String, name: String) = error("unused")
                                override suspend fun loadGeneralAccess(scope: RuntimeScope) = accessGate.await()
                                override suspend fun renameWorkspace(scope: RuntimeScope, name: String) {}
                                override suspend fun uploadWorkspaceIcon(scope: RuntimeScope, jpegBytes: ByteArray) = ""
                                override suspend fun deleteWorkspace(scope: RuntimeScope, encrypted: Boolean) { fail("Must not delete") }
                            }
                        }
                        WorkspaceGeneralScreen(
                            service = service,
                            scope = RuntimeScope("u1", "ws_paid"),
                            workspace = Workspace("ws_paid", "Paid Team", contentMode = WorkspaceContentMode.PLAINTEXT),
                            onBack = {},
                        )
                    }
                }
            }
            assertTrue(composed.await(5, TimeUnit.SECONDS))
            // Avoid waitForIdleSync while the indeterminate jellyfish loader is actively animating.
            Thread.sleep(300)

            // While loadGeneralAccess is still in flight, Delete must not appear (prevents billing-guard race).
            assertFalse(
                "Delete must remain hidden while access and billing guard load",
                rootNodes().any { it.text?.toString() == context.getString(R.string.workspace_delete_button) },
            )

            accessGate.complete(WorkspaceGeneralAccess.resolve(WorkspaceRole.OWNER, WorkspaceDeleteBillingGuard.ActiveSubscription))
            val deleteRow = waitForClickableWithText(context.getString(R.string.workspace_delete_button))
            assertTrue(deleteRow.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            waitForText(context.getString(R.string.workspace_delete_blocked_title))
            waitForText(context.getString(R.string.workspace_delete_blocked_message))
        }
    }

    @Test
    fun createWorkspaceDialogShowsFreeLimitMessageWhenQuotaReached() {
        val composed = CountDownLatch(1)
        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme {
                        SideEffect { composed.countDown() }
                        val service = remember {
                            object : WorkspaceOrganizationService {
                                override suspend fun team(scope: RuntimeScope) = WorkspaceTeam(emptyList(), emptyList())
                                override suspend fun invite(scope: RuntimeScope, email: String, role: WorkspaceTeamRole) {}
                                override suspend fun cancelInvitation(scope: RuntimeScope, invitationId: String) {}
                                override suspend fun updateRole(scope: RuntimeScope, memberId: String, role: WorkspaceTeamRole) {}
                                override suspend fun remove(scope: RuntimeScope, memberId: String) {}
                                override suspend fun leave(scope: RuntimeScope) {}
                                override suspend fun creationAvailability(userId: String) =
                                    WorkspaceCreationAvailability(canCreateFree = false, current = 2, limit = 2, hasPendingWorkspace = false)
                                override suspend fun createWorkspace(userId: String, name: String): Workspace = error("Must not submit when quota reached")
                                override suspend fun loadGeneralAccess(scope: RuntimeScope) = null
                                override suspend fun renameWorkspace(scope: RuntimeScope, name: String) {}
                                override suspend fun uploadWorkspaceIcon(scope: RuntimeScope, jpegBytes: ByteArray) = ""
                                override suspend fun deleteWorkspace(scope: RuntimeScope, encrypted: Boolean) {}
                            }
                        }
                        CreateWorkspaceScreen(
                            userId = "u1",
                            service = service,
                            onBack = {},
                        )
                    }
                }
            }
            assertTrue(composed.await(5, TimeUnit.SECONDS))
            waitForText(context.getString(R.string.workspace_create_limit_title))
            waitForText(context.getString(R.string.workspace_create_free_limit_reached, 2, 2))
        }
    }
}
