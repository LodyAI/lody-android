package app.lody.android.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.lody.android.designsystem.LodyInlinePillStyles
import app.lody.android.designsystem.extractInlinePillRanges
import app.lody.android.runtime.MentionCandidate
import app.lody.android.runtime.MentionCatalogPage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class MentionPresentationTest {
    @Test fun labelsHideIDsAndMappingStaysInBounds() {
        val input = "🙂 @session:one @role:two end"
        val presentation = MentionPresentation(listOf(
            MentionCandidate("one", "修复登录", "session", insertText = "@session:one"),
            MentionCandidate("two", "Reviewer", "role", insertText = "@role:two", emoji = "🧪"),
        ), Color.Blue).filter(AnnotatedString(input))
        assertEquals("🙂 @修复登录 🧪 Reviewer end", presentation.text.text)
        val forward = (0..input.length).map(presentation.offsetMapping::originalToTransformed)
        val reverse = (0..presentation.text.length).map(presentation.offsetMapping::transformedToOriginal)
        assertEquals(forward.sorted(), forward)
        assertEquals(reverse.sorted(), reverse)
        assertTrue(forward.all { it in 0..presentation.text.length })
        assertTrue(reverse.all { it in 0..input.length })
        assertEquals(input.length, reverse.last())
    }
    @Test fun backspaceRemovesEntireReferenceAndPreservesSurroundingText() {
        val old = androidx.compose.ui.text.input.TextFieldValue("See @session:one now")
        val next = MentionPresentation.edit(old, androidx.compose.ui.text.input.TextFieldValue("See @session:on now"))
        assertEquals("See  now", next.text)
        assertEquals(4, next.selection.start)
    }
    @Test fun codeSamplesRemainLiteral() {
        val text = "```\n@session:example\n```"
        assertEquals(text, MentionPresentation(emptyList(), Color.Blue).filter(AnnotatedString(text)).text.text)
    }
    @Test fun draftWithoutCatalogDoesNotLeakIDs() {
        val result = MentionPresentation(emptyList(), Color.Blue).filter(AnnotatedString("@session:private-id @role:private-role"))
        assertEquals("@Session 🪼 Role", result.text.text)
    }
    @Test fun referencesAndShortcutRoleLabelsReadAsChips() {
        val input = "Ask 🧪 Reviewer about @src/a.ts and \$lint"
        val result = MentionPresentation(emptyList(), Color.Blue, Color.Cyan, listOf("🧪 Reviewer")).filter(AnnotatedString(input))
        assertEquals(input, result.text.text)
        assertTrue(result.text.spanStyles.none { it.item.background != Color.Unspecified })
        val spanChips = result.text.spanStyles.map { input.substring(it.start, it.end) }
        val pillChips = extractInlinePillRanges(result.text)
            .filter { it.style == LodyInlinePillStyles.reference(Color.Cyan) }
            .map { input.substring(it.start, it.end) }
        assertEquals(listOf("🧪 Reviewer", "@src/a.ts", "\$lint"), spanChips)
        assertEquals(listOf("🧪 Reviewer", "@src/a.ts", "\$lint"), pillChips)
        assertEquals(input.length, result.offsetMapping.originalToTransformed(input.length))
    }
    @Test fun insertionKeepsDistinctTokensForDuplicateNames() {
        val a = MentionCandidate("one", "Same", "session", insertText = "@session:one")
        val b = a.copy(path = "two", insertText = "@session:two")
        assertEquals(Mentions.shown(a), Mentions.shown(b))
        assertNotEquals(Mentions.token(a), Mentions.token(b))
    }
    @Test fun lateShortcutBodyReplacesOnlyItsTokenAndKeepsLaterTyping() {
        val token = "/shortcut:review"
        // Chosen at the start, then typed after: the body replaces the token, the caret follows.
        val typed = androidx.compose.ui.text.input.TextFieldValue("$token then more", androidx.compose.ui.text.TextRange(26))
        val replaced = Mentions.replaceToken(typed, token, 0, "Review it")!!
        assertEquals("Review it then more", replaced.text)
        assertEquals(19, replaced.selection.start)
        // Text typed before the token moves it; a longer slug sharing the prefix is not the token.
        val moved = androidx.compose.ui.text.input.TextFieldValue("Hi /shortcut:reviewer $token ", androidx.compose.ui.text.TextRange(3))
        assertEquals("Hi /shortcut:reviewer body ", Mentions.replaceToken(moved, token, 0, "body")!!.text)
        // Deleted or sent: nothing to replace.
        assertNull(Mentions.replaceToken(androidx.compose.ui.text.input.TextFieldValue("/shortcut:revie"), token, 0, "body"))
    }

    @Test fun currencySignsOpenSkillsLikeDollar() {
        for (sign in listOf("$", "￥", "¥")) {
            val text = "run ${sign}auth"
            val trigger = Mentions.trigger(androidx.compose.ui.text.input.TextFieldValue(text, androidx.compose.ui.text.TextRange(text.length)))!!
            assertEquals(Mentions.Trigger(4, text.length, "auth", "skill"), trigger)
        }
        assertNull(Mentions.trigger(androidx.compose.ui.text.input.TextFieldValue("price¥5", androidx.compose.ui.text.TextRange(7))))
    }

    @Test fun mentionDockHeightFitsRoomWithoutFeedback() {
        // Unmeasured container defaults to the full panel height.
        assertEquals(MentionPanelHeight, fitMentionDockHeight(0.dp, headerRoom = 100.dp, chromeHeight = 160.dp))
        // Plenty of room caps at MentionPanelHeight.
        assertEquals(MentionPanelHeight, fitMentionDockHeight(700.dp, headerRoom = 100.dp, chromeHeight = 160.dp))
        // Phone with IME open: yields exact room below the header without overshooting.
        assertEquals(220.dp, fitMentionDockHeight(480.dp, headerRoom = 100.dp, chromeHeight = 160.dp))
        // Very tight room clamps at MentionPanelMinimumHeight instead of collapsing further.
        assertEquals(MentionPanelMinimumHeight, fitMentionDockHeight(320.dp, headerRoom = 100.dp, chromeHeight = 160.dp))
        assertEquals(MentionPanelMinimumHeight, fitMentionDockHeight(200.dp, headerRoom = 100.dp, chromeHeight = 160.dp))
    }

    @Test fun mentionStatePublishesIntermediatePagesRetriesUntilCompleteAndKeepsCachedRoles() = runTest {
        val workspaceKey = "ws-mentions-test-${System.nanoTime()}"
        val cachedRole = MentionCandidate("role-1", "Reviewer", "role", insertText = "@role:role-1", emoji = "🧪")

        // Seed workspace cache with a complete Role list.
        val seeder = MentionState()
        seeder.load(workspace = workspaceKey, sleep = {}) { category ->
            if (category == "role") MentionCatalogPage(listOf(cachedRole), incomplete = false)
            else MentionCatalogPage(emptyList(), incomplete = false)
        }
        assertTrue(seeder.allComplete)

        // Second composer opens: role first returns empty+incomplete (must keep cachedRole),
        // file first returns partial+incomplete (must publish immediately and clear pending),
        // then both complete on retry.
        val state = MentionState()
        val attempts = mutableMapOf<String, Int>()
        val sleepDelays = mutableListOf<Long>()
        var sawIntermediateFile = false
        var sawRoleKeptDuringIncomplete = false
        val partialFile = MentionCandidate("a.kt", "a.kt", "file")
        val fullFile = MentionCandidate("b.kt", "b.kt", "file")

        state.load(
            workspace = workspaceKey,
            sleep = { ms ->
                sleepDelays += ms
                if (state.catalogs["file"]?.items == listOf(partialFile) && "file" !in state.pending) {
                    sawIntermediateFile = true
                }
                if (state.catalogs["role"]?.items == listOf(cachedRole)) {
                    sawRoleKeptDuringIncomplete = true
                }
            },
        ) { category ->
            val n = (attempts[category] ?: 0) + 1
            attempts[category] = n
            when (category) {
                "role" -> if (n == 1) MentionCatalogPage(emptyList(), incomplete = true)
                else MentionCatalogPage(listOf(cachedRole), incomplete = false)
                "file" -> if (n == 1) MentionCatalogPage(listOf(partialFile), incomplete = true)
                else MentionCatalogPage(listOf(partialFile, fullFile), incomplete = false)
                else -> MentionCatalogPage(emptyList(), incomplete = false)
            }
        }

        assertTrue("Intermediate file page must publish before retry sleep", sawIntermediateFile)
        assertTrue("Empty incomplete role page must never wipe cached Roles", sawRoleKeptDuringIncomplete)
        assertTrue(state.allComplete)
        assertEquals(listOf(partialFile, fullFile), state.catalogs["file"]?.items)
        assertEquals(listOf(cachedRole), state.catalogs["role"]?.items)
        assertTrue(sleepDelays.all { it == 1_000L })
        assertEquals(2, attempts["file"])
        assertEquals(2, attempts["role"])
    }

    @Test fun composerImeDismissStartsOnHideTargetBeforeKeyboardFinishes() {
        var state = ComposerImeDismissState()

        // Tap composer before IME opens: stays focused and not dismissing.
        state = state.step(focused = true, imeTargetVisible = false, imeInsetVisible = false, imeVisible = false)
        assertFalse(state.dismissing)

        // IME begins opening (`onApplyWindowInsets` sets target > 0) and settles open.
        state = state.step(focused = true, imeTargetVisible = true, imeInsetVisible = false, imeVisible = false)
        assertFalse(state.dismissing)
        state = state.step(focused = true, imeTargetVisible = true, imeInsetVisible = true, imeVisible = true)
        assertFalse(state.dismissing)

        // Frame 0 of IME hide (Back / predictive-back commit / hide arrow): target drops to 0
        // while `imeInsetVisible` and `imeVisible` are still true during the slide-down animation.
        state = state.step(focused = true, imeTargetVisible = false, imeInsetVisible = true, imeVisible = true)
        assertTrue(state.dismissing)

        // Clearing focus resets state for the next editing session.
        state = state.step(focused = false, imeTargetVisible = false, imeInsetVisible = true, imeVisible = true)
        assertFalse(state.dismissing)
        assertFalse(state.sawImeTarget)
        assertFalse(state.sawFloatingIme)
    }

    @Test fun composerImeDismissHandlesRefocusMidHideFloatingAndHardwareKeyboards() {
        // Re-tapping mid-hide (`imeTargetVisible = false` while old `imeInsetVisible` is still > 0)
        // must not latch floating mode or blur when the old hide animation finishes.
        var state = ComposerImeDismissState()
        state = state.step(focused = true, imeTargetVisible = false, imeInsetVisible = true, imeVisible = true)
        assertFalse(state.dismissing)
        state = state.step(focused = true, imeTargetVisible = false, imeInsetVisible = false, imeVisible = false)
        assertFalse(state.dismissing)
        // Once the new show animation sets target > 0, a subsequent hide dismisses immediately.
        state = state.step(focused = true, imeTargetVisible = true, imeInsetVisible = false, imeVisible = false)
        assertFalse(state.dismissing)
        state = state.step(focused = true, imeTargetVisible = false, imeInsetVisible = true, imeVisible = true)
        assertTrue(state.dismissing)

        // Floating keyboard (`isImeVisible = true` with zero bottom inset) still clears focus on hide.
        var floating = ComposerImeDismissState()
        floating = floating.step(focused = true, imeTargetVisible = false, imeInsetVisible = false, imeVisible = false)
        assertFalse(floating.dismissing)
        floating = floating.step(focused = true, imeTargetVisible = false, imeInsetVisible = false, imeVisible = true)
        assertFalse(floating.dismissing)
        floating = floating.step(focused = true, imeTargetVisible = false, imeInsetVisible = false, imeVisible = false)
        assertTrue(floating.dismissing)

        // Hardware keyboard (no soft IME ever shown) keeps focus indefinitely.
        var hardware = ComposerImeDismissState()
        hardware = hardware.step(focused = true, imeTargetVisible = false, imeInsetVisible = false, imeVisible = false)
        hardware = hardware.step(focused = true, imeTargetVisible = false, imeInsetVisible = false, imeVisible = false)
        assertFalse(hardware.dismissing)
    }
}
