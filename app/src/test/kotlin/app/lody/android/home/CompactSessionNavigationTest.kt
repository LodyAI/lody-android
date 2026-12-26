package app.lody.android.home

import android.app.Application
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.chat.ChatEntry
import app.lody.android.chat.SessionFileRef
import app.lody.android.chat.TurnIdentity
import app.lody.android.chat.UserTurn
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.MessageAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w411dp-h891dp-port")
class CompactSessionNavigationTest {
    @get:Rule val compose = createComposeRule()

    private val first = Workspace("a", "A", contentMode = WorkspaceContentMode.E2EE)
    private val second = Workspace("b", "B", contentMode = WorkspaceContentMode.PLAINTEXT)
    private var workspace by mutableStateOf<Workspace?>(first)
    private lateinit var open: (String) -> Unit
    private val rendered = mutableListOf<Pair<String?, String>>()

    private val who = TurnIdentity("Member")
    private val file = SessionFileRef("file", "sample.txt", sizeBytes = 64L, mimeType = "text/plain")
    private val upload = ChatEntry.User(
        "upload", "", who, attachments = listOf(MessageAttachment(file.fileName, image = false, file = file)),
    )
    private var updates by mutableStateOf(emptyList<ChatEntry.User>())

    private fun mount(withFile: Boolean = false, autoSelect: Workspace? = null) {
        val entries = buildList {
            add(ChatEntry.User("web", "From web", who))
            add(ChatEntry.User("mobile", "From phone", who))
            if (withFile) add(upload)
        }
        val fresh = listOf(ChatEntry.User("fresh", "New session", who))
        compose.setContent {
            val screens = rememberSaveableStateHolder()
            val current = workspace
            var selected by rememberSaveable(current?.id) { mutableStateOf<String?>(null) }
            // HomeActivity selects the first remaining workspace after committing the null state.
            LaunchedEffect(current) {
                if (current == null && autoSelect != null) workspace = autoSelect
            }
            SideEffect { open = { selected = it } }
            LodyTheme {
                CompactSessionNavigation(
                    userId = "member",
                    workspace = current,
                    route = CompactSessionRoute.route(selected, false, false, false),
                    selectedId = selected,
                    e2eeFlowBusy = false,
                    onBack = { selected = null },
                    home = {
                        val list = "list/member/${current?.id}"
                        screens.SaveableStateProvider(list) {
                            SideEffect { rendered.add(current?.id to CompactSessionRoute.HOME) }
                            Text(list)
                        }
                    },
                    conversation = { id ->
                        SideEffect { rendered.add(current?.id to id) }
                        // Match ChatTranscript's user-row keys. Attachments live inside the turn.
                        val rows = if (id == "old") entries + updates else fresh
                        LazyColumn {
                            items(rows, key = { it.id }) {
                                UserTurn(it, currentSessionId = id)
                            }
                        }
                    },
                    createSession = {},
                    createWorkspace = {},
                    e2eeFlow = {},
                )
            }
        }
        compose.runOnIdle { open("old") }
        compose.onNodeWithText("From phone").assertIsDisplayed()
        if (withFile) compose.onNodeWithText(file.fileName).assertIsDisplayed()
    }

    private fun changeWorkspace(next: Workspace?) {
        compose.runOnIdle { workspace = next }
        compose.onNodeWithText("list/member/${next?.id}").assertIsDisplayed()
        compose.onNodeWithText("From phone").assertDoesNotExist()
        compose.onNodeWithText(file.fileName).assertDoesNotExist()
    }

    private fun openFreshSession() {
        compose.runOnIdle { open("new") }
        compose.onNodeWithText("New session").assertIsDisplayed()
        compose.onNodeWithText("From phone").assertDoesNotExist()
        compose.onNodeWithText(file.fileName).assertDoesNotExist()
    }

    @Test fun removalWithOnlyExistingPlainMessagesMountsHomeOnce() {
        mount()
        changeWorkspace(null)
    }

    @Test fun removalWithAttachmentAndRejoinReturnsToHome() {
        mount(withFile = true)
        changeWorkspace(null)
        changeWorkspace(first)
        openFreshSession()
    }

    @Test fun removalAfterNewAttachmentAndReplyDropsOldContent() {
        mount()
        compose.runOnIdle { updates = listOf(upload) }
        compose.onNodeWithText(file.fileName).assertIsDisplayed()
        compose.runOnIdle { updates = updates + ChatEntry.User("reply", "Reply", who) }
        compose.onNodeWithText("Reply").assertIsDisplayed()
        changeWorkspace(null)
        compose.onNodeWithText("Reply").assertDoesNotExist()
        changeWorkspace(second)
        openFreshSession()
    }

    @Test fun removalImmediatelySelectingPlaintextWorkspaceOnlyMountsHome() {
        mount(withFile = true, autoSelect = second)
        compose.runOnIdle {
            rendered.clear()
            workspace = null
        }
        compose.onNodeWithText("list/member/b").assertIsDisplayed()
        assertEquals(
            listOf(null to CompactSessionRoute.HOME, second.id to CompactSessionRoute.HOME),
            rendered.distinct(),
        )
        openFreshSession()
    }

    @Test fun switchingDirectlyNeverComposesOldSessionInNewWorkspace() {
        mount()
        changeWorkspace(second)
        assertFalse(rendered.contains(second.id to "old"))
        openFreshSession()
    }
}
