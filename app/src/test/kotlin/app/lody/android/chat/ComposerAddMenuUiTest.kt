package app.lody.android.chat

import android.app.Application
import android.graphics.Insets
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyDropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.dismissOnPreImeBack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w412dp-h915dp-xxhdpi")
class ComposerAddMenuUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun composerImeActiveCoversDockedFloatingAndOpeningTarget() {
        assertFalse(isComposerImeActive(imeVisible = false, imeInsetVisible = false, imeTargetVisible = false))
        // Docked soft keyboard.
        assertTrue(isComposerImeActive(imeVisible = true, imeInsetVisible = true, imeTargetVisible = true))
        // Floating keyboard reports `isImeVisible = true` with zero bottom inset.
        assertTrue(isComposerImeActive(imeVisible = true, imeInsetVisible = false, imeTargetVisible = false))
        // Frame 0 of IME opening animation (`imeAnimationTarget > 0` before `ime > 0`).
        assertTrue(isComposerImeActive(imeVisible = false, imeInsetVisible = false, imeTargetVisible = true))
        // Legacy inset-only visibility.
        assertTrue(isComposerImeActive(imeVisible = false, imeInsetVisible = true, imeTargetVisible = false))
    }

    @Test
    fun nonFocusableDropdownScrimDismissesWithoutPassingTapThroughToHost() {
        var expanded by mutableStateOf(false)
        var underlyingClicks by mutableIntStateOf(0)
        var itemClicks by mutableIntStateOf(0)

        compose.setContent {
            LodyTheme(darkTheme = false) {
                Column(Modifier.fillMaxSize()) {
                    Box {
                        Button(onClick = {
                            underlyingClicks++
                            expanded = true
                        }) {
                            Text("Attach")
                        }
                        LodyDropdownMenu(
                            expanded = expanded,
                            focusable = false,
                            onDismissRequest = { expanded = false },
                        ) {
                            LodyDropdownMenuItem(
                                text = { Text("Photos") },
                                onClick = {
                                    itemClicks++
                                    expanded = false
                                },
                            )
                        }
                    }
                }
            }
        }

        // Open menu via Attach button.
        compose.onNodeWithText("Attach").performClick()
        compose.waitForIdle()
        assertEquals(1, underlyingClicks)
        assertTrue(expanded)
        compose.onNodeWithText("Photos").assertIsDisplayed()
        compose.onNodeWithTag("lody-dropdown-dismiss-scrim").assertIsDisplayed()

        // Menu panel sits above scrim: tapping menu item still works.
        compose.onNodeWithText("Photos").performClick()
        compose.waitForIdle()
        assertEquals(1, itemClicks)
        assertFalse(expanded)

        // Re-open, then tap the scrim (simulating an outside tap over the host window):
        // menu dismisses without triggering underlying Attach click or reopening.
        compose.onNodeWithText("Attach").performClick()
        compose.waitForIdle()
        assertEquals(2, underlyingClicks)
        assertTrue(expanded)
        compose.onNodeWithTag("lody-dropdown-dismiss-scrim").performClick()
        compose.waitForIdle()
        assertFalse(expanded)
        assertEquals(2, underlyingClicks)
    }

    @Test
    fun preImeBackInterceptorConsumesBackBeforeImeAndPreservesEditorFocus() {
        var menuOpen by mutableStateOf(true)
        var text by mutableStateOf(TextFieldValue("hello"))
        var hostView: View? = null

        compose.setContent {
            hostView = LocalView.current
            LodyTheme(darkTheme = false) {
                Box(
                    Modifier
                        .size(300.dp, 200.dp)
                        .dismissOnPreImeBack(enabled = menuOpen) { menuOpen = false },
                ) {
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.size(200.dp, 48.dp),
                    )
                }
            }
        }

        compose.onNodeWithText("hello").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("hello").assertIsFocused()

        val view = requireNotNull(hostView)
        var consumedDown = false
        var consumedUp = false
        compose.runOnUiThread {
            consumedDown = view.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            consumedUp = view.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        compose.waitForIdle()
        assertTrue("Pre-IME Back DOWN must be consumed while menu is open", consumedDown)
        assertTrue("Pre-IME Back UP must be consumed while menu is open", consumedUp)
        assertFalse("Menu must close on pre-IME Back", menuOpen)
        compose.onNodeWithText("hello").assertIsFocused()

        // Once dismissed, Back is no longer intercepted so the IME can receive it normally.
        var secondDown = true
        compose.runOnUiThread {
            secondDown = view.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        }
        assertFalse("After menu closes, Back must pass through to IME", secondDown)
    }

    @Test
    fun preImeBackIgnoresCanceledKeyUpAndNonBackKeys() {
        var menuOpen by mutableStateOf(true)
        var text by mutableStateOf(TextFieldValue("draft"))
        var hostView: View? = null

        compose.setContent {
            hostView = LocalView.current
            LodyTheme(darkTheme = false) {
                Box(
                    Modifier
                        .size(300.dp, 200.dp)
                        .dismissOnPreImeBack(enabled = menuOpen) { menuOpen = false },
                ) {
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.size(200.dp, 48.dp),
                    )
                }
            }
        }

        compose.onNodeWithText("draft").performClick()
        compose.waitForIdle()
        val view = requireNotNull(hostView)

        var nonBackConsumed = true
        compose.runOnUiThread {
            nonBackConsumed = view.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
        }
        assertFalse(nonBackConsumed)
        assertTrue(menuOpen)

        compose.runOnUiThread {
            view.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            val canceledUp = KeyEvent(
                0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0, 0,
                -1, 0, KeyEvent.FLAG_CANCELED,
            )
            view.dispatchKeyEventPreIme(canceledUp)
        }
        compose.waitForIdle()
        assertTrue("Canceled Back key up must not dismiss the menu", menuOpen)
    }

    @Test
    fun nonFocusableDropdownBackTakesPriorityOverPreEnabledHostBackHandler() {
        var hostBackCount by mutableIntStateOf(0)
        var expanded by mutableStateOf(false)
        var focusable by mutableStateOf(false)
        var dispatcher: OnBackPressedDispatcher? = null

        compose.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            LodyTheme(darkTheme = false) {
                // Simulates HomeActivity's already-enabled BackGesture handler registered before
                // the attachment menu opens.
                BackHandler(enabled = true) { hostBackCount++ }
                Box(Modifier.fillMaxSize()) {
                    LodyDropdownMenu(
                        expanded = expanded,
                        focusable = focusable,
                        onDismissRequest = { expanded = false },
                    ) {
                        LodyDropdownMenuItem(text = { Text("Files") }, onClick = {})
                    }
                }
            }
        }

        expanded = true
        compose.waitForIdle()
        compose.onNodeWithText("Files").assertIsDisplayed()

        // Even if `focusable` flips to true during close, latching keeps the closing popup stable.
        compose.runOnUiThread {
            requireNotNull(dispatcher).onBackPressed()
        }
        focusable = true
        compose.waitForIdle()

        assertFalse("Menu must dismiss on Back", expanded)
        assertEquals("Host BackHandler must not run when menu consumes Back", 0, hostBackCount)
    }

    @Test
    fun chatComposerWithVisibleImeDismissesAttachMenuOnPreImeBackAndKeepsFocus() {
        var prompt by mutableStateOf(TextFieldValue(""))
        var hostView: View? = null
        var attachLabel = ""
        var photosLabel = ""

        compose.setContent {
            attachLabel = stringResource(R.string.create_attach)
            photosLabel = stringResource(R.string.chat_attach_photos)
            hostView = LocalView.current
            LodyTheme(darkTheme = false) {
                ChatComposer(
                    prompt = prompt,
                    onPromptChange = { prompt = it },
                    onFocusChange = {},
                    enabled = true,
                    agentCliType = "claude",
                    agentType = "claude",
                    roleEmoji = null,
                    roleName = null,
                    agentName = "Claude",
                    face = listOf("Sonnet"),
                    mode = null,
                    modeLabel = null,
                    plan = false,
                    fast = false,
                    onRunConfig = {},
                    stoppable = false,
                    stopping = false,
                    attachments = emptyList(),
                    onPickPhotos = {},
                    onPickFiles = {},
                    onRemoveAttachment = {},
                    onSend = {},
                    onStop = {},
                )
            }
        }

        val view = requireNotNull(hostView)
        val editor = compose.onNodeWithContentDescription("Work with Claude")
        editor.performClick()
        compose.runOnUiThread {
            // Simulate a floating soft keyboard: `isImeVisible = true` with zero bottom inset.
            val floatingIme = WindowInsets.Builder()
                .setInsets(WindowInsets.Type.ime(), Insets.NONE)
                .setVisible(WindowInsets.Type.ime(), true)
                .build()
            view.dispatchApplyWindowInsets(floatingIme)
        }
        compose.waitForIdle()
        editor.assertIsFocused()

        compose.onNodeWithContentDescription(attachLabel).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(photosLabel).assertIsDisplayed()
        // Floating IME must still opt into non-focusable scrim mode so focus stays on the editor.
        compose.onNodeWithTag("lody-dropdown-dismiss-scrim").assertIsDisplayed()
        editor.assertIsFocused()

        var consumedDown = false
        var consumedUp = false
        compose.runOnUiThread {
            consumedDown = view.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            consumedUp = view.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        compose.waitForIdle()
        assertTrue(consumedDown)
        assertTrue(consumedUp)
        compose.onNodeWithText(photosLabel).assertDoesNotExist()
        editor.assertIsFocused()
    }

    @Test
    fun createComposerWithDockedImeBlocksOutsideTapPassThroughAndDismissesOnPreImeBack() {
        var prompt by mutableStateOf(TextFieldValue(""))
        var attachMenu by mutableStateOf(false)
        var backgroundTaps by mutableIntStateOf(0)
        var hostView: View? = null
        var attachLabel = ""
        var photosLabel = ""

        compose.setContent {
            attachLabel = stringResource(R.string.create_attach)
            photosLabel = stringResource(R.string.chat_attach_photos)
            hostView = LocalView.current
            LodyTheme(darkTheme = false) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .dismissOnPreImeBack(enabled = attachMenu) { attachMenu = false },
                ) {
                    Column(Modifier.fillMaxSize()) {
                        Button(onClick = { backgroundTaps++ }) {
                            Text("Background")
                        }
                        Box {
                            ComposerAddMenu(
                                expanded = attachMenu,
                                onDismiss = { attachMenu = false },
                                onPickPhotos = {},
                                onPickFiles = {},
                            )
                            app.lody.android.create.Composer(
                                prompt = prompt,
                                onPromptChange = { prompt = it },
                                onFocusChange = {},
                                attachments = emptyList(),
                                onRemoveAttachment = {},
                                busy = false,
                                onAttach = { attachMenu = true },
                                onRunConfig = {},
                                onSend = {},
                                enabled = true,
                                agentReady = true,
                                agentCliType = "claude",
                                agentType = "claude",
                                roleEmoji = null,
                                roleName = null,
                                agentName = "Claude",
                                face = listOf("Sonnet"),
                                mode = null,
                                modeLabel = null,
                                waiting = "",
                            )
                        }
                    }
                }
            }
        }

        val view = requireNotNull(hostView)
        val editor = compose.onNodeWithContentDescription("Work with Claude")
        editor.performClick()
        compose.runOnUiThread {
            val dockedIme = WindowInsets.Builder()
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, 420))
                .setVisible(WindowInsets.Type.ime(), true)
                .build()
            view.dispatchApplyWindowInsets(dockedIme)
        }
        compose.waitForIdle()
        editor.assertIsFocused()

        // Open menu: non-focusable scrim appears and editor stays focused.
        compose.onNodeWithContentDescription(attachLabel).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(photosLabel).assertIsDisplayed()
        compose.onNodeWithTag("lody-dropdown-dismiss-scrim").assertIsDisplayed()
        editor.assertIsFocused()

        // Tapping scrim dismisses without passing through to background controls or clearing focus.
        compose.onNodeWithTag("lody-dropdown-dismiss-scrim").performClick()
        compose.waitForIdle()
        assertFalse(attachMenu)
        assertEquals(0, backgroundTaps)
        editor.assertIsFocused()

        // Re-open and dismiss with pre-IME Back: closes menu while preserving editor focus.
        compose.onNodeWithContentDescription(attachLabel).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(photosLabel).assertIsDisplayed()
        compose.runOnUiThread {
            assertTrue(view.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
            assertTrue(view.dispatchKeyEventPreIme(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
        }
        compose.waitForIdle()
        assertFalse(attachMenu)
        compose.onNodeWithText(photosLabel).assertDoesNotExist()
        editor.assertIsFocused()
    }
}
