package app.lody.android.home

import android.content.ClipDescription
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lody.android.R
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.cloud.MachinePairingState
import app.lody.android.cloud.pairingInstallCommand
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.ComposerMotionProbeActivity
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class MachinePairingDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val ui = instrumentation.uiAutomation

    @Test fun pairingStaysVisibleThroughCatalogUpdateAndCanBeRegenerated() {
        val workspace = Workspace("demo", "Demo workspace", contentMode = WorkspaceContentMode.PLAINTEXT)
        val snapshot = mutableStateOf<CatalogSnapshot?>(null)
        val tab = mutableStateOf(HomeTab.Chats)
        val next = MutableStateFlow<MachinePairingState?>(null)
        val attempts = AtomicInteger()
        val ended = AtomicInteger()
        val connect: (RuntimeScope) -> Flow<MachinePairingState> = { requested ->
            flow {
                assertEquals(RuntimeScope("demo-user", workspace.id), requested)
                val attempt = attempts.incrementAndGet()
                try {
                    emit(MachinePairingState.Waiting(command(attempt), System.currentTimeMillis() + 30 * 60 * 1_000))
                    next.collect { if (it != null) emit(it) }
                } finally {
                    ended.incrementAndGet()
                }
            }
        }

        ActivityScenario.launch(ComposerMotionProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    LodyTheme(darkTheme = false) {
                        val tasks = rememberCoroutineScope()
                        val pairing = remember {
                            HomeOnboardingPairing(RuntimeScope("demo-user", workspace.id), tasks) { scope, _ -> connect(scope) }
                        }
                        CompositionLocalProvider(LocalMachinePairing provides pairing) {
                            ChatListScreen(
                                state = ChatListUiState(
                                    workspaceName = workspace.name, initial = "D", sync = HomeSyncState.Live,
                                    accountName = "Demo user", timeline = emptyList(), snapshot = snapshot.value,
                                    userId = "demo-user", projects = emptyList(), placeholder = "",
                                    workspaces = listOf(workspace), workspaceId = workspace.id,
                                ),
                                onSelectWorkspace = {}, onSignOut = {}, onOpenChat = {}, onNewChat = {},
                                scope = RuntimeScope("demo-user", workspace.id),
                                hostMode = HomeListHostMode.Compact(tab.value, { tab.value = it }, SettingsPage.Root, {}),
                            )
                        }
                    }
                }
            }
            instrumentation.waitForIdleSync()
            assertEquals(0, attempts.get())
            scenario.onActivity { snapshot.value = CatalogSnapshot(1, emptyList(), emptyList(), emptyList()) }
            awaitText(R.string.home_pairing_waiting)
            awaitNode { it.text?.contains(command(1)) == true }
            awaitNode { it.text?.matches(Regex("Expires in [0-9]+:[0-9]{2}")) == true }
            scenario.onActivity { tab.value = HomeTab.Settings }
            instrumentation.waitForIdleSync()
            assertEquals(0, ended.get())
            scenario.onActivity { tab.value = HomeTab.Chats }
            awaitNode { it.text?.contains(command(1)) == true }
            assertEquals(1, attempts.get())
            capture("waiting")
            val copy = awaitNode { it.contentDescription?.toString() == context.getString(R.string.home_onboarding_copy_command) }
            click(copy)
            scenario.onActivity { activity ->
                val clip = requireNotNull(activity.getSystemService(ClipboardManager::class.java)?.primaryClip)
                assertEquals(command(1), clip.getItemAt(0).text.toString())
                assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
            }

            next.value = MachinePairingState.Claimed
            awaitText(R.string.home_pairing_signing_in)
            capture("signing-in")
            scenario.onActivity { snapshot.value = snapshot.value?.copy(machineIds = listOf("demo-machine")) }
            next.value = MachinePairingState.Connected
            awaitText(R.string.home_pairing_connected)
            capture("connected")

            next.value = null
            click(R.string.home_pairing_generate)
            awaitNode { it.text?.contains(command(2)) == true }
            next.value = MachinePairingState.Expired
            awaitText(R.string.home_pairing_expired)
            next.value = null
            click(R.string.home_pairing_generate)
            awaitNode { it.text?.contains(command(3)) == true }
            click(R.string.home_pairing_cancel)
            assertEquals(3, attempts.get())
            val deadline = SystemClock.uptimeMillis() + 5_000
            while (ended.get() != 3 && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(25)
            assertEquals(3, ended.get())
        }
    }

    private fun command(attempt: Int) = requireNotNull(pairingInstallCommand("demo-pairing-token-$attempt"))

    private fun awaitText(resource: Int) = awaitNode { it.text?.toString() == context.getString(resource) }

    private fun awaitNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        fun search(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null || predicate(node)) return node
            return (0 until node.childCount).firstNotNullOfOrNull { search(node.getChild(it)) }
        }
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            search(ui.rootInActiveWindow)?.let { return it }
            SystemClock.sleep(50)
        }
        error("Timed out waiting for the onboarding control")
    }

    private fun click(resource: Int) = click(awaitText(resource))

    private fun click(target: AccessibilityNodeInfo) {
        var node = target
        while (!node.isClickable && node.parent != null) node = node.parent
        assertTrue("Expected a clickable onboarding control", node.isClickable)
        assertTrue("Could not activate the onboarding control", node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun capture(name: String) {
        val directory = requireNotNull(context.getExternalFilesDir("machine-pairing"))
        val bitmap = requireNotNull(ui.takeScreenshot())
        File(directory, "$name.png").outputStream().use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
