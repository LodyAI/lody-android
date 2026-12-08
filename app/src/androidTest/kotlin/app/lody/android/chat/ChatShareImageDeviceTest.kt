package app.lody.android.chat

import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.LocalContext
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.lody.android.designsystem.LodyTheme
import app.lody.android.diagnostics.MarkdownStylesProbeActivity
import app.lody.android.runtime.ConversationShareData
import app.lody.android.runtime.ShareCardMessage
import app.lody.android.runtime.ShareCardReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatShareImageDeviceTest {
    private val sampleMeta = ShareCardMeta(
        name = "Claude Code",
        cliType = "builtin",
        agentType = "claude-code",
        params = listOf("Claude Sonnet", "~140 tokens"),
        date = "2026-12-07 23:30",
    )

    private fun richMessages(repeatCount: Int = 1): List<ShareCardMessage> = buildList {
        for (i in 0 until repeatCount) {
            add(
                ShareCardMessage(
                    id = "u$i",
                    role = "user",
                    text = "Check @ChatScreen.kt please (#$i)\n\nQuoted text line here",
                    references = listOf(
                        ShareCardReference(6, 20, "mention", "@ChatScreen.kt"),
                        ShareCardReference(34, 55, "quote", "Quoted text line here"),
                    ),
                    estimatedTokens = 25,
                ),
            )
            add(
                ShareCardMessage(
                    id = "a$i",
                    role = "assistant",
                    text = """
                        Here is exchange #$i with **bold**, `inline_code`, and a table:

                        | Column A | Column B | Column C |
                        | --- | --- | --- |
                        | Value 1 | Value 2 | Longer value to trigger width check |

                        ```kotlin
                        fun example$i(): Int {
                            return 42 + $i
                        }
                        ```
                    """.trimIndent(),
                    estimatedTokens = 120,
                    modelName = "Claude Sonnet",
                    userTurnId = "u$i",
                ),
            )
        }
    }

    @Test
    fun offscreenShareHostPreservesExportChildBoundsUnder1x1ParentTraversal() {
        ActivityScenario.launch(MarkdownStylesProbeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val host = OffscreenShareHost(activity, targetWidthPx = 784)
                val child = object : View(activity) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        assertEquals(View.MeasureSpec.EXACTLY, View.MeasureSpec.getMode(widthMeasureSpec))
                        assertEquals(784, View.MeasureSpec.getSize(widthMeasureSpec))
                        assertEquals(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.getMode(heightMeasureSpec))
                        setMeasuredDimension(784, 2400)
                    }
                }
                host.addView(child, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

                // Simulate ViewRootImpl measuring and laying out the host at its 1x1 root footprint.
                val onePx = View.MeasureSpec.makeMeasureSpec(1, View.MeasureSpec.EXACTLY)
                host.measure(onePx, onePx)
                host.layout(0, 0, 1, 1)

                assertEquals(1, host.measuredWidth)
                assertEquals(1, host.measuredHeight)
                assertEquals(784, child.width)
                assertEquals(2400, child.height)
            }
        }
    }

    @Test
    fun renderToPngProducesFullNonBlankCardsAcrossThemesStripsAndModalSheet() {
        ActivityScenario.launch(MarkdownStylesProbeActivity::class.java).use { scenario ->
            val lightLody = exportAndVerify(
                scenario,
                label = "rich-light-lody",
                messages = richMessages(1),
                theme = ShareCardTheme.Light,
                backdrop = ShareCardBackdrop.Lody,
            )
            assertEquals(784, lightLody.width)
            assertTrue("Light card should contain white interior pixels", lightLody.hasColor(0xFFFFFFFF.toInt()))

            val darkLody = exportAndVerify(
                scenario,
                label = "rich-dark-lody",
                messages = richMessages(1),
                theme = ShareCardTheme.Dark,
                backdrop = ShareCardBackdrop.Lody,
            )
            assertEquals(784, darkLody.width)
            assertTrue("Dark card should contain #161618 surface pixels", darkLody.hasColor(0xFF161618.toInt()))

            val lightNone = exportAndVerify(
                scenario,
                label = "rich-light-none",
                messages = richMessages(1),
                theme = ShareCardTheme.Light,
                backdrop = ShareCardBackdrop.None,
            )
            assertEquals(720, lightNone.width)
            assertEquals("None backdrop keeps transparent outer corner", 0, Color.alpha(lightNone.topLeft))
            assertTrue("None backdrop card interior must be opaque", lightNone.hasColor(0xFFFFFFFF.toInt()))

            val multiStrip = exportAndVerify(
                scenario,
                label = "multistrip-light-lody",
                messages = richMessages(6),
                theme = ShareCardTheme.Light,
                backdrop = ShareCardBackdrop.Lody,
            )
            assertTrue("Multi-strip export should exceed 2048px (got ${multiStrip.height})", multiStrip.height > ShareCardModel.STRIP_HEIGHT_PX)

            val scaledDown = exportAndVerify(
                scenario,
                label = "scaledown-light-lody",
                messages = richMessages(26),
                theme = ShareCardTheme.Light,
                backdrop = ShareCardBackdrop.Lody,
            )
            assertTrue("Tall selection should step scale below 2x (width=${scaledDown.width})", scaledDown.width < 784)
            assertTrue("Tall selection must stay <= 16,384px (height=${scaledDown.height})", scaledDown.height <= ShareCardModel.MAX_EXPORT_HEIGHT_PX)

            exportInsideModalBottomSheet(scenario)
        }
    }

    private data class VerifiedPng(
        val width: Int,
        val height: Int,
        val topLeft: Int,
        private val colorSet: Set<Int>,
    ) {
        fun hasColor(argb: Int): Boolean = argb in colorSet
    }

    private fun verifyPngBytes(label: String, result: ShareImageExportResult, opaqueBackdrop: Boolean): VerifiedPng {
        assertTrue("$label: Expected Success, got $result", result is ShareImageExportResult.Success)
        val file = (result as ShareImageExportResult.Success).file
        val bytes = file.readBytes()
        ChatShareImageExporter.deleteStagedFile(file)

        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertTrue("$label: Decoded bitmap must not be null", bitmap != null)
        val w = bitmap!!.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        bitmap.recycle()

        val transparentCount = pixels.count { Color.alpha(it) == 0 }
        val opaqueBlackCount = pixels.count { it == Color.BLACK }
        val distinct = pixels.toHashSet()

        if (opaqueBackdrop) {
            assertEquals("$label (${w}x$h): Expected zero transparent pixels on opaque backdrop", 0, transparentCount)
        } else {
            assertTrue("$label (${w}x$h): Card is mostly transparent ($transparentCount/${pixels.size})", transparentCount < pixels.size / 10)
        }
        assertTrue("$label (${w}x$h): Card is mostly solid black ($opaqueBlackCount/${pixels.size})", opaqueBlackCount < pixels.size / 2)
        assertTrue("$label (${w}x$h): Too few distinct colors (${distinct.size})", distinct.size > 50)

        // Verify every horizontal strip (2048 px) rendered real content at its midpoint.
        var stripStart = 0
        while (stripStart < h) {
            val stripEnd = minOf(h, stripStart + ShareCardModel.STRIP_HEIGHT_PX)
            val probeY = (stripStart + stripEnd) / 2
            val rowColors = HashSet<Int>()
            var opaqueInRow = 0
            for (x in 0 until w) {
                val px = pixels[probeY * w + x]
                if (Color.alpha(px) == 255) opaqueInRow++
                rowColors += px
            }
            assertTrue("$label: Strip y=$stripStart..$stripEnd row $probeY has too few opaque pixels ($opaqueInRow/$w)", opaqueInRow > w / 2)
            assertTrue("$label: Strip y=$stripStart..$stripEnd row $probeY is blank (${rowColors.size} colors)", rowColors.size > 2)
            stripStart = stripEnd
        }

        return VerifiedPng(width = w, height = h, topLeft = pixels[0], colorSet = distinct)
    }

    private fun exportAndVerify(
        scenario: ActivityScenario<MarkdownStylesProbeActivity>,
        label: String,
        messages: List<ShareCardMessage>,
        theme: ShareCardTheme,
        backdrop: ShareCardBackdrop,
    ): VerifiedPng {
        val resultRef = AtomicReference<ShareImageExportResult>()
        val errorRef = AtomicReference<Throwable>()
        val latch = CountDownLatch(1)

        scenario.onActivity { activity ->
            val scope = CoroutineScope(SupervisorJob() + AndroidUiDispatcher.Main)
            val relayoutJob = scope.launch {
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                while (true) {
                    content?.requestLayout()
                    delay(8)
                }
            }
            scope.launch {
                try {
                    resultRef.set(
                        ChatShareImageExporter.renderToPng(
                            context = activity,
                            messages = messages,
                            title = "Export $label",
                            destination = ShareCardDestination.Chat,
                            mat = ShareCardDestination.Chat.defaultMat,
                            theme = theme,
                            backdrop = backdrop,
                            meta = sampleMeta,
                            canProceed = { true },
                        ),
                    )
                } catch (t: Throwable) {
                    errorRef.set(t)
                } finally {
                    relayoutJob.cancel()
                    latch.countDown()
                }
            }
        }

        assertTrue("$label: Timed out", latch.await(60, TimeUnit.SECONDS))
        errorRef.get()?.let { throw it }
        return verifyPngBytes(label, resultRef.get(), opaqueBackdrop = backdrop != ShareCardBackdrop.None)
    }

    private fun exportInsideModalBottomSheet(scenario: ActivityScenario<MarkdownStylesProbeActivity>) {
        val resultRef = AtomicReference<ShareImageExportResult>()
        val errorRef = AtomicReference<Throwable>()
        val latch = CountDownLatch(1)
        val msgs = richMessages(2)
        val data = ConversationShareData(
            messages = msgs,
            title = "Modal sheet export",
            createdAt = 1_732_615_200_000L,
            cliType = "builtin",
            agentType = "claude-code",
            agentName = "Claude Code",
        )

        scenario.onActivity { activity ->
            activity.setContent {
                LodyTheme {
                    Box(Modifier.fillMaxSize()) {
                        ChatShareImageSheet(
                            shareData = data,
                            selectedMessages = msgs,
                            fallbackAgentName = "Claude Code",
                            canProceed = { true },
                            onDismiss = {},
                            onCompleted = {},
                        )
                        val ctx = LocalContext.current
                        LaunchedEffect(Unit) {
                            delay(250)
                            try {
                                resultRef.set(
                                    ChatShareImageExporter.renderToPng(
                                        context = ctx,
                                        messages = msgs,
                                        title = data.title,
                                        destination = ShareCardDestination.Chat,
                                        mat = ShareCardDestination.Chat.defaultMat,
                                        theme = ShareCardTheme.Light,
                                        backdrop = ShareCardBackdrop.Lody,
                                        meta = sampleMeta,
                                        canProceed = { true },
                                    ),
                                )
                            } catch (t: Throwable) {
                                errorRef.set(t)
                            } finally {
                                latch.countDown()
                            }
                        }
                    }
                }
            }
        }

        assertTrue("modal-sheet: Timed out", latch.await(60, TimeUnit.SECONDS))
        errorRef.get()?.let { throw it }
        verifyPngBytes("modal-sheet", resultRef.get(), opaqueBackdrop = true)
    }
}
