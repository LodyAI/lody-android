package app.lody.android.chat

import app.lody.android.R
import app.lody.android.auth.AuthFailure
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.FileChunk
import app.lody.android.runtime.FileContent
import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeException as CloudRuntimeException
import app.lody.android.runtime.RuntimeFault
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.util.Base64

class ProjectFilesTest {
    private fun session(projectId: String, archived: Boolean = false) =
        CatalogSession("s", "m", projectId, "Docs", "idle", archived, false, "2026-11-11T00:00:00Z")

    @Test fun onlyLiveLocalProjectConversationsOfferBrowseFiles() {
        assertTrue(ProjectFiles.browsable(session("m:local:project-1"), creating = false))
        assertFalse(ProjectFiles.browsable(session("m:local:project-1"), creating = true))
        assertFalse(ProjectFiles.browsable(session("m:local:project-1", archived = true), creating = false))
        assertFalse(ProjectFiles.browsable(session("github:owner/repo"), creating = false))
        assertFalse(ProjectFiles.browsable(session(":local:project-1"), creating = false))
        assertFalse(ProjectFiles.browsable(session("m:local:"), creating = false))
        assertFalse(ProjectFiles.browsable(null, creating = false))
    }

    @Test fun markdownFilesOpenAndOthersStayListed() {
        assertTrue(ProjectFiles.isMarkdown("README.md"))
        assertTrue(ProjectFiles.isMarkdown("docs/Guide.MARKDOWN"))
        assertTrue(ProjectFiles.isMarkdown("page.mdx"))
        assertFalse(ProjectFiles.isMarkdown("main.kt"))
        assertFalse(ProjectFiles.isMarkdown("md"))
        assertFalse(ProjectFiles.isMarkdown("notes.md/readme"))
        assertEquals("README.md", ProjectFiles.join("", "README.md"))
        assertEquals("docs/a.md", ProjectFiles.join("docs", "a.md"))
    }

    @Test fun imageReplacementHintOnlyFiresWhenAShownCachedVersionChanged() {
        assertFalse(ProjectFiles.imageReplaced(cachedVersion = null, shownVersion = 3))
        assertFalse(ProjectFiles.imageReplaced(cachedVersion = 3, shownVersion = null))
        assertFalse(ProjectFiles.imageReplaced(cachedVersion = 3, shownVersion = 3))
        assertTrue(ProjectFiles.imageReplaced(cachedVersion = 3, shownVersion = 4))
    }

    @Test fun markdownLinksResolveComputerPathsAndLeaveWebAndSourceLinksAlone() {
        assertEquals("docs/setup.md", ProjectFiles.linkedFile("docs/index.md", "setup.md#install"))
        assertEquals("README.md", ProjectFiles.linkedFile("docs/index.md", "../README.md"))
        assertEquals("docs/guides/My Guide.md", ProjectFiles.linkedFile("docs/index.md", "./guides/My%20Guide.md?plain=1"))
        assertEquals("../outside.md", ProjectFiles.linkedFile("README.md", "../outside.md"))
        assertEquals("/tmp/notes.md", ProjectFiles.linkedFile("README.md", "/tmp/notes.md"))
        assertEquals("/tmp/report.md", ProjectFiles.linkedFile("README.md", "/tmp/report.md:12"))
        assertEquals("docs/guide.md", ProjectFiles.linkedFile("docs/index.md", "guide.md:L20C4"))
        assertEquals("/tmp/detail.html", ProjectFiles.linkedFile("/tmp/reports/summary.md", "../detail.html"))
        assertEquals("/tmp/page.html", ProjectFiles.linkedFile("README.md", "file:///tmp/page.html"))
        assertEquals("~/notes/todo.md", ProjectFiles.linkedFile("README.md", "~/notes/todo.md"))
        assertNull(ProjectFiles.linkedFile("README.md", "https://example.com/a.md"))
        assertNull(ProjectFiles.linkedFile("README.md", "mailto:someone@example.com"))
        assertNull(ProjectFiles.linkedFile("README.md", "src/main.kt"))
        assertNull(ProjectFiles.linkedFile("README.md", "#section"))
    }

    @Test fun everyFilePreviewV3ErrorCodeMapsToASpecificStringAndRetryability() {
        val expected = mapOf(
            "too_large" to (R.string.files_error_too_large to false),
            "file_not_found" to (R.string.files_error_not_found to false),
            "permission_denied" to (R.string.files_error_permission to false),
            "forbidden" to (R.string.files_error_permission to false),
            "session_archived" to (R.string.chat_error_session_archived to false),
            "path_not_allowed" to (R.string.files_error_path to false),
            "decode_error" to (R.string.files_error_decode to false),
            "machine_offline" to (R.string.files_error_machine_offline to true),
            "workspace_root_unavailable" to (R.string.files_error_workspace_root_unavailable to true),
            "session_not_found" to (R.string.files_error_session_not_found to false),
            "not_a_file" to (R.string.files_error_not_a_file to false),
            "invalid_path" to (R.string.files_error_invalid_path to false),
            "unsupported_protocol" to (R.string.files_error_unsupported_protocol to false),
            "transient_io" to (R.string.files_error_transient_io to true),
        )
        for ((code, spec) in expected) {
            val (resource, retryable) = spec
            val failed = FileContent.Failed("docs/a.md", code)
            assertEquals("code=$code", resource, ProjectFiles.errorMessage(failed.code))
            assertEquals("retryable code=$code", retryable, ProjectFiles.isRetryableCode(failed.code))
            val runtimeError = CloudRuntimeException(RuntimeFault("runtime_command_failed:$code", RuntimeErrorCategory.RUNTIME))
            assertEquals("retryable error=$code", retryable, ProjectFiles.isRetryable(runtimeError))
        }
        assertEquals(R.string.files_error_read, ProjectFiles.errorMessage("unknown_code"))
        assertEquals(R.string.files_error_read, ProjectFiles.errorMessage(null as String?))
        assertEquals(R.string.files_error_read, ProjectFiles.errorMessage("   "))
        assertTrue(ProjectFiles.isRetryableCode("unknown_code"))
        assertTrue(ProjectFiles.isRetryable(AuthFailure("network_unavailable")))
        assertFalse(ProjectFiles.isRetryable(AuthFailure("auth_expired")))
        assertTrue(ProjectFiles.isRetryable(SocketTimeoutException()))
    }

    @Test fun thrownExceptionsClassifyOfflineTimeoutSyncingAndEmbeddedPreviewCodes() {
        for (offline in listOf(
            "machine_offline",
            "machine_unavailable",
            "runtime_command_failed:machine_unavailable",
            "offline",
            "disconnected",
            "not_connected",
        )) {
            assertEquals(offline, R.string.files_error_machine_offline, ProjectFiles.errorMessage(IllegalStateException(offline)))
        }

        for (timeout in listOf(
            "send_timeout",
            "timeout",
            "command_timeout",
            "runtime_command_failed:timeout",
            "runtime_command_failed:runtime_timeout",
        )) {
            assertEquals(timeout, R.string.files_error_timeout, ProjectFiles.errorMessage(IllegalStateException(timeout)))
        }
        assertEquals(R.string.files_error_timeout, ProjectFiles.errorMessage(SocketTimeoutException()))

        for (notReady in listOf(
            "not_ready",
            "metadata_not_ready",
            "runtime_not_ready",
            "runtime_command_failed:metadata_not_ready",
        )) {
            assertEquals(notReady, R.string.files_error_not_ready, ProjectFiles.errorMessage(IllegalStateException(notReady)))
        }

        assertEquals(
            R.string.files_error_not_ready,
            ProjectFiles.errorMessage(CloudRuntimeException(RuntimeFault("runtime_command_failed:metadata_not_ready", RuntimeErrorCategory.RUNTIME))),
        )
        assertEquals(
            R.string.files_error_workspace_root_unavailable,
            ProjectFiles.errorMessage(CloudRuntimeException(RuntimeFault("runtime_command_failed:workspace_root_unavailable", RuntimeErrorCategory.RUNTIME))),
        )
        assertEquals(
            R.string.files_error_invalid_path,
            ProjectFiles.errorMessage(IllegalStateException("readFile failed: invalid_path")),
        )
        assertEquals(
            R.string.files_error_session_not_found,
            ProjectFiles.errorMessage(IllegalStateException("wrapper", IllegalStateException("session_not_found"))),
        )
        assertEquals(R.string.files_error_read, ProjectFiles.errorMessage(IllegalStateException("runtime_command_failed")))
        assertEquals(R.string.files_error_read, ProjectFiles.errorMessage(IllegalStateException()))
        assertEquals(
            R.string.files_error_folder,
            ProjectFiles.errorMessage(IllegalStateException("unexpected"), fallback = R.string.files_error_folder),
        )
    }

    @Test fun chunkDownloadErrorsAndVideoClassification() {
        assertTrue(ProjectFiles.isVideo("/tmp/demo.mp4"))
        assertTrue(ProjectFiles.isVideo("clips/screen.MOV"))
        assertFalse(ProjectFiles.isVideo("/tmp/overview.png"))
        assertTrue(ProjectFiles.isPdf("/tmp/spec.pdf"))

        assertEquals(R.string.files_error_paid_plan_required, ProjectFiles.errorMessage("paid_plan_required"))
        assertFalse(ProjectFiles.isRetryableCode("paid_plan_required"))
        assertEquals(R.string.files_error_file_changed, ProjectFiles.errorMessage("file_changed"))
        assertFalse(ProjectFiles.isRetryableCode("file_changed"))
    }

    @Test fun readComputerFileContentFallsBackToChunksAndEnforcesBudgetAndIntegrity() = runBlocking {
        // 1. Single-shot success does not invoke readFileChunk.
        var chunkCalls = 0
        val small = readComputerFileContent(
            path = "docs/small.txt",
            readFile = { FileContent.Text(it, "hello", 5) },
            readFileChunk = { _, _, _ -> chunkCalls += 1; error("must not call chunk") },
        )
        assertEquals(FileContent.Text("docs/small.txt", "hello", 5), small)
        assertEquals(0, chunkCalls)

        // 2. Non-too_large error passes through without chunk fallback.
        val denied = readComputerFileContent(
            path = "docs/secret.txt",
            readFile = { FileContent.Failed(it, "permission_denied") },
            readFileChunk = { _, _, _ -> error("must not call chunk") },
        )
        assertEquals(FileContent.Failed("docs/secret.txt", "permission_denied"), denied)

        // 3. Large UTF-8 JS (> 64 KiB) assembles across chunks and preserves revision/offset sequencing.
        val scriptText = "const x = '0123456789abcdef';\n".repeat(3000) // ~90 KiB
        val scriptBytes = scriptText.toByteArray(Charsets.UTF_8)
        val chunkSize = 65_536
        val seenOffsets = mutableListOf<Long>()
        val seenRevisions = mutableListOf<String?>()
        val assembledScript = readComputerFileContent(
            path = "assets/app.js",
            readFile = { FileContent.Failed(it, "too_large") },
            readFileChunk = { path, offset, revision ->
                seenOffsets += offset
                seenRevisions += revision
                val start = offset.toInt()
                val end = minOf(scriptBytes.size, start + chunkSize)
                FileChunk.Ok(
                    path = path,
                    revision = "cc3.rev1",
                    sizeBytes = scriptBytes.size.toLong(),
                    offset = offset,
                    data = Base64.getEncoder().encodeToString(scriptBytes.copyOfRange(start, end)),
                )
            },
        )
        assertTrue(assembledScript is FileContent.Text)
        assertEquals(scriptText, (assembledScript as FileContent.Text).text)
        assertEquals(scriptBytes.size.toLong(), assembledScript.bytes)
        assertEquals(listOf(0L, 65_536L), seenOffsets)
        assertEquals(listOf(null, "cc3.rev1"), seenRevisions)

        // 4. Large binary PNG (> 64 KiB) assembles as FileContent.Binary with image/png mimeType.
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D)
        val pngBytes = pngHeader + ByteArray(80_000) { 0xAB.toByte() }
        val assembledPng = readComputerFileContent(
            path = "docs/screenshot.png",
            readFile = { FileContent.Failed(it, "too_large") },
            readFileChunk = { path, offset, _ ->
                val start = offset.toInt()
                val end = minOf(pngBytes.size, start + chunkSize)
                FileChunk.Ok(
                    path = path,
                    revision = "cc3.png1",
                    sizeBytes = pngBytes.size.toLong(),
                    offset = offset,
                    data = Base64.getEncoder().encodeToString(pngBytes.copyOfRange(start, end)),
                )
            },
        )
        assertTrue(assembledPng is FileContent.Binary)
        val pngBinary = assembledPng as FileContent.Binary
        assertEquals("image/png", pngBinary.mimeType)
        assertEquals(pngBytes.size.toLong(), pngBinary.bytes)
        assertArrayEquals(pngBytes, Base64.getDecoder().decode(pngBinary.base64))

        // 5. Files exceeding maxBytes fail fast on chunk 0.
        var overBudgetCalls = 0
        val overBudget = readComputerFileContent(
            path = "docs/huge.png",
            readFile = { FileContent.Failed(it, "too_large") },
            readFileChunk = { path, offset, _ ->
                overBudgetCalls += 1
                FileChunk.Ok(
                    path = path,
                    revision = "cc3.huge",
                    sizeBytes = 250_000L,
                    offset = offset,
                    data = Base64.getEncoder().encodeToString(ByteArray(16) { 1 }),
                )
            },
            maxBytes = 100_000L,
        )
        assertEquals(FileContent.Failed("docs/huge.png", "too_large"), overBudget)
        assertEquals(1, overBudgetCalls)

        // 6. unsupported_protocol maps back to too_large; revision drift maps to file_changed; bad offset maps to decode_error.
        val unsupported = readComputerFileContent(
            path = "legacy.bin",
            readFile = { FileContent.Failed(it, "too_large") },
            readFileChunk = { path, _, _ -> FileChunk.Failed(path, "unsupported_protocol") },
        )
        assertEquals(FileContent.Failed("legacy.bin", "too_large"), unsupported)

        val drifted = readComputerFileContent(
            path = "changing.txt",
            readFile = { FileContent.Failed(it, "too_large") },
            readFileChunk = { path, offset, _ ->
                FileChunk.Ok(
                    path = path,
                    revision = if (offset == 0L) "rev-a" else "rev-b",
                    sizeBytes = 100L,
                    offset = offset,
                    data = Base64.getEncoder().encodeToString(ByteArray(50) { 65 }),
                )
            },
        )
        assertEquals(FileContent.Failed("changing.txt", "file_changed"), drifted)

        val badOffset = readComputerFileContent(
            path = "bad-offset.txt",
            readFile = { FileContent.Failed(it, "too_large") },
            readFileChunk = { path, _, _ ->
                FileChunk.Ok(
                    path = path,
                    revision = "rev-1",
                    sizeBytes = 100L,
                    offset = 10L,
                    data = Base64.getEncoder().encodeToString(ByteArray(10) { 65 }),
                )
            },
        )
        assertEquals(FileContent.Failed("bad-offset.txt", "decode_error"), badOffset)

        // 7. Missing readFileChunk keeps too_large cleanly.
        val noChunker = readComputerFileContent(
            path = "big.txt",
            readFile = { FileContent.Failed(it, "too_large") },
            readFileChunk = null,
        )
        assertEquals(FileContent.Failed("big.txt", "too_large"), noChunker)
    }
}
