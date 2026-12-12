package app.lody.android.home

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.CopyDiagnosticsResult
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class DiagnosticsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class FakeDiagnosticsService(
        var counts: MutableMap<Int, Int> = mutableMapOf(
            900 to 2,
            3600 to 5,
            86400 to 12,
            604800 to 20,
        ),
        var failRead: Boolean = false,
        var failCopy: Boolean = false,
        var failShare: Boolean = false,
        var failClear: Boolean = false,
        var truncateCopy: Boolean = false,
    ) : DiagnosticsService {
        var lastCopiedWindow: Int? = null
        var lastSharedWindow: Int? = null
        var clearCalls = 0

        override suspend fun count(windowSeconds: Int): Int {
            if (failRead) throw IOException("read failed")
            return counts[windowSeconds] ?: 0
        }

        override suspend fun copy(windowSeconds: Int): CopyDiagnosticsResult {
            if (failCopy) throw IOException("copy failed")
            lastCopiedWindow = windowSeconds
            val total = counts[windowSeconds] ?: 0
            return if (truncateCopy) {
                CopyDiagnosticsResult(
                    text = "truncated",
                    truncated = true,
                    includedRecords = (total - 1).coerceAtLeast(1),
                    totalRecords = total,
                )
            } else {
                CopyDiagnosticsResult(
                    text = "full",
                    truncated = false,
                    includedRecords = total,
                    totalRecords = total,
                )
            }
        }

        override suspend fun share(windowSeconds: Int) {
            if (failShare) throw IOException("export failed")
            lastSharedWindow = windowSeconds
        }

        override suspend fun clear() {
            if (failClear) throw IOException("clear failed")
            clearCalls++
            counts.keys.forEach { counts[it] = 0 }
        }
    }

    @Test
    fun switchesRangeCopiesExportsAndClearsWithConfirmation() {
        val service = FakeDiagnosticsService()
        composeRule.setContent {
            LodyTheme {
                DiagnosticsScreen(onBack = {}, service = service)
            }
        }
        composeRule.waitForIdle()

        // Default range is Last Hour (3600) -> 5 events
        composeRule.onNodeWithTag("diagnostics-count").assertTextContains("5 events")

        // Switch range to Last 15 Minutes -> 2 events
        composeRule.onNodeWithTag("diagnostics-range").performClick()
        composeRule.onNodeWithText("Last 15 Minutes").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostics-count").assertTextContains("2 events")

        // Copy diagnostics -> confirms copied
        composeRule.onNodeWithTag("diagnostics-copy").performClick()
        composeRule.waitForIdle()
        assertEquals(900, service.lastCopiedWindow)
        composeRule.onNodeWithTag("diagnostics-feedback").assertTextContains("Diagnostics copied to clipboard.")

        // Export diagnostics -> invokes share
        composeRule.onNodeWithTag("diagnostics-export").performClick()
        composeRule.waitForIdle()
        assertEquals(900, service.lastSharedWindow)

        // Clear diagnostics -> confirm dialog -> clears and reloads 0 events
        composeRule.onNodeWithTag("diagnostics-list").performScrollToKey("clear")
        composeRule.onNodeWithTag("diagnostics-clear").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostics-confirm-clear").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(1, service.clearCalls)
        composeRule.onNodeWithTag("diagnostics-list").performScrollToKey("clear")
        composeRule.onNodeWithTag("diagnostics-clear-feedback").assertTextContains("Diagnostics cleared.")
        composeRule.onNodeWithTag("diagnostics-list").performScrollToKey("export")
        composeRule.onNodeWithTag("diagnostics-count").assertTextContains("0 events")
    }

    @Test
    fun recoversFromReadFailureAndReportsCopyExportErrors() {
        val service = FakeDiagnosticsService(failRead = true, failCopy = true, failShare = true)
        composeRule.setContent {
            LodyTheme {
                DiagnosticsScreen(onBack = {}, service = service)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("diagnostics-count").assertTextContains("—")
        composeRule.onNodeWithTag("diagnostics-feedback").assertTextContains("Could not read diagnostics")
        composeRule.onNodeWithTag("diagnostics-retry").assertIsDisplayed()

        // Retry succeeds once read error clears
        service.failRead = false
        composeRule.onNodeWithTag("diagnostics-retry").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostics-count").assertTextContains("5 events")

        // Copy failure surfaces explicit feedback
        composeRule.onNodeWithTag("diagnostics-copy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostics-feedback").assertTextContains("Could not copy diagnostics")

        // Export failure surfaces explicit feedback
        composeRule.onNodeWithTag("diagnostics-export").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostics-feedback").assertTextContains("Could not export diagnostics")
    }

    @Test
    fun reportsTruncatedCopyWhenClipboardBudgetIsExceeded() {
        val service = FakeDiagnosticsService(truncateCopy = true)
        composeRule.setContent {
            LodyTheme {
                DiagnosticsScreen(onBack = {}, service = service)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("diagnostics-copy").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("diagnostics-feedback")
            .assertTextContains("Copied newest 4 of 5 events. Export the file for full history.")
    }
}
