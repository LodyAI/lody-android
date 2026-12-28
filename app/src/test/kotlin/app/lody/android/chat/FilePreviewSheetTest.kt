package app.lody.android.chat

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import app.lody.android.R
import app.lody.android.designsystem.LodyTheme
import app.lody.android.images.ProjectImageCache
import app.lody.android.runtime.DirectoryListing
import app.lody.android.runtime.FileChunk
import app.lody.android.runtime.FileContent
import app.lody.android.runtime.RuntimeScope
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class FilePreviewSheetTest {
    @get:Rule val compose = createComposeRule()

    @After
    fun tearDown() {
        ProjectImageCache.shared.clear()
    }

    private fun testPngBytes(): ByteArray {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    }

    @Test fun projectFilesSheetHeaderScrollsLongNameAndPathWithActionsVisible() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val folderPath = "Users/edgerli/lody/repos/workspace/567048a2-c282-478a-b75e-209066ea042a/scratch/verify-quote-card"
        val fileName = "very_long_screenshot_file_name_for_preview_sheet_header_scrolling_verification.png"
        val fullPath = "$folderPath/$fileName"
        val pngBytes = testPngBytes()
        val pngBase64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)

        compose.setContent {
            LodyTheme {
                ProjectFilesSheet(
                    listDir = { _, _, _ -> DirectoryListing(emptyList(), truncated = false) },
                    readFile = { FileContent.Binary(fullPath, pngBytes.size.toLong(), "image/png", pngBase64) },
                    imageCachePrefix = "test-header:",
                    openExternal = {},
                    onDismiss = {},
                    startFile = fullPath,
                )
            }
        }

        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithContentDescription(context.getString(R.string.chat_file_save)).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        val scrollableTitle = compose.onNode(hasScrollAction() and hasAnyDescendant(hasText(fileName)))
        scrollableTitle.assertExists()
        compose.onNode(hasScrollAction() and hasAnyDescendant(hasText(folderPath))).assertExists()

        // Verify horizontal swipe actually advances the scroll offset of the long file name.
        scrollableTitle.performTouchInput { swipeLeft() }
        compose.waitForIdle()
        val scrollOffset = scrollableTitle.fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
            ?.value
            ?.invoke() ?: 0f
        assertTrue(scrollOffset > 0f)

        compose.onNodeWithContentDescription(context.getString(R.string.chat_file_save)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.chat_file_share)).assertIsDisplayed()
    }

    @Test fun projectFilesSheetShortFileNameHasNoHorizontalScrollAction() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val fileName = "a.png"
        val fullPath = "src/$fileName"
        val pngBytes = testPngBytes()
        val pngBase64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)

        compose.setContent {
            LodyTheme {
                ProjectFilesSheet(
                    listDir = { _, _, _ -> DirectoryListing(emptyList(), truncated = false) },
                    readFile = { FileContent.Binary(fullPath, pngBytes.size.toLong(), "image/png", pngBase64) },
                    imageCachePrefix = "test-short:",
                    openExternal = {},
                    onDismiss = {},
                    startFile = fullPath,
                )
            }
        }

        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithContentDescription(context.getString(R.string.chat_file_save)).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        compose.onNodeWithText(fileName).assertIsDisplayed()
        compose.onNode(hasScrollAction() and hasAnyDescendant(hasText(fileName))).assertDoesNotExist()
    }

    @Test fun projectFilesSheetImageClickOpensFullScreenViewerAndCloseReturnsToSheet() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val fileName = "16_two_cards.png"
        val fullPath = "scratch/$fileName"
        val pngBytes = testPngBytes()
        val pngBase64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)

        compose.setContent {
            LodyTheme {
                ProjectFilesSheet(
                    listDir = { _, _, _ -> DirectoryListing(emptyList(), truncated = false) },
                    readFile = { FileContent.Binary(fullPath, pngBytes.size.toLong(), "image/png", pngBase64) },
                    imageCachePrefix = "test-viewer:",
                    openExternal = {},
                    onDismiss = {},
                    startFile = fullPath,
                )
            }
        }

        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithContentDescription(fileName).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        compose.onNodeWithContentDescription(fileName).performClick()

        val closeLabel = context.getString(R.string.chat_image_close)
        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithContentDescription(closeLabel).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        compose.onNodeWithText(context.getString(R.string.chat_image_failed)).assertDoesNotExist()

        compose.onNodeWithContentDescription(closeLabel).performClick()
        compose.waitForIdle()

        compose.onNodeWithContentDescription(closeLabel).assertDoesNotExist()
        compose.onNodeWithText(fileName).assertIsDisplayed()
    }

    @Test fun projectFilesSheetChunkedImageOpensFileImageViewerAndReturnsToSheet() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val fileName = "chunked_large.png"
        val fullPath = "scratch/$fileName"
        val pngBytes = testPngBytes()
        val pngBase64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)

        compose.setContent {
            LodyTheme {
                ProjectFilesSheet(
                    listDir = { _, _, _ -> DirectoryListing(emptyList(), truncated = false) },
                    readFile = { FileContent.Failed(fullPath, "too_large") },
                    readFileChunk = { path, offset, _ ->
                        FileChunk.Ok(
                            path = path,
                            revision = "rev-1",
                            sizeBytes = pngBytes.size.toLong(),
                            offset = offset,
                            data = pngBase64,
                        )
                    },
                    imageCachePrefix = "test-chunked:",
                    openExternal = {},
                    onDismiss = {},
                    startFile = fullPath,
                )
            }
        }

        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithContentDescription(fileName).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        compose.onNodeWithContentDescription(fileName).performClick()

        val closeLabel = context.getString(R.string.chat_image_close)
        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithContentDescription(closeLabel).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        compose.onNodeWithText(context.getString(R.string.chat_image_failed)).assertDoesNotExist()

        compose.onNodeWithContentDescription(closeLabel).performClick()
        compose.waitForIdle()

        compose.onNodeWithContentDescription(closeLabel).assertDoesNotExist()
        compose.onNodeWithText(fileName).assertIsDisplayed()
    }

    @Test fun projectFilesSheetCorruptImageCannotOpenFullScreenViewer() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val fileName = "corrupt.png"
        val fullPath = "scratch/$fileName"
        val badBytes = "not-a-png".toByteArray()
        val badBase64 = Base64.encodeToString(badBytes, Base64.NO_WRAP)

        compose.setContent {
            LodyTheme {
                ProjectFilesSheet(
                    listDir = { _, _, _ -> DirectoryListing(emptyList(), truncated = false) },
                    readFile = { FileContent.Binary(fullPath, badBytes.size.toLong(), "image/png", badBase64) },
                    imageCachePrefix = "test-corrupt:",
                    openExternal = {},
                    onDismiss = {},
                    startFile = fullPath,
                )
            }
        }

        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithText(context.getString(R.string.files_error_decode)).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        compose.onNodeWithContentDescription(fileName).assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.chat_image_close)).assertDoesNotExist()
    }

    @Test fun sessionFileAttachmentSheetScrollsLongNameAndOpensImageViewer() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val fileName = "very_long_uploaded_attachment_image_filename_for_header_scrolling_test.png"
        val pngBytes = testPngBytes()
        val fakeReader = object : SessionFileReader {
            override suspend fun download(
                scope: RuntimeScope,
                sessionId: String,
                file: SessionFileRef,
                directory: File,
            ): File {
                directory.mkdirs()
                return File(directory, SessionFiles.safeName(file.fileName)).apply {
                    writeBytes(pngBytes)
                }
            }
        }
        val target = SessionFileRef(
            id = "file-1",
            fileName = fileName,
            mimeType = "image/png",
            sizeBytes = pngBytes.size.toLong(),
            transport = "r2",
        ).asPreviewable()!!

        compose.setContent {
            LodyTheme {
                val coroutines = rememberCoroutineScope()
                val opener = remember(context, coroutines, fakeReader) {
                    SessionFileOpener(
                        context = context,
                        coroutines = coroutines,
                        reader = fakeReader,
                        scope = RuntimeScope("acct-1", "ws-1"),
                        sessionId = "session-1",
                    )
                }
                SessionFileAttachmentSheet(
                    target = target,
                    opener = opener,
                    onDismiss = {},
                )
            }
        }

        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithContentDescription(fileName).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        compose.onNode(hasScrollAction() and hasAnyDescendant(hasText(fileName))).assertExists()

        compose.onNodeWithContentDescription(fileName).performClick()

        val closeLabel = context.getString(R.string.chat_image_close)
        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithContentDescription(closeLabel).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        compose.onNodeWithText(context.getString(R.string.chat_image_failed)).assertDoesNotExist()

        compose.onNodeWithContentDescription(closeLabel).performClick()
        compose.waitForIdle()

        compose.onNodeWithContentDescription(closeLabel).assertDoesNotExist()
        compose.onNodeWithText(fileName).assertIsDisplayed()
    }

    @Test fun htmlPreviewServerLoadsLargeCssAndImageSubresourcesThroughChunkedFallback() {
        val cssText = "body { background: url('file:///tmp/bg.png'); }\n" + "/* pad */\n".repeat(7000)
        val cssBytes = cssText.toByteArray(Charsets.UTF_8)
        val pngBytes = testPngBytes()
        val files = mapOf(
            "docs/style.css" to cssBytes,
            "docs/hero.png" to pngBytes,
        )
        val chunkSize = 32_768
        val readSubresource: suspend (String) -> FileContent = { path ->
            readComputerFileContent(
                path = path,
                readFile = { FileContent.Failed(it, "too_large") },
                readFileChunk = { requested, offset, _ ->
                    val data = files[requested] ?: return@readComputerFileContent FileChunk.Failed(requested, "file_not_found")
                    val start = offset.toInt()
                    val end = minOf(data.size, start + chunkSize)
                    FileChunk.Ok(
                        path = requested,
                        revision = "cc3.sub1",
                        sizeBytes = data.size.toLong(),
                        offset = offset,
                        data = java.util.Base64.getEncoder().encodeToString(data.copyOfRange(start, end)),
                    )
                },
            )
        }
        val server = HtmlPreviewServer(
            documentPath = "docs/index.html",
            html = "<link rel='stylesheet' href='style.css'><img src='hero.png'>",
            resources = HtmlResourceLoader.Project(readSubresource),
        )
        try {
            val cssResponse = server.intercept(Uri.parse("${server.origin}/__lody_files/docs/style.css"), "GET")
            assertNotNull(cssResponse)
            assertEquals(200, cssResponse!!.statusCode)
            assertEquals("text/css", cssResponse.mimeType)
            val servedCss = cssResponse.data.readBytes().toString(Charsets.UTF_8)
            assertTrue("Expected file:// URL in chunked CSS to be rewritten", servedCss.contains("${server.origin}/__lody_fs/tmp/bg.png"))

            val imgResponse = server.intercept(Uri.parse("${server.origin}/__lody_files/docs/hero.png"), "GET")
            assertNotNull(imgResponse)
            assertEquals(200, imgResponse!!.statusCode)
            assertEquals("image/png", imgResponse.mimeType)
            assertArrayEquals(pngBytes, imgResponse.data.readBytes())
        } finally {
            server.release()
        }
    }

    @Test fun markdownInlineImageCardRendersViaChunkFallbackWhenSingleShotReturnsTooLarge() {
        val pngBytes = testPngBytes()
        val path = "docs/inline_v3.png"
        val host = TranscriptMediaHost(
            readFile = { requested ->
                readComputerFileContent(
                    path = requested,
                    readFile = { FileContent.Failed(it, "too_large") },
                    readFileChunk = { chunkPath, offset, _ ->
                        val start = offset.toInt()
                        val end = minOf(pngBytes.size, start + 64)
                        FileChunk.Ok(
                            path = chunkPath,
                            revision = "cc3.inline1",
                            sizeBytes = pngBytes.size.toLong(),
                            offset = offset,
                            data = java.util.Base64.getEncoder().encodeToString(pngBytes.copyOfRange(start, end)),
                        )
                    },
                )
            },
            imageCachePrefix = "test-inline-chunked:",
            onOpenFile = {},
            onOpenImage = { _, _, _ -> },
        )

        compose.setContent {
            LodyTheme {
                CompositionLocalProvider(LocalTranscriptMediaHost provides host) {
                    MarkdownInlineMediaCard(
                        target = InlineMediaTarget(
                            kind = InlineMediaKind.Image,
                            path = path,
                            alt = "Chunked screenshot",
                            rawDestination = path,
                        ),
                    )
                }
            }
        }

        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithContentDescription("Chunked screenshot").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
    }
}
