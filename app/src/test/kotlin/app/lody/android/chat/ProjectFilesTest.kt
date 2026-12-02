package app.lody.android.chat

import app.lody.android.R
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.FileContent
import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeException as CloudRuntimeException
import app.lody.android.runtime.RuntimeFault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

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

    @Test fun markdownLinksResolveComputerPathsAndLeaveWebAndSourceLinksAlone() {
        assertEquals("docs/setup.md", ProjectFiles.linkedMarkdown("docs/index.md", "setup.md#install"))
        assertEquals("README.md", ProjectFiles.linkedMarkdown("docs/index.md", "../README.md"))
        assertEquals("docs/guides/My Guide.md", ProjectFiles.linkedMarkdown("docs/index.md", "./guides/My%20Guide.md?plain=1"))
        assertEquals("../outside.md", ProjectFiles.linkedMarkdown("README.md", "../outside.md"))
        assertEquals("/tmp/notes.md", ProjectFiles.linkedMarkdown("README.md", "/tmp/notes.md"))
        assertEquals("/tmp/report.md", ProjectFiles.linkedMarkdown("README.md", "/tmp/report.md:12"))
        assertEquals("docs/guide.md", ProjectFiles.linkedMarkdown("docs/index.md", "guide.md:L20C4"))
        assertEquals("/tmp/detail.html", ProjectFiles.linkedMarkdown("/tmp/reports/summary.md", "../detail.html"))
        assertEquals("/tmp/page.html", ProjectFiles.linkedMarkdown("README.md", "file:///tmp/page.html"))
        assertEquals("~/notes/todo.md", ProjectFiles.linkedMarkdown("README.md", "~/notes/todo.md"))
        assertNull(ProjectFiles.linkedMarkdown("README.md", "https://example.com/a.md"))
        assertNull(ProjectFiles.linkedMarkdown("README.md", "mailto:someone@example.com"))
        assertNull(ProjectFiles.linkedMarkdown("README.md", "src/main.kt"))
        assertNull(ProjectFiles.linkedMarkdown("README.md", "#section"))
    }

    @Test fun everyFilePreviewV3ErrorCodeMapsToASpecificString() {
        val expected = mapOf(
            "too_large" to R.string.files_error_too_large,
            "file_not_found" to R.string.files_error_not_found,
            "permission_denied" to R.string.files_error_permission,
            "path_not_allowed" to R.string.files_error_path,
            "decode_error" to R.string.files_error_decode,
            "machine_offline" to R.string.files_error_machine_offline,
            "workspace_root_unavailable" to R.string.files_error_workspace_root_unavailable,
            "session_not_found" to R.string.files_error_session_not_found,
            "not_a_file" to R.string.files_error_not_a_file,
            "invalid_path" to R.string.files_error_invalid_path,
            "unsupported_protocol" to R.string.files_error_unsupported_protocol,
            "transient_io" to R.string.files_error_transient_io,
        )
        for ((code, resource) in expected) {
            val failed = FileContent.Failed("docs/a.md", code)
            assertEquals("code=$code", resource, ProjectFiles.errorMessage(failed.code))
        }
        assertEquals(R.string.files_error_read, ProjectFiles.errorMessage("unknown_code"))
        assertEquals(R.string.files_error_read, ProjectFiles.errorMessage(null as String?))
        assertEquals(R.string.files_error_read, ProjectFiles.errorMessage("   "))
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
}
