package app.lody.android.designsystem

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LodyNumericTextTest {
    @Test
    fun sliceGraphemeBoundsHandlesAsciiChineseEmojiZwjCombiningAndGapsWithoutOverlap() {
        val ascii = sliceGraphemeBounds("123", 0f, 30f) { i -> (i * 10f) to ((i + 1) * 10f) }
        assertEquals(3, ascii.size)
        assertEquals(listOf("1", "2", "3"), ascii.map { it.token })
        assertEquals(0f, ascii[0].left, 0.01f)
        assertEquals(10f, ascii[0].right, 0.01f)
        assertEquals(20f, ascii[2].left, 0.01f)
        assertEquals(30f, ascii[2].right, 0.01f)

        // Chinese characters
        val zh = sliceGraphemeBounds("子会话", 0f, 60f) { i -> (i * 20f) to ((i + 1) * 20f) }
        assertEquals(3, zh.size)
        assertEquals(listOf("子", "会", "话"), zh.map { it.token })

        // Emoji surrogate pair (2 UTF-16 chars -> 1 grapheme cluster)
        val emoji = "\uD83D\uDE80A"
        val emojiSlices = sliceGraphemeBounds(emoji, 0f, 40f) { i ->
            when (i) {
                0 -> 0f to 20f
                1 -> 0f to 0f
                else -> 20f to 40f
            }
        }
        assertEquals(2, emojiSlices.size)
        assertEquals("\uD83D\uDE80", emojiSlices[0].token)
        assertEquals("A", emojiSlices[1].token)

        // ZWJ family emoji (11 UTF-16 chars -> 1 grapheme cluster)
        val zwj = "👨\u200D👩\u200D👧\u200D👦"
        val zwjSlices = sliceGraphemeBounds(zwj, 0f, 24f) { i ->
            if (i == 0) 0f to 24f else 0f to 0f
        }
        assertEquals(1, zwjSlices.size)
        assertEquals(zwj, zwjSlices[0].token)

        // Combining diacritic ("e\u0301" -> 1 grapheme cluster)
        val combining = "e\u0301x"
        val combiningSlices = sliceGraphemeBounds(combining, 0f, 22f) { i ->
            when (i) {
                0 -> 0f to 10f
                1 -> 2f to 11f
                else -> 11f to 22f
            }
        }
        assertEquals(2, combiningSlices.size)
        assertEquals("e\u0301", combiningSlices[0].token)
        assertEquals("x", combiningSlices[1].token)

        // Kerning overlap is clamped so adjacent clips never overlap
        val kerned = sliceGraphemeBounds("AV", 0f, 20f) { i ->
            if (i == 0) 0f to 12f else 9f to 20f
        }
        assertEquals(2, kerned.size)
        assertTrue(kerned[1].left >= kerned[0].right)

        // Middle gap between glyphs gets an empty-token slice
        val middleGap = sliceGraphemeBounds("ab", 0f, 24f) { i ->
            if (i == 0) 0f to 8f else 14f to 24f
        }
        assertEquals(3, middleGap.size)
        assertEquals(TextWaveSlice(8f, 14f, ""), middleGap[1])

        // Trailing ellipsis fills remaining [prevRight, lineRight] with empty token
        val truncated = sliceGraphemeBounds("abcd", 0f, 36f) { i ->
            if (i < 2) (i * 10f) to ((i + 1) * 10f) else 0f to 0f
        }
        assertEquals(3, truncated.size)
        assertEquals(20f, truncated.last().left, 0.01f)
        assertEquals(36f, truncated.last().right, 0.01f)
        assertEquals("", truncated.last().token)
    }

    @Test
    fun sliceGraphemeBoundsCoversRtlLeadingEllipsisNonZeroLineLeftAndFullSpan() {
        val rtlTruncated = sliceGraphemeBounds("abcd", lineLeft = 10f, lineRight = 50f) { i ->
            when (i) {
                0 -> 36f to 50f
                1 -> 24f to 36f
                else -> 0f to 0f
            }
        }
        assertEquals(3, rtlTruncated.size)
        assertEquals(TextWaveSlice(10f, 24f, ""), rtlTruncated[0])
        assertEquals(TextWaveSlice(24f, 36f, "b"), rtlTruncated[1])
        assertEquals(TextWaveSlice(36f, 50f, "a"), rtlTruncated[2])
        for (i in 0 until rtlTruncated.lastIndex) {
            assertEquals(rtlTruncated[i].right, rtlTruncated[i + 1].left, 0.01f)
        }
    }

    @Test
    fun diffWaveSlicesMatchesPrefixSuffixGuardsUnrelatedSingleTailAndKeepsSharedDigits() {
        fun slicesFor(s: String) = s.mapIndexed { idx, ch -> TextWaveSlice(idx * 10f, (idx + 1) * 10f, ch.toString()) }

        // "调用了 6 个命令" -> "调用了 7 个命令": matches prefix "调用了 " and suffix " 个命令"
        val cmdDiff = diffWaveSlices(slicesFor("调用了 6 个命令"), slicesFor("调用了 7 个命令"), rtl = false)
        assertEquals(listOf("6"), cmdDiff.removed.map { it.token })
        assertEquals(listOf("7"), cmdDiff.inserted.map { it.token })
        assertEquals(8, cmdDiff.matched.size)

        // "9 sub-chats" -> "9 chats"
        val chatDiff = diffWaveSlices(slicesFor("9 sub-chats"), slicesFor("9 chats"), rtl = false)
        assertEquals(listOf("s", "u", "b", "-"), chatDiff.removed.map { it.token })
        assertTrue(chatDiff.inserted.isEmpty())
        assertEquals(7, chatDiff.matched.size)

        // "3/9 unread" -> "2/9 unread"
        val unreadDiff = diffWaveSlices(slicesFor("3/9 unread"), slicesFor("2/9 unread"), rtl = false)
        assertEquals(listOf("3"), unreadDiff.removed.map { it.token })
        assertEquals(listOf("2"), unreadDiff.inserted.map { it.token })
        assertEquals(9, unreadDiff.matched.size)

        // Unrelated long <-> short strings sharing only 1 trailing char must not match that 1-char suffix
        val unrelated = diffWaveSlices(slicesFor("alpha beta!"), slicesFor("test!"), rtl = false)
        assertTrue(unrelated.matched.isEmpty())
        assertEquals(11, unrelated.removed.size)
        assertEquals(5, unrelated.inserted.size)

        // "19" -> "29" keeps "9"
        val digitDiff = diffWaveSlices(slicesFor("19"), slicesFor("29"), rtl = false)
        assertEquals(listOf("1"), digitDiff.removed.map { it.token })
        assertEquals(listOf("2"), digitDiff.inserted.map { it.token })
        assertEquals(listOf("9"), digitDiff.matched.map { it.second.token })

        // Overlapping prefix/suffix: "aa" -> "aaa"
        val overlap = diffWaveSlices(slicesFor("aa"), slicesFor("aaa"), rtl = false)
        assertEquals(2, overlap.matched.size)
        assertTrue(overlap.removed.isEmpty())
        assertEquals(listOf("a"), overlap.inserted.map { it.token })

        // Empty-token slices (e.g. ellipsis/gaps) never match even when both sides have ""
        val emptyOld = listOf(TextWaveSlice(0f, 10f, ""), TextWaveSlice(10f, 20f, "a"))
        val emptyNew = listOf(TextWaveSlice(0f, 10f, ""), TextWaveSlice(10f, 20f, "b"))
        val emptyDiff = diffWaveSlices(emptyOld, emptyNew, rtl = false)
        assertTrue(emptyDiff.matched.isEmpty())
        assertEquals(2, emptyDiff.removed.size)
        assertEquals(2, emptyDiff.inserted.size)

        // RTL diff matches reading-order prefix/suffix (physical right-to-left)
        val rtlOld = listOf(
            TextWaveSlice(0f, 10f, "1"),
            TextWaveSlice(10f, 20f, " "),
            TextWaveSlice(20f, 30f, "א"),
        )
        val rtlNew = listOf(
            TextWaveSlice(0f, 10f, "2"),
            TextWaveSlice(10f, 20f, " "),
            TextWaveSlice(20f, 30f, "א"),
        )
        val rtlDiff = diffWaveSlices(rtlOld, rtlNew, rtl = true)
        assertEquals(listOf("1"), rtlDiff.removed.map { it.token })
        assertEquals(listOf("2"), rtlDiff.inserted.map { it.token })
        assertEquals(listOf("א", " "), rtlDiff.matched.map { it.second.token })
    }

    @Test
    fun countChangedGraphemesMatchesDiffRules() {
        assertEquals(1, countChangedGraphemes("调用了 6 个命令", "调用了 7 个命令"))
        assertEquals(4, countChangedGraphemes("9 sub-chats", "9 chats"))
        assertEquals(1, countChangedGraphemes("aa", "aaa"))
        assertEquals(11, countChangedGraphemes("alpha beta!", "test!"))
    }

    @Test
    fun computeWaveTimingScalesAndCapsDurationAndWaveSpan() {
        val single = computeWaveTiming(1)
        assertEquals(320, single.durationMillis)
        assertEquals(0f, single.waveSpan, 0.001f)

        val five = computeWaveTiming(5)
        assertEquals(376, five.durationMillis)
        assertEquals(56f / 376f, five.waveSpan, 0.001f)

        val thirty = computeWaveTiming(30)
        assertEquals(520, thirty.durationMillis)
        assertEquals(200f / 520f, thirty.waveSpan, 0.001f)
    }

    @Test
    fun waveLocalProgressStaggersMonotonicallyInReadingOrder() {
        val master = 0.45f
        val left = waveLocalProgress(master, 0.0f)
        val mid = waveLocalProgress(master, 0.5f)
        val right = waveLocalProgress(master, 1.0f)
        assertTrue(left > mid && mid > right)
        assertEquals(0f, waveLocalProgress(0f, 0.5f), 0.001f)
        assertEquals(1f, waveLocalProgress(1f, 1.0f), 0.001f)
        assertEquals(0.45f, waveLocalProgress(0.45f, 0.8f, waveSpan = 0f), 0.001f)
    }

    @Test
    fun waveExitAndEnterTransformsRespectAppleCurvesScaleBlurAndCriticallyDampedSettle() {
        val exitStart = waveExitTransform(0f, direction = 1)
        assertEquals(1f, exitStart.alpha, 0.001f)
        assertEquals(0f, exitStart.offsetYFactor, 0.001f)
        assertEquals(1f, exitStart.scale, 0.001f)
        assertEquals(0f, exitStart.blurFraction, 0.001f)

        val exitEnd = waveExitTransform(0.72f, direction = 1)
        assertEquals(0f, exitEnd.alpha, 0.001f)
        assertEquals(1f, exitEnd.offsetYFactor, 0.001f)
        assertEquals(0.68f, exitEnd.scale, 0.001f)
        assertEquals(1f, exitEnd.blurFraction, 0.001f)

        val exitReverse = waveExitTransform(0.72f, direction = -1)
        assertEquals(-1f, exitReverse.offsetYFactor, 0.001f)

        val enterDelay = waveEnterTransform(0.08f, direction = 1)
        assertEquals(0f, enterDelay.alpha, 0.001f)
        assertEquals(-1f, enterDelay.offsetYFactor, 0.001f)
        assertEquals(0.68f, enterDelay.scale, 0.001f)
        assertEquals(1f, enterDelay.blurFraction, 0.001f)

        // Critically damped spring settles monotonically from -1f toward 0f without overshoot
        var prevOffset = -1f
        for (step in 1..20) {
            val t = 0.08f + (step / 20f) * 0.92f
            val tr = waveEnterTransform(t, direction = 1)
            assertTrue("Expected monotonic settle without overshoot at step $step, got ${tr.offsetYFactor}", tr.offsetYFactor >= prevOffset - 1e-5f && tr.offsetYFactor <= 1e-5f)
            prevOffset = tr.offsetYFactor
        }

        val enterEnd = waveEnterTransform(1f, direction = 1)
        assertEquals(1f, enterEnd.alpha, 0.001f)
        assertEquals(0f, enterEnd.offsetYFactor, 0.001f)
        assertEquals(1f, enterEnd.scale, 0.001f)
        assertEquals(0f, enterEnd.blurFraction, 0.001f)
    }

    @Test
    fun blurPremultipliedArgbSpreadsAlphaSafelyAtBoundaries() {
        val pixels = IntArray(5 * 5)
        pixels[2 * 5 + 2] = (255 shl 24) or (200 shl 16) or (100 shl 8) or 50
        blurPremultipliedArgb(pixels, width = 5, height = 5, radius = 1, passes = 2)
        val centerA = (pixels[2 * 5 + 2] ushr 24) and 0xFF
        val neighborA = (pixels[2 * 5 + 1] ushr 24) and 0xFF
        assertTrue("Center alpha should diffuse below 255, got $centerA", centerA in 1..254)
        assertTrue("Neighbor alpha should become non-zero, got $neighborA", neighborA > 0)

        // Boundary / zero-size safety
        blurPremultipliedArgb(IntArray(0), width = 0, height = 0, radius = 1)
        blurPremultipliedArgb(pixels, width = 5, height = 5, radius = 0)
    }

    @Test
    fun blurUnpremultipliedArgbPreservesWhiteAndColoredRgbWithoutDarkHalo() {
        fun assertFidelity(a: Int, r: Int, g: Int, b: Int) {
            val pixels = IntArray(7 * 7)
            val center = (a shl 24) or (r shl 16) or (g shl 8) or b
            for (y in 2..4) {
                for (x in 2..4) {
                    pixels[y * 7 + x] = center
                }
            }
            blurUnpremultipliedArgb(pixels, width = 7, height = 7, radius = 1, passes = 2)
            // Check blurred neighbors preserve original RGB (within ±3 for visible alpha >= 64, and within 8-bit premul quantization 255/pa + 3 for tiny edge alpha)
            for (p in pixels) {
                val pa = (p ushr 24) and 0xFF
                if (pa > 0) {
                    val pr = (p ushr 16) and 0xFF
                    val pg = (p ushr 8) and 0xFF
                    val pb = p and 0xFF
                    val tol = if (pa >= 64) 3 else (255 / pa) + 3
                    assertTrue("R fidelity failed for ($a,$r,$g,$b) -> ($pa,$pr,$pg,$pb)", kotlin.math.abs(pr - r) <= tol)
                    assertTrue("G fidelity failed for ($a,$r,$g,$b) -> ($pa,$pr,$pg,$pb)", kotlin.math.abs(pg - g) <= tol)
                    assertTrue("B fidelity failed for ($a,$r,$g,$b) -> ($pa,$pr,$pg,$pb)", kotlin.math.abs(pb - b) <= tol)
                }
            }
        }

        assertFidelity(255, 255, 255, 255)
        assertFidelity(255, 52, 95, 189)
    }
}
