package app.lody.android.runtime

import app.lody.android.runtime.rust.decodeRustRuntimeResult
import app.lody.android.runtime.rust.encodeRustRuntimeCommand
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeCollabBridgeTest {
    @Test
    fun protocolDecodesPagedAndLegacyDirectoryListings() {
        val paged = RuntimeProtocol.directory(
            JSONObject()
                .put(
                    "entries",
                    JSONArray()
                        .put(JSONObject().put("name", "b.kt").put("type", "file"))
                        .put(JSONObject().put("name", "sub").put("type", "directory")),
                )
                .put("truncated", false)
                .put("nextCursor", "cursor-1")
                .put("coverage", "partial"),
        )
        assertEquals(listOf(DirectoryEntry("sub", true), DirectoryEntry("b.kt", false)), paged.entries)
        assertEquals("cursor-1", paged.nextCursor)
        assertEquals(CodeCollabCoverage.Partial, paged.coverage)
        assertTrue(paged.hasMore)
        assertFalse(paged.isLimited)

        val legacy = RuntimeProtocol.directory(
            JSONObject()
                .put("entries", JSONArray().put(JSONObject().put("name", "a.kt").put("type", "file")))
                .put("truncated", true),
        )
        assertNull(legacy.nextCursor)
        assertNull(legacy.coverage)
        assertTrue(legacy.truncated)
        assertTrue(legacy.isLimited)
        assertFalse(legacy.hasMore)
    }

    @Test
    fun protocolDecodesPagedWorkspaceChangesAndDiff() {
        val changes = RuntimeProtocol.workspaceChanges(
            JSONObject()
                .put("status", "ok")
                .put("files", JSONArray().put(JSONObject().put("path", "src/A.kt").put("add", 4).put("del", 1)))
                .put("nextCursor", "wc-2")
                .put("coverage", "limited")
                .put("truncated", true),
        ) as WorkspaceChanges.Ready
        assertEquals(1, changes.files.size)
        assertEquals("wc-2", changes.nextCursor)
        assertEquals(CodeCollabCoverage.Limited, changes.coverage)
        assertTrue(changes.hasMore)
        assertTrue(changes.isLimited)

        val diff = RuntimeProtocol.diff(
            JSONObject()
                .put("status", "ok")
                .put("path", "src/A.kt")
                .put("base", "current")
                .put("old", JSONObject().put("kind", "text").put("text", "old\n"))
                .put("new", JSONObject().put("kind", "text").put("text", "new\n"))
                .put("nextCursor", "diff-2")
                .put("coverage", "partial"),
        )
        assertEquals("old\n", diff.oldText)
        assertEquals("new\n", diff.newText)
        assertEquals("diff-2", diff.nextCursor)
        assertEquals(CodeCollabCoverage.Partial, diff.coverage)
        assertTrue(diff.hasMore)
    }

    @Test
    fun webViewArgsPreserveLegacyShapesAndClampPagingOptions() {
        assertEquals(2, listDirArgs("s", "src").length())
        val pagedDir = listDirArgs("s", "src", cursor = "c1", limit = 999)
        assertEquals(3, pagedDir.length())
        assertEquals("c1", pagedDir.getJSONObject(2).getString("cursor"))
        assertEquals(CodeCollabPaging.MAX_LIMIT, pagedDir.getJSONObject(2).getInt("limit"))

        val branchPaged = workspaceChangesArgs("s", DiffScope.Branch, cursor = null, limit = 64)
        assertEquals(2, branchPaged.length())
        assertEquals(64, branchPaged.getJSONObject(1).getInt("limit"))
        assertFalse(branchPaged.getJSONObject(1).has("cursor"))

        val uncommittedPaged = workspaceChangesArgs("s", DiffScope.Uncommitted, cursor = "u1", limit = 0)
        assertEquals(3, uncommittedPaged.length())
        assertEquals("uncommitted", uncommittedPaged.getString(1))
        assertEquals("u1", uncommittedPaged.getJSONObject(2).getString("cursor"))
        assertEquals(1, uncommittedPaged.getJSONObject(2).getInt("limit"))

        val diffPaged = fileDiffArgs("s", "a.kt", DiffScope.Uncommitted, cursor = "d1")
        assertEquals(4, diffPaged.length())
        assertEquals("uncommitted", diffPaged.getString(2))
        assertEquals("d1", diffPaged.getJSONObject(3).getString("cursor"))

        assertEquals(3, turnDiffArgs("s", "e1", "a.kt").length())
        val turnPaged = turnDiffArgs("s", "e1", "a.kt", cursor = "t1")
        assertEquals(4, turnPaged.length())
        assertEquals("t1", turnPaged.getJSONObject(3).getString("cursor"))
    }

    @Test
    fun rustRuntimeEncodesAndDecodesCodeCollabCommands() {
        val scope = RuntimeScope(accountId = "user-1", workspaceId = "ws-1")

        val listRaw = encodeRustRuntimeCommand(scope, RuntimeCommand.ListDir("s1", "src", cursor = "c1", limit = 200))
        val listEnv = JSONObject(listRaw)
        assertEquals(1, listEnv.getInt("schemaVersion"))
        val listCmd = listEnv.getJSONObject("command")
        assertEquals("extended", listCmd.getString("domain"))
        assertEquals("runtime", listCmd.getString("namespace"))
        assertEquals(1, listCmd.getInt("schema_version"))
        assertEquals("listDir", listCmd.getString("action"))
        assertFalse(listCmd.has("workspace_id"))
        val listPayload = listCmd.getJSONObject("payload")
        assertEquals("ws-1", listPayload.getString("workspaceId"))
        assertEquals("user-1", listPayload.getString("userId"))
        assertEquals("s1", listPayload.getString("sessionId"))
        assertEquals("src", listPayload.getString("relativePath"))
        assertEquals("c1", listPayload.getString("cursor"))
        assertEquals(128, listPayload.getInt("limit"))

        val dirResult = decodeRustRuntimeResult(
            RuntimeCommand.ListDir("s1", "src"),
            JSONObject()
                .put("schemaVersion", 1)
                .put(
                    "reply",
                    JSONObject()
                        .put("kind", "json")
                        .put("schema_version", 1)
                        .put(
                            "data",
                            JSONObject()
                                .put("entries", JSONArray().put(JSONObject().put("name", "Main.kt").put("type", "file")))
                                .put("truncated", true)
                                .put("nextCursor", "c2")
                                .put("coverage", "partial"),
                        ),
                ).toString(),
        ) as RuntimeResult.Directory
        assertEquals("c2", dirResult.value.nextCursor)
        assertEquals(CodeCollabCoverage.Partial, dirResult.value.coverage)
        assertFalse(dirResult.value.isLimited)

        val changesRaw = encodeRustRuntimeCommand(scope, RuntimeCommand.WorkspaceChanges("s1", DiffScope.Uncommitted, cursor = "w1", limit = 64))
        val changesCmd = JSONObject(changesRaw).getJSONObject("command")
        assertEquals("extended", changesCmd.getString("domain"))
        assertEquals("runtime", changesCmd.getString("namespace"))
        assertEquals(1, changesCmd.getInt("schema_version"))
        assertEquals("workspaceChanges", changesCmd.getString("action"))
        assertFalse(changesCmd.has("workspace_id"))
        val changesPayload = changesCmd.getJSONObject("payload")
        assertEquals("ws-1", changesPayload.getString("workspaceId"))
        assertEquals("s1", changesPayload.getString("sessionId"))
        assertEquals("uncommitted", changesPayload.getString("scope"))
        assertEquals("w1", changesPayload.getString("cursor"))
        assertEquals(64, changesPayload.getInt("limit"))

        val changesResult = decodeRustRuntimeResult(
            RuntimeCommand.WorkspaceChanges("s1", DiffScope.Uncommitted),
            JSONObject()
                .put("schemaVersion", 1)
                .put(
                    "reply",
                    JSONObject()
                        .put("kind", "json")
                        .put("schema_version", 1)
                        .put(
                            "data",
                            JSONObject()
                                .put("status", "ok")
                                .put("base", "HEAD")
                                .put("files", JSONArray().put(JSONObject().put("path", "A.kt").put("add", 1).put("del", 0).put("kind", "modified")))
                                .put("nextCursor", "w2")
                                .put("coverage", "partial"),
                        ),
                ).toString(),
        ) as RuntimeResult.WorkspaceChanges
        val ready = changesResult.value as WorkspaceChanges.Ready
        assertEquals("w2", ready.nextCursor)
        assertEquals(1, ready.files.size)

        val fileDiffRaw = encodeRustRuntimeCommand(scope, RuntimeCommand.FileDiff("s1", "A.kt", DiffScope.Branch, cursor = "d1"))
        val fileDiffCmd = JSONObject(fileDiffRaw).getJSONObject("command")
        assertEquals("extended", fileDiffCmd.getString("domain"))
        assertEquals("runtime", fileDiffCmd.getString("namespace"))
        assertEquals(1, fileDiffCmd.getInt("schema_version"))
        assertEquals("fileDiff", fileDiffCmd.getString("action"))
        val fileDiffPayload = fileDiffCmd.getJSONObject("payload")
        assertEquals("ws-1", fileDiffPayload.getString("workspaceId"))
        assertEquals("s1", fileDiffPayload.getString("sessionId"))
        assertEquals("A.kt", fileDiffPayload.getString("path"))
        assertFalse(fileDiffPayload.has("scope"))
        assertEquals("d1", fileDiffPayload.getString("cursor"))

        val turnDiffRaw = encodeRustRuntimeCommand(scope, RuntimeCommand.TurnDiff("s1", "e1", "A.kt", cursor = "t1"))
        val turnDiffCmd = JSONObject(turnDiffRaw).getJSONObject("command")
        assertEquals("turnDiff", turnDiffCmd.getString("action"))
        assertEquals("ws-1", turnDiffCmd.getJSONObject("payload").getString("workspaceId"))
        assertEquals("e1", turnDiffCmd.getJSONObject("payload").getString("entryId"))
        assertEquals("t1", turnDiffCmd.getJSONObject("payload").getString("cursor"))

        val diffResult = decodeRustRuntimeResult(
            RuntimeCommand.TurnDiff("s1", "e1", "A.kt", cursor = "d1"),
            JSONObject()
                .put("schemaVersion", 1)
                .put(
                    "reply",
                    JSONObject()
                        .put("kind", "json")
                        .put("schema_version", 1)
                        .put(
                            "data",
                            JSONObject()
                                .put("status", "ok")
                                .put("base", "turn")
                                .put("path", "A.kt")
                                .put("old", JSONObject().put("kind", "text").put("text", "a"))
                                .put("new", JSONObject().put("kind", "text").put("text", "b"))
                                .put("nextCursor", "d2")
                                .put("coverage", "partial"),
                        ),
                ).toString(),
        ) as RuntimeResult.Diff
        assertEquals("d2", diffResult.value.nextCursor)
        assertEquals("a", diffResult.value.oldText)
        assertEquals("turn", diffResult.value.base)

        val readFileRaw = encodeRustRuntimeCommand(scope, RuntimeCommand.ReadFile("s1", "A.kt"))
        val readFileCmd = JSONObject(readFileRaw).getJSONObject("command")
        assertEquals("extended", readFileCmd.getString("domain"))
        assertEquals("runtime", readFileCmd.getString("namespace"))
        assertEquals(1, readFileCmd.getInt("schema_version"))
        assertEquals("readFile", readFileCmd.getString("action"))
        assertEquals("ws-1", readFileCmd.getJSONObject("payload").getString("workspaceId"))
        assertEquals("A.kt", readFileCmd.getJSONObject("payload").getString("path"))

        val readFileResult = decodeRustRuntimeResult(
            RuntimeCommand.ReadFile("s1", "A.kt"),
            JSONObject()
                .put("schemaVersion", 1)
                .put(
                    "reply",
                    JSONObject()
                        .put("kind", "json")
                        .put("schema_version", 1)
                        .put(
                            "data",
                            JSONObject()
                                .put("status", "ok")
                                .put("path", "A.kt")
                                .put("kind", "text")
                                .put("text", "hello")
                                .put("bytes", 5),
                        ),
                ).toString(),
        ) as RuntimeResult.File
        assertEquals(FileContent.Text("A.kt", "hello", 5L), readFileResult.value)

        val readChunkRaw = encodeRustRuntimeCommand(scope, RuntimeCommand.ReadFileChunk("s1", "A.kt", offset = 65536L, revision = "rev-1"))
        val readChunkCmd = JSONObject(readChunkRaw).getJSONObject("command")
        assertEquals("extended", readChunkCmd.getString("domain"))
        assertEquals("runtime", readChunkCmd.getString("namespace"))
        assertEquals(1, readChunkCmd.getInt("schema_version"))
        assertEquals("readFileChunk", readChunkCmd.getString("action"))
        assertEquals("ws-1", readChunkCmd.getJSONObject("payload").getString("workspaceId"))
        assertEquals(65536L, readChunkCmd.getJSONObject("payload").getLong("offset"))
        assertEquals("rev-1", readChunkCmd.getJSONObject("payload").getString("revision"))

        val readChunkResult = decodeRustRuntimeResult(
            RuntimeCommand.ReadFileChunk("s1", "A.kt", offset = 0L),
            JSONObject()
                .put("schemaVersion", 1)
                .put(
                    "reply",
                    JSONObject()
                        .put("kind", "json")
                        .put("schema_version", 1)
                        .put(
                            "data",
                            JSONObject()
                                .put("status", "ok")
                                .put("path", "A.kt")
                                .put("revision", "rev-1")
                                .put("sizeBytes", 5L)
                                .put("offset", 0L)
                                .put("data", "aGVsbG8="),
                        ),
                ).toString(),
        ) as RuntimeResult.FileChunkResult
        assertEquals(FileChunk.Ok("A.kt", "rev-1", 5L, 0L, "aGVsbG8="), readChunkResult.value)

        val exportPath = System.getenv("EXPORT_CODE_COLLAB_REQUESTS")
        if (!exportPath.isNullOrBlank()) {
            val outFile = java.io.File(exportPath)
            outFile.parentFile?.mkdirs()
            val samples = JSONObject()
                .put("listDir", JSONObject(listRaw))
                .put("workspaceChanges", JSONObject(changesRaw))
                .put("fileDiff", JSONObject(fileDiffRaw))
                .put("turnDiff", JSONObject(turnDiffRaw))
                .put("readFile", JSONObject(readFileRaw))
                .put("readFileChunk", JSONObject(readChunkRaw))
            outFile.writeText(samples.toString(2) + "\n", Charsets.UTF_8)
        }
    }
}
