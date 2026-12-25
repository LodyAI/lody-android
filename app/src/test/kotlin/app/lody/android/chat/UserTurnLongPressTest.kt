package app.lody.android.chat

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.MessageAttachment
import app.lody.android.runtime.MessageQuoteBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class UserTurnLongPressTest {
    @get:Rule val compose = createComposeRule()

    private class RecordingHaptics : HapticFeedback {
        val performed = mutableListOf<HapticFeedbackType>()
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            performed += hapticFeedbackType
        }
    }

    @Test
    fun headerLongPressDoesNotOpenMenuOrTriggerHaptics() {
        val haptics = RecordingHaptics()
        val entry = ChatEntry.User(
            id = "u1",
            text = "Hello world",
            who = TurnIdentity(name = "Alice", time = "12:34"),
            delivery = Delivery.Sent,
        )
        compose.setContent {
            LodyTheme {
                CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                    UserTurn(
                        entry = entry,
                        actions = MessageActionState(editable = "u1"),
                    )
                }
            }
        }

        compose.onNodeWithText("12:34").performTouchInput { longClick() }
        compose.onNodeWithText("Copy message").assertDoesNotExist()
        assertEquals(emptyList<HapticFeedbackType>(), haptics.performed)

        compose.onNodeWithText("Alice").performTouchInput { longClick() }
        compose.onNodeWithText("Copy message").assertDoesNotExist()
        assertEquals(emptyList<HapticFeedbackType>(), haptics.performed)
    }

    @Test
    fun bubbleTapAndLongPressTriggerPlainTapHapticsAndMenu() {
        val haptics = RecordingHaptics()
        var plainTapCount = 0
        val entry = ChatEntry.User(
            id = "u1",
            text = "Hello bubble",
            who = TurnIdentity(name = "Alice", time = "12:34"),
            delivery = Delivery.Sent,
        )
        compose.setContent {
            LodyTheme {
                CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                    UserTurn(
                        entry = entry,
                        actions = MessageActionState(editable = "u1"),
                        onPlainTap = { plainTapCount++ },
                    )
                }
            }
        }

        compose.onNodeWithText("Hello bubble").performClick()
        assertEquals(1, plainTapCount)

        compose.onNodeWithText("Hello bubble").performTouchInput { longClick() }
        assertTrue(HapticFeedbackType.LongPress in haptics.performed)
        compose.onNodeWithText("Copy message").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Edit message").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun quoteSnapshotTapAndLongPressWorkConsistently() {
        val haptics = RecordingHaptics()
        var quotedClicked: Pair<String, String>? = null
        val quoteSnapshot = "Quoted text from earlier"
        val quoteText = "> $quoteSnapshot\n\nMy reply"
        val entry = ChatEntry.User(
            id = "u2",
            text = quoteText,
            who = TurnIdentity(name = "Alice", time = "12:35"),
            quotes = listOf(MessageQuoteBlock(start = 0, end = quoteSnapshot.length + 2, snapshot = quoteSnapshot)),
        )
        compose.setContent {
            LodyTheme {
                CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                    UserTurn(
                        entry = entry,
                        actions = MessageActionState(editable = "u2"),
                        onQuoteClick = { id, snap -> quotedClicked = id to snap },
                    )
                }
            }
        }

        compose.onNodeWithText(quoteSnapshot).performClick()
        assertEquals("u2" to quoteSnapshot, quotedClicked)

        compose.onNodeWithText(quoteSnapshot).performTouchInput { longClick() }
        assertTrue(HapticFeedbackType.LongPress in haptics.performed)
        compose.onNodeWithText("Copy message").assertIsDisplayed().assertIsEnabled()
        // Quoted turns do not offer Edit.
        compose.onNodeWithText("Edit message").assertDoesNotExist()
    }

    @Test
    fun attachmentOnlyTurnLongPressChipOpensMenuWithoutCapturingHeader() {
        val haptics = RecordingHaptics()
        val entry = ChatEntry.User(
            id = "u3",
            text = "",
            who = TurnIdentity(name = "Alice", time = "12:36"),
            delivery = Delivery.Unknown,
            attachments = listOf(MessageAttachment(name = "notes.txt", image = false)),
        )
        compose.setContent {
            LodyTheme {
                CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                    UserTurn(
                        entry = entry,
                        actions = MessageActionState(editable = "u3"),
                        onForgetPending = {},
                    )
                }
            }
        }

        compose.onNodeWithText("12:36").performTouchInput { longClick() }
        compose.onNodeWithText("Copy message").assertDoesNotExist()
        assertEquals(emptyList<HapticFeedbackType>(), haptics.performed)

        compose.onNodeWithText("notes.txt").performTouchInput { longClick() }
        assertTrue(HapticFeedbackType.LongPress in haptics.performed)
        compose.onNodeWithText("Copy message").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Edit message").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText("Remove locally").assertIsDisplayed()
    }
}
