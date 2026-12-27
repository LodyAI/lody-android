package app.lody.android.diagnostics

import app.lody.android.runtime.ConnectionTrace
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import javax.xml.parsers.DocumentBuilderFactory

class DiagnosticsStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        Diagnostics.installForTest(null)
    }

    private fun testEnv() = DiagnosticsEnvironment(
        appVersion = "1.2.3",
        buildCode = "42",
        osVersion = "15",
        apiLevel = 35,
        device = "Pixel 9",
        runtimeBackend = "rust",
    )

    @Test
    fun recordsFiltersWindowsAndExportsHeaderWithLiveSnapshot() {
        var clock = 1_700_000_000_000L
        val dir = tempFolder.newFolder("diag-windows")
        val store = DiagnosticsStore(
            directory = dir,
            nowMs = { clock },
            environment = ::testEnv,
        )

        // 8 days old -> pruned past 7-day retention
        clock = 1_700_000_000_000L - 8L * 86_400_000L
        store.record("app", "launch", mapOf("build" to "42"))
        // 2 days old -> inside 7d only
        clock = 1_700_000_000_000L - 2L * 86_400_000L
        store.record("catalog", "sync_failed", mapOf("syncCode" to "network_or_auth"))
        // 30 minutes old -> inside 1h, 24h, 7d
        clock = 1_700_000_000_000L - 1_800_000L
        store.record("session-sync", "read_retry", mapOf("readStage" to "bootstrap", "attempts" to "2"))
        // 5 minutes old -> inside 15m, 1h, 24h, 7d
        clock = 1_700_000_000_000L - 300_000L
        store.record("runtime", "phase_changed", mapOf("runtimeBackend" to "rust", "runtimePhase" to "syncing", "generation" to "3"))
        store.flush()

        clock = 1_700_000_000_000L
        assertEquals(1, store.count(900))
        assertEquals(2, store.count(3600))
        assertEquals(2, store.count(86400))
        assertEquals(3, store.count(604800))

        val exported = store.exportText(
            windowSeconds = 3600,
            liveSnapshot = DiagnosticsLiveSnapshot(
                runtimeBackend = "rust",
                catalogPhase = "SYNCING",
                catalogFailure = "network_or_auth",
                cached = true,
                streams = 2,
                sessions = 14,
                projects = 3,
                runtimePhase = "READY",
                runtimeGeneration = 3L,
                automaticRestarts = 1,
                recoveryReason = "watchdog_timeout",
                runtimeActive = true,
                workspaceMode = "PLAINTEXT",
                authVerified = true,
            ),
        )
        assertTrue(exported.contains("Lody diagnostics\n"))
        assertTrue(exported.contains("App: 1.2.3 (42)\n"))
        assertTrue(exported.contains("OS: Android 15 (API 35)\n"))
        assertTrue(exported.contains("Device: Pixel 9\n"))
        assertTrue(exported.contains("Runtime: rust\n"))
        assertTrue(exported.contains("Records: 2\n"))
        assertTrue(
            exported.contains(
                "Current state: backend=rust catalog=syncing catalogFailure=network_or_auth cached=true streams=2 sessions=14 projects=3 runtime=ready gen=3 restarts=1 recovery=watchdog_timeout active=true mode=plaintext verified=true",
            ),
        )
        val jsonLines = exported.lineSequence().filter { it.startsWith("{") }.toList()
        assertEquals(2, jsonLines.size)
        assertTrue(jsonLines[0].contains("\"event\":\"read_retry\""))
        assertTrue(jsonLines[1].contains("\"event\":\"phase_changed\""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnsupportedExportWindow() {
        val store = DiagnosticsStore(directory = tempFolder.newFolder("diag-invalid-range"))
        store.count(120)
    }

    @Test
    fun stripsSecretsPayloadsAndUnallowlistedMetadata() {
        val dir = tempFolder.newFolder("diag-privacy")
        val store = DiagnosticsStore(directory = dir, nowMs = { 1_700_000_000_000L }, environment = ::testEnv)
        val safeSession = DiagnosticsStore.correlation("secret-session-id-123")
        assertEquals(16, safeSession.length)
        assertTrue(Regex("^[0-9a-f]{16}$").matches(safeSession))

        store.record(
            category = "session-sync",
            event = "read_retry",
            fields = mapOf(
                "session" to safeSession,
                "readStage" to "bootstrap",
                "syncCode" to "network_or_auth",
                // Forbidden / sensitive values that MUST be dropped:
                "token" to "Bearer super-secret-jwt",
                "messageBody" to "private chat content",
                "workspaceName" to "Secret Corp",
                "email" to "user@example.com",
                "url" to "https://streams.lody.ai/ds/lody/ws:meta?token=abc",
                "failureCode" to "Bearer secret-token",
                "httpStatus" to "999",
            ),
        )
        store.flush()

        val exported = store.exportText(3600)
        assertTrue(exported.contains("\"session\":\"$safeSession\""))
        assertTrue(exported.contains("\"readStage\":\"bootstrap\""))
        assertTrue(exported.contains("\"syncCode\":\"network_or_auth\""))
        assertFalse(exported.contains("super-secret-jwt"))
        assertFalse(exported.contains("private chat content"))
        assertFalse(exported.contains("Secret Corp"))
        assertFalse(exported.contains("user@example.com"))
        assertFalse(exported.contains("streams.lody.ai"))
        assertFalse(exported.contains("secret-session-id-123"))
        assertFalse(exported.contains("failureCode"))
        assertFalse(exported.contains("httpStatus"))
    }

    @Test
    fun rotatesFilesUnderByteCapAndClearsCleanly() {
        var clock = 1_700_000_000_000L
        val dir = tempFolder.newFolder("diag-rotate")
        // Small cap to force rotation between current.jsonl and previous.jsonl
        val store = DiagnosticsStore(directory = dir, maxBytes = 1024, nowMs = { clock }, environment = ::testEnv)
        repeat(20) { index ->
            clock += 1_000L
            store.record("runtime", "phase_changed", mapOf("runtimePhase" to "syncing", "generation" to index.toString()))
        }
        store.flush()

        val previous = File(dir, "previous.jsonl")
        val current = File(dir, "current.jsonl")
        assertTrue("Expected rotation to create previous.jsonl", previous.exists())
        assertTrue("Expected current.jsonl to exist", current.exists())
        assertTrue("Expected total size bounded by maxBytes", previous.length() + current.length() <= 1024L)
        assertTrue(store.count(3600) in 1..20)

        store.clear()
        assertEquals(0, store.count(3600))
        assertFalse(previous.exists())
        assertFalse(current.exists())
    }

    @Test
    fun repairsCorruptLinesAndRejectsOversizedFiles() {
        val dir = tempFolder.newFolder("diag-corrupt")
        val store = DiagnosticsStore(directory = dir, maxBytes = 2048, nowMs = { 1_700_000_000_000L }, environment = ::testEnv)
        store.recordSync("app", "launch", mapOf("build" to "1"))
        val current = File(dir, "current.jsonl")
        current.appendText("{broken-json-line\n")

        assertEquals(1, store.count(3600))
        val repairedLines = current.readLines().filter { it.isNotEmpty() }
        assertEquals(1, repairedLines.size)

        // Exceed maxBytes -> read must fail closed rather than OOMing.
        current.writeText("x".repeat(3000))
        try {
            store.count(3600)
            fail("Expected IOException for oversized diagnostics file")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    fun copyableTextTruncatesToNewestRecordsWithinBinderBudget() {
        var clock = 1_700_000_000_000L
        val dir = tempFolder.newFolder("diag-copy")
        val store = DiagnosticsStore(directory = dir, nowMs = { clock }, environment = ::testEnv)
        repeat(30) { index ->
            clock += 1_000L
            store.record("runtime", "phase_changed", mapOf("runtimePhase" to "syncing", "generation" to index.toString()))
        }
        store.flush()

        val full = store.copyableText(3600, maxClipboardBytes = 50_000)
        assertFalse(full.truncated)
        assertEquals(30, full.includedRecords)
        assertEquals(30, full.totalRecords)

        val budget = 1_400
        val truncated = store.copyableText(3600, maxClipboardBytes = budget)
        assertTrue(truncated.truncated)
        assertEquals(30, truncated.totalRecords)
        assertTrue(truncated.includedRecords in 1 until 30)
        val byteSize = truncated.text.toByteArray(StandardCharsets.UTF_8).size
        assertTrue("Expected UTF-8 bytes ($byteSize) <= budget ($budget)", byteSize <= budget)
        assertTrue(truncated.text.contains("Clipboard truncated"))
        // Newest record (generation=29) must be preserved, oldest (generation=0) dropped.
        assertTrue(truncated.text.contains("\"generation\":\"29\""))
        assertFalse(truncated.text.contains("\"generation\":\"0\""))
    }

    @Test
    fun exportFileWritesDiagnosticsTxtAndPrunesStaleExports() {
        val now = 1_700_000_000_000L
        val dir = tempFolder.newFolder("diag-export-store")
        val exportRoot = tempFolder.newFolder("diag-export-cache")
        val staleFolder = File(exportRoot, "old-export").apply {
            mkdirs()
            File(this, "diagnostics.txt").writeText("old")
            setLastModified(now - 48L * 3_600_000L)
        }
        val store = DiagnosticsStore(directory = dir, nowMs = { now }, environment = ::testEnv)
        store.recordSync("app", "launch", mapOf("build" to "42"))

        val exported = store.exportFile(exportRoot, 3600)
        assertEquals("diagnostics.txt", exported.name)
        assertTrue(exported.isFile)
        assertTrue(exported.readText().contains("\"event\":\"launch\""))
        assertFalse("Expected export older than 24h to be pruned", staleFolder.exists())
    }

    @Test
    fun crashCaptureOmitsExceptionMessageAndPersistsSanitizedStackSynchronously() {
        val dir = tempFolder.newFolder("diag-crash")
        val store = DiagnosticsStore(directory = dir, nowMs = { 1_700_000_000_000L }, environment = ::testEnv)
        val root = IllegalStateException("Bearer super-secret-token https://private.example/secret-chat")
        val wrapper = RuntimeException("User prompt: secret text", root)

        val fields = DiagnosticsCrashCapture.crashFields("DefaultDispatcher-worker-3", wrapper)
        assertEquals("java.lang.RuntimeException", fields["exceptionClass"])
        assertEquals("java.lang.IllegalStateException", fields["causeClass"])
        assertEquals("coroutine_worker", fields["threadKind"])
        assertTrue(fields["stack"].orEmpty().contains("DiagnosticsStoreTest.crashCaptureOmitsExceptionMessageAndPersistsSanitizedStackSynchronously"))

        store.recordSync("app", "uncaught_exception", fields)
        val exported = store.exportText(3600)
        assertTrue(exported.contains("\"event\":\"uncaught_exception\""))
        assertTrue(exported.contains("\"exceptionClass\":\"java.lang.RuntimeException\""))
        assertTrue(exported.contains("\"causeClass\":\"java.lang.IllegalStateException\""))
        assertFalse(exported.contains("super-secret-token"))
        assertFalse(exported.contains("private.example"))
        assertFalse(exported.contains("secret text"))
    }

    @Test
    fun connectionTraceForwardsAllowlistedRuntimeDiagnosticsIntoStore() {
        val dir = tempFolder.newFolder("diag-trace")
        val store = DiagnosticsStore(directory = dir, nowMs = { 1_700_000_000_000L }, environment = ::testEnv)
        Diagnostics.installForTest(store)

        ConnectionTrace.diagnostic(
            stage = "repo_room_error",
            stream = "machine-raw-id-42",
            code = "quota_exceeded",
            extraFields = mapOf(
                "failureKind" to "local_crdt",
                "errorSource" to "crdt",
                "errorStage" to "crdt_apply",
                "errorOp" to "join",
                "retryable" to "false",
                "errorName" to "RuntimeError",
                "errorDetail" to "join first sync failed: memory access out of bounds",
            ),
        )
        ConnectionTrace.diagnostic(stage = "repo_room_error", stream = "meta", code = "Bearer secret")
        ConnectionTrace.diagnostic(stage = "arbitrary_unlisted", stream = "meta", code = "ok")
        ConnectionTrace.mark("grant_failed", 1500)
        store.flush()

        val exported = store.exportText(3600)
        assertEquals(3, store.count(3600))
        assertTrue(exported.contains("\"diagnosticStage\":\"repo_room_error\""))
        assertTrue(exported.contains("\"streamKind\":\"machine\""))
        assertTrue(exported.contains("\"syncCode\":\"quota_exceeded\""))
        assertTrue(exported.contains("\"failureKind\":\"local_crdt\""))
        assertTrue(exported.contains("\"errorSource\":\"crdt\""))
        assertTrue(exported.contains("\"errorStage\":\"crdt_apply\""))
        assertTrue(exported.contains("\"errorOp\":\"join\""))
        assertTrue(exported.contains("\"retryable\":\"false\""))
        assertTrue(exported.contains("\"errorName\":\"RuntimeError\""))
        assertTrue(exported.contains("\"errorDetail\":\"join first sync failed: memory access out of bounds\""))
        assertTrue(exported.contains("\"diagnosticStage\":\"grant_failed\""))
        assertTrue(exported.contains("\"elapsedMs\":\"1500\""))
        assertFalse(exported.contains("machine-raw-id-42"))
        assertFalse(exported.contains("Bearer secret"))
        assertFalse(exported.contains("arbitrary_unlisted"))
    }

    @Test
    fun errorDetailAllowlistKeepsSafeDescriptionsAndDropsSecretsUrlsAndPaths() {
        val dir = tempFolder.newFolder("diag-error-detail")
        val store = DiagnosticsStore(directory = dir, nowMs = { 1_700_000_000_000L }, environment = ::testEnv)

        store.record(
            category = "session-sync",
            event = "read_retry",
            fields = mapOf(
                "syncCode" to "internal_error",
                "failureKind" to "local_crdt",
                "errorSource" to "snapshot_codec",
                "errorStage" to "snapshot_decompress",
                "errorOp" to "bootstrap",
                "originalCode" to "bad_request",
                "httpStatus" to "502",
                "retryable" to "false",
                "errorName" to "RangeError",
                "errorDetail" to "fzstd_decompress: Array buffer allocation failed (in=18432100B)",
            ),
        )
        for (unsafe in listOf(
            "Bearer secret-jwt",
            "https://streams.lody.ai/ds/lody/ws:meta",
            "user@example.com failed",
            "eyJhbGciOiJIUzI1NiJ9.payload.sig",
            "session 123e4567-e89b-12d3-a456-426614174000 failed",
            "open /data/user/0/secret.db failed",
            "token=supersecret",
            "line1\nline2",
            "a".repeat(201),
        )) {
            store.record(
                category = "session-sync",
                event = "read_retry",
                fields = mapOf(
                    "syncCode" to "internal_error",
                    "errorDetail" to unsafe,
                ),
            )
        }
        store.flush()

        val exported = store.exportText(3600)
        val lines = exported.lineSequence().filter { it.startsWith("{") }.toList()
        assertEquals(10, lines.size)
        assertTrue(lines[0].contains("\"errorSource\":\"snapshot_codec\""))
        assertTrue(lines[0].contains("\"errorStage\":\"snapshot_decompress\""))
        assertTrue(lines[0].contains("\"errorName\":\"RangeError\""))
        assertTrue(lines[0].contains("\"errorDetail\":\"fzstd_decompress: Array buffer allocation failed (in=18432100B)\""))
        for (line in lines.drop(1)) {
            assertFalse("Expected unsafe errorDetail to be dropped: $line", line.contains("errorDetail"))
        }
        assertFalse(exported.contains("secret-jwt"))
        assertFalse(exported.contains("streams.lody.ai"))
        assertFalse(exported.contains("user@example.com"))
        assertFalse(exported.contains("/data/user/0"))
    }

    @Test
    fun allEightLocalesDefineMatchingDiagnosticsStringsAndPlurals() {
        val resRoot = File("src/main/res")
        val locales = listOf(
            "values",
            "values-b+zh+Hans",
            "values-b+zh+Hant",
            "values-ja",
            "values-ko",
            "values-es",
            "values-fr",
            "values-ru",
        )
        fun parseDiagnosticsKeys(file: File): Pair<Set<String>, Set<String>> {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val strings = mutableSetOf<String>()
            val plurals = mutableSetOf<String>()
            val stringNodes = doc.getElementsByTagName("string")
            for (i in 0 until stringNodes.length) {
                val name = stringNodes.item(i).attributes?.getNamedItem("name")?.nodeValue ?: continue
                if (name.startsWith("diagnostics_")) strings.add(name)
            }
            val pluralNodes = doc.getElementsByTagName("plurals")
            for (i in 0 until pluralNodes.length) {
                val name = pluralNodes.item(i).attributes?.getNamedItem("name")?.nodeValue ?: continue
                if (name.startsWith("diagnostics_")) plurals.add(name)
            }
            return strings to plurals
        }

        val (baseStrings, basePlurals) = parseDiagnosticsKeys(File(resRoot, "values/strings.xml"))
        assertTrue("Expected diagnostics strings in base values/strings.xml", baseStrings.size >= 25)
        assertEquals(setOf("diagnostics_events"), basePlurals)
        for (locale in locales.drop(1)) {
            val (locStrings, locPlurals) = parseDiagnosticsKeys(File(resRoot, "$locale/strings.xml"))
            assertEquals("String key mismatch in $locale/strings.xml", baseStrings, locStrings)
            assertEquals("Plural key mismatch in $locale/strings.xml", basePlurals, locPlurals)
        }
    }
}
