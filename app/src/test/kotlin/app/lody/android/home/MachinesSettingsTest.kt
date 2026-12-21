package app.lody.android.home

import app.lody.android.runtime.MachineRuntimeAgent
import app.lody.android.runtime.MachineRuntimeItem
import app.lody.android.runtime.MachineRuntimeProject
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MachinesSettingsTest {
    private fun item(id: String, name: String, owner: String, online: Boolean, os: String = "darwin", hostType: String = "personal") =
        MachineRuntimeItem(id, name, os, "0.120.0", owner, hostType, online)

    private fun snapshot(
        machines: List<MachineRuntimeItem>,
        visibility: List<MachineVisibilityRecord> = emptyList(),
        encrypted: Boolean = false,
        admin: Boolean = false,
        multiMember: Boolean = true,
        visibilityLoaded: Boolean = true,
        presence: String = "live",
    ) = MachinesSnapshot(
        userId = "u1",
        workspaceId = "ws1",
        encrypted = encrypted,
        presenceState = presence,
        machines = machines,
        overlay = MachineOverlay(
            visibility = visibility,
            memberNames = mapOf("u1" to "Me", "u2" to "Alice"),
            isWorkspaceAdmin = admin,
            isMultiMember = multiMember,
            visibilityLoaded = visibilityLoaded,
        ),
    )

    private fun resolveOne(s: MachinesSnapshot, id: String) = MachinesProjection.resolve(s).single { it.id == id }

    @Test
    fun cloudMachinesAreProjectedWithMetadataAndNoPersonalControls() {
        val base = snapshot(
            listOf(
                item("m-own", "Studio Mac", "u1", true),
                item("m-svc", "Workspace Cloud", "svc_ws_ws1", true, os = "linux"),
                item("m-host", "Cloud Runner", "u1", false, os = "linux", hostType = "cloud"),
                item("m-other-svc", "Other Cloud", "svc_ws_other", false),
            ),
            visibility = listOf(
                MachineVisibilityRecord("m-svc", "svc_ws_ws1", true, 1.0),
                MachineVisibilityRecord("m-vis", "svc_ws_ws1", true, 1.0),
            ),
        ).let { it.copy(machines = it.machines + item("m-vis", "Hidden By Visibility", "", false)) }

        val cloudInfo = mapOf(
            "m-svc" to app.lody.android.cloud.CloudMachineDisplayInfo(
                machineId = "m-svc",
                displayName = "Workspace Cloud",
                shape = app.lody.android.cloud.CloudMachineShape.M_8,
                region = "us-east",
                lifecycleState = app.lody.android.cloud.CloudMachineLifecycleState.READY,
                powerState = app.lody.android.cloud.CloudMachinePowerState.ASLEEP,
                displayState = app.lody.android.cloud.CloudMachineDisplayState.ASLEEP,
                provisionStage = null,
                lastError = null,
            ),
            "m-prov" to app.lody.android.cloud.CloudMachineDisplayInfo(
                machineId = "m-prov",
                displayName = "Provisioning Cloud",
                shape = app.lody.android.cloud.CloudMachineShape.M_4,
                region = "iad",
                lifecycleState = app.lody.android.cloud.CloudMachineLifecycleState.PROVISIONING,
                powerState = app.lody.android.cloud.CloudMachinePowerState.UNKNOWN,
                displayState = app.lody.android.cloud.CloudMachineDisplayState.PROVISIONING,
                provisionStage = app.lody.android.cloud.CloudMachineProvisionStage.BOOTING_DAEMON,
                lastError = null,
            ),
            "m-err" to app.lody.android.cloud.CloudMachineDisplayInfo(
                machineId = "m-err",
                displayName = "Errored Cloud",
                shape = app.lody.android.cloud.CloudMachineShape.B_16,
                region = "sjc",
                lifecycleState = app.lody.android.cloud.CloudMachineLifecycleState.ERROR,
                powerState = app.lody.android.cloud.CloudMachinePowerState.UNKNOWN,
                displayState = app.lody.android.cloud.CloudMachineDisplayState.ERROR,
                provisionStage = null,
                lastError = "Provision failed",
            ),
        )

        val resolved = MachinesProjection.resolve(base, cloudInfoById = cloudInfo)
        val byId = resolved.associateBy { it.id }

        assertEquals(
            setOf("m-own", "m-svc", "m-host", "m-other-svc", "m-vis", "m-prov", "m-err"),
            byId.keys,
        )
        assertFalse(byId.getValue("m-own").isCloud)

        for (cloudId in listOf("m-svc", "m-host", "m-other-svc", "m-vis", "m-prov", "m-err")) {
            val machine = byId.getValue(cloudId)
            val perms = MachinePermissions.resolve(machine, base, live = true)
            assertTrue("$cloudId should be flagged as cloud", machine.isCloud)
            assertFalse("$cloudId should not allow rename", perms.canRename)
            assertFalse("$cloudId should not allow share", perms.canShare)
            assertFalse("$cloudId should not allow ping", perms.canPing)
            assertFalse("$cloudId should not allow revoke", perms.canRevoke)
            assertFalse("$cloudId should not allow remove", perms.canRemove)
        }
        assertEquals(app.lody.android.cloud.CloudMachineShape.M_8, byId.getValue("m-svc").cloud?.shape)
        assertEquals(app.lody.android.cloud.CloudMachineDisplayState.PROVISIONING, byId.getValue("m-prov").cloud?.displayState)
        assertEquals(app.lody.android.cloud.CloudMachineDisplayState.ERROR, byId.getValue("m-err").cloud?.displayState)

        val encryptedSnapshot = base.copy(encrypted = true)
        assertEquals(
            listOf("m-own"),
            MachinesProjection.resolve(encryptedSnapshot, cloudInfoById = cloudInfo).map { it.id },
        )
        assertEquals(
            listOf("m-own"),
            MachinesProjection.resolve(base, cloudInfoById = cloudInfo, allowCloud = false).map { it.id },
        )
        assertTrue(MachinesProjection.isCloud(item("x", "x", "u1", true, hostType = "CLOUD"), "u1"))
        assertFalse(MachinesProjection.isCloud(item("x", "x", "u1", true), "u1"))
    }

    @Test
    fun groupsSplitMineFromTeammatesOnlineFirstThenName() {
        val s = snapshot(
            listOf(
                item("m-b", "beta", "u1", false),
                item("m-a", "Alpha", "u1", false),
                item("m-z", "zulu", "u1", true),
                item("m-t2", "Bob Box", "u3", false),
                item("m-t1", "alice book", "u2", true),
                item("m-t3", "Carol", "u2", true),
                item("m-orphan", "Orphan", "", false),
            ),
        )
        val groups = MachinesProjection.groups(MachinesProjection.resolve(s))
        assertEquals(listOf("m-z", "m-a", "m-b"), groups.mine.map { it.id })
        assertEquals(listOf("m-t1", "m-t3", "m-t2", "m-orphan"), groups.teammates.map { it.id })

        val alice = groups.teammates.first()
        assertEquals("Alice", alice.ownerDisplayName)
        assertNull(groups.teammates.single { it.id == "m-t2" }.ownerDisplayName)
        assertNull(groups.mine.first().ownerDisplayName)
    }

    @Test
    fun searchMatchesNameOwnerAndSystemWithinGroups() {
        val groups = MachinesProjection.groups(
            MachinesProjection.resolve(
                snapshot(listOf(item("m1", "Studio Mac", "u1", true), item("m2", "Build", "u2", true, os = "linux"))),
            ),
        )
        assertEquals(listOf("m2"), MachinesProjection.search(groups, "alice").all.map { it.id })
        assertEquals(listOf("m2"), MachinesProjection.search(groups, "LINUX").all.map { it.id })
        assertEquals(0, MachinesProjection.search(groups, "nothing").count)
        assertEquals(2, MachinesProjection.search(groups, "  ").count)
    }

    @Test
    fun lockOnlyMarksOwnUnsharedMachinesInLoadedPlaintextTeams() {
        val machines = listOf(item("m-priv", "Private", "u1", true), item("m-shared", "Shared", "u1", true), item("m-team", "Team", "u2", true))
        val vis = listOf(
            MachineVisibilityRecord("m-priv", "u1", false, 1.0),
            MachineVisibilityRecord("m-shared", "u1", true, 1.0),
            MachineVisibilityRecord("m-team", "u2", false, 1.0),
        )
        val plain = snapshot(machines, vis)
        assertTrue(resolveOne(plain, "m-priv").isPrivate)
        assertFalse(resolveOne(plain, "m-shared").isPrivate)
        assertFalse(resolveOne(plain, "m-team").isPrivate)

        assertFalse(resolveOne(snapshot(machines, vis, encrypted = true), "m-priv").isPrivate)
        assertFalse(resolveOne(snapshot(machines, vis, multiMember = false), "m-priv").isPrivate)
        assertFalse(resolveOne(snapshot(machines, emptyList(), visibilityLoaded = false), "m-priv").isPrivate)
    }

    @Test
    fun presenceIsUnknownUntilLive() {
        val machines = listOf(item("m1", "A", "u1", true), item("m2", "B", "u1", false))
        val live = MachinesProjection.resolve(snapshot(machines))
        assertEquals(listOf(MachinePresence.ONLINE, MachinePresence.OFFLINE), live.map { it.presence })
        val unknown = MachinesProjection.resolve(snapshot(machines, presence = "unknown"))
        assertTrue(unknown.all { it.presence == MachinePresence.UNKNOWN })
    }

    @Test
    fun permissionsWithoutCloudTiers() {
        val machines = listOf(
            item("own-on", "Own On", "u1", true),
            item("own-off", "Own Off", "u1", false),
            item("team-on", "Team On", "u2", true),
            item("team-off", "Team Off", "u2", false),
        )
        val member = snapshot(machines)
        fun perms(s: MachinesSnapshot, id: String, live: Boolean = true) = MachinePermissions.resolve(resolveOne(s, id), s, live)

        perms(member, "own-on").let {
            assertTrue(it.canRename); assertTrue(it.canShare); assertTrue(it.canPing); assertTrue(it.canRevoke); assertFalse(it.canRemove)
        }
        perms(member, "own-off").let {
            assertTrue(it.canRename); assertFalse(it.canPing); assertTrue(it.canRemove)
        }
        perms(member, "team-on").let {
            assertFalse(it.canRename); assertFalse(it.canShare); assertFalse(it.canPing); assertFalse(it.canRevoke); assertFalse(it.canRemove)
        }
        assertFalse(perms(member, "team-off").canRemove)
        assertTrue(perms(snapshot(machines, admin = true), "team-off").canRemove)
        assertFalse(perms(snapshot(machines, admin = true), "team-on").canRemove)

        // Cached (not live) data offers no writes.
        perms(member, "own-off", live = false).let {
            assertFalse(it.canRename); assertFalse(it.canShare); assertFalse(it.canRevoke); assertFalse(it.canRemove)
        }
        // Unknown presence is neither online nor offline: no ping, no remove.
        perms(snapshot(machines, presence = "unknown"), "own-off").let { assertFalse(it.canPing); assertFalse(it.canRemove) }

        // E2EE: no share toggle and no revoke; rename, ping and remove follow the same rules.
        val e2ee = snapshot(machines, encrypted = true, visibilityLoaded = false)
        perms(e2ee, "own-on").let {
            assertTrue(it.canRename); assertFalse(it.canShare); assertFalse(it.canRevoke); assertTrue(it.canPing)
        }
        assertTrue(perms(e2ee, "own-off").canRemove)

        // A single-member workspace has nobody to share with.
        assertFalse(perms(snapshot(machines, multiMember = false), "own-on").canShare)
    }

    @Test
    fun systemLineAndGlyphKind() {
        val mac = resolveOne(snapshot(listOf(item("m", "Mac", "u1", true))), "m")
        assertEquals("macOS · v0.120.0", mac.systemLine)
        assertEquals(MachineOsKind.MAC, mac.osKind)
        val win = resolveOne(snapshot(listOf(item("w", "Win", "u1", true, os = "win32"))), "w")
        assertEquals(MachineOsKind.WINDOWS, win.osKind)
        val bare = resolveOne(snapshot(listOf(MachineRuntimeItem("b", "", "", "", "u1", "personal", false))), "b")
        assertEquals(MachineOsKind.OTHER, bare.osKind)
        assertEquals("", bare.systemLine)
        assertEquals("b", bare.displayName)
    }

    @Test
    fun snapshotJsonRoundTripsAndToleratesOldRows() {
        val original = snapshot(
            listOf(
                MachineRuntimeItem(
                    "m1", "Studio Mac", "darwin", "0.120.0", "u1", "personal", true,
                    projects = listOf(MachineRuntimeProject("m1:local:p1", "p1", "lody", "/Users/me/lody")),
                    agents = listOf(MachineRuntimeAgent("a1", "Claude Code", "claude", "claude")),
                ),
            ),
            visibility = listOf(MachineVisibilityRecord("m1", "u1", true, 42.0)),
            admin = true,
        )
        val encoded = MachinesSnapshotJson.encode(original)
        assertEquals(MachinesSnapshotJson.VERSION, encoded.getInt("version"))
        assertEquals(original, MachinesSnapshotJson.decode(encoded))

        // A v1 row (no version, no member names, a cloud machine) still decodes and projects with isCloud = true.
        val v1 = JSONObject(encoded.toString()).apply {
            remove("version"); remove("memberNames")
            getJSONArray("machines").put(JSONObject().put("id", "m-cloud").put("name", "Cloud").put("ownerUserId", "svc_ws_ws1").put("hostType", "cloud"))
        }
        val decoded = MachinesSnapshotJson.decode(v1)
        assertNotNull(decoded)
        val v1Resolved = MachinesProjection.resolve(decoded!!)
        assertEquals(listOf("m1", "m-cloud"), v1Resolved.map { it.id })
        assertTrue(v1Resolved.first { it.id == "m-cloud" }.isCloud)

        assertNull(MachinesSnapshotJson.decode(JSONObject(encoded.toString()).put("version", 99)))
        assertNull(MachinesSnapshotJson.decode(JSONObject().put("machines", "nope")))
    }

    @Test
    fun snapshotCachePolicySkipsAndDeletesForEncryptedScopes() = runTest {
        val stored = mutableMapOf<String, JSONObject>()
        val deleted = mutableListOf<String>()
        val fakeCache = object : SettingsSnapshotStore {
            override suspend fun readSettings(scope: RuntimeScope, kind: String) = stored["${scope.accountId}:${scope.workspaceId}:$kind"]
            override suspend fun writeSettings(scope: RuntimeScope, kind: String, value: JSONObject) {
                stored["${scope.accountId}:${scope.workspaceId}:$kind"] = value
            }
            override suspend fun deleteSettings(scope: RuntimeScope, kind: String) {
                val key = "${scope.accountId}:${scope.workspaceId}:$kind"
                stored.remove(key)
                deleted += key
            }
        }
        val scope = RuntimeScope("u1", "ws1")
        val plain = snapshot(listOf(item("m1", "Studio Mac", "u1", true)), encrypted = false)
        val encrypted = plain.copy(encrypted = true)

        // Plaintext scopes round-trip normally.
        MachinesSnapshotCachePolicy.write(fakeCache, scope, plain)
        assertEquals(plain, MachinesSnapshotCachePolicy.read(fakeCache, scope, encrypted = false))

        // Reading or writing an encrypted scope skips disk cache and deletes any stale entry.
        assertNull(MachinesSnapshotCachePolicy.read(fakeCache, scope, encrypted = true))
        assertTrue(stored.isEmpty())
        assertTrue(deleted.contains("u1:ws1:machines"))

        MachinesSnapshotCachePolicy.write(fakeCache, scope, plain)
        assertFalse(stored.isEmpty())
        MachinesSnapshotCachePolicy.write(fakeCache, scope, encrypted)
        assertTrue(stored.isEmpty())
    }
}
