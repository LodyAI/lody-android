package app.lody.android.cloud

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class MobileTelemetryTest {
    private class InMemoryDayStore : MobileTelemetryDayStore {
        private val days = mutableMapOf<String, String>()
        override fun lastRecordedDay(accountId: String): String? = days[accountId]
        override fun setLastRecordedDay(accountId: String, day: String?) {
            if (day == null) days.remove(accountId) else days[accountId] = day
        }
        override fun clearAll() = days.clear()
    }

    private val config = MobileTelemetryConfig(
        apiKey = "phc_test_android",
        host = "https://us.i.posthog.com/",
        appVersion = "0.1.0",
        osVersion = "15",
    )

    @Test
    fun sendsMinimalActiveEventOncePerUtcDayAndRollsOver() = runTest {
        val store = InMemoryDayStore()
        val sent = mutableListOf<Pair<String, String>>()
        var now = Instant.parse("2026-12-05T10:00:00Z").toEpochMilli()
        val coordinator = MobileTelemetryCoordinator(
            config = config,
            dayStore = store,
            nowMs = { now },
            fetchPreference = { true },
            sendEvent = { url, body -> sent += url to body; true },
        )

        coordinator.recordActiveIfAllowed("user_opaque_42")
        coordinator.recordActiveIfAllowed("user_opaque_42")
        assertEquals(1, sent.size)

        val (url, rawBody) = sent.first()
        assertEquals("https://us.i.posthog.com/capture/", url)
        val body = JSONObject(rawBody)
        assertEquals("phc_test_android", body.getString("api_key"))
        assertEquals("app/active", body.getString("event"))
        assertEquals("user_opaque_42", body.getString("distinct_id"))
        val props = body.getJSONObject("properties")
        assertEquals("user_opaque_42", props.getString("user_id"))
        assertEquals("mobile", props.getString("platform"))
        assertEquals("android", props.getString("native_platform"))
        assertEquals("Android", props.getString("\$lib"))
        assertEquals("0.1.0", props.getString("\$lib_version"))
        assertEquals("Android", props.getString("\$os"))
        assertEquals("15", props.getString("\$os_version"))
        assertFalse(props.getBoolean("\$process_person_profile"))
        assertFalse(props.has("workspace_id"))
        assertFalse(props.has("session_id"))

        now = Instant.parse("2026-12-06T00:01:00Z").toEpochMilli()
        coordinator.recordActiveIfAllowed("user_opaque_42")
        assertEquals(2, sent.size)
    }

    @Test
    fun honorsOptOutAndFailsClosedOnPreferenceError() = runTest {
        val store = InMemoryDayStore()
        val sent = mutableListOf<Pair<String, String>>()
        val optedOut = MobileTelemetryCoordinator(
            config = config,
            dayStore = store,
            fetchPreference = { false },
            sendEvent = { url, body -> sent += url to body; true },
        )
        optedOut.recordActiveIfAllowed("user_1")
        assertTrue(sent.isEmpty())
        assertNull(store.lastRecordedDay("user_1"))

        val failing = MobileTelemetryCoordinator(
            config = config,
            dayStore = store,
            fetchPreference = { throw IllegalStateException("offline") },
            sendEvent = { url, body -> sent += url to body; true },
        )
        failing.recordActiveIfAllowed("user_1")
        assertTrue(sent.isEmpty())
    }

    @Test
    fun appliesPreferenceToggleAndClearsStateOnLogout() = runTest {
        val store = InMemoryDayStore()
        val sent = mutableListOf<Pair<String, String>>()
        val now = Instant.parse("2026-12-05T10:00:00Z").toEpochMilli()
        val coordinator = MobileTelemetryCoordinator(
            config = config,
            dayStore = store,
            nowMs = { now },
            fetchPreference = { true },
            sendEvent = { url, body -> sent += url to body; true },
        )

        coordinator.recordActiveIfAllowed("user_1")
        assertEquals(1, sent.size)
        assertEquals("2026-12-05", store.lastRecordedDay("user_1"))

        coordinator.applyPreference("user_1", false)
        assertNull(store.lastRecordedDay("user_1"))
        coordinator.recordActiveIfAllowed("user_1")
        assertEquals(1, sent.size)

        coordinator.applyPreference("user_1", true)
        coordinator.recordActiveIfAllowed("user_1")
        assertEquals(2, sent.size)

        coordinator.clear()
        assertNull(store.lastRecordedDay("user_1"))
    }

    @Test
    fun staysInertWhenUnconfiguredOrInvalidAccountId() = runTest {
        val store = InMemoryDayStore()
        val sent = mutableListOf<Pair<String, String>>()
        val unconfigured = MobileTelemetryCoordinator(
            config = MobileTelemetryConfig("", "", "0.1.0", "15"),
            dayStore = store,
            fetchPreference = { true },
            sendEvent = { url, body -> sent += url to body; true },
        )
        unconfigured.recordActiveIfAllowed("user_1")
        assertTrue(sent.isEmpty())

        val configured = MobileTelemetryCoordinator(
            config = config,
            dayStore = store,
            fetchPreference = { true },
            sendEvent = { url, body -> sent += url to body; true },
        )
        configured.recordActiveIfAllowed("local:synthetic")
        configured.recordActiveIfAllowed("user@example.com")
        assertTrue(sent.isEmpty())
    }

    private class CrashDevice {
        var owner: String? = null
        var batch: String? = null
        var verified: String? = "alice"
        val delivered = mutableListOf<String>()
        var active: Boolean? = null

        fun launch(): CrashReports {
            val previous = owner
            owner = null
            return CrashReports(
                previousOwner = previous,
                verifiedAccount = { verified },
                storeOwner = { owner = it },
                send = { delivered += checkNotNull(batch); batch = null },
                discard = { batch = null },
                context = { active = it },
            )
        }

        fun crash() {
            launch().apply {
                onPending(false)
                onPreference("alice", true)
            }
            batch = "native crash"
        }
    }

    @Test
    fun releasesPreviousCrashOnlyAfterFreshConsentEvenWhenDailyEventWasAlreadySent() = runTest {
        val device = CrashDevice()
        device.crash()
        val reports = device.launch()
        reports.onPending(true)
        val store = InMemoryDayStore()
        store.setLastRecordedDay("alice", "1970-01-01")
        var offline = true
        val coordinator = MobileTelemetryCoordinator(
            config, store, nowMs = { 1L }, crashReports = reports,
            fetchPreference = { if (offline) error("offline") else true },
            sendEvent = { _, _ -> throw AssertionError("duplicate daily event") },
        )
        coordinator.recordActiveIfAllowed("alice")
        assertEquals("native crash", device.batch)
        assertTrue(device.delivered.isEmpty())
        offline = false
        coordinator.recordActiveIfAllowed("alice")
        coordinator.recordActiveIfAllowed("alice")
        assertEquals(listOf("native crash"), device.delivered)
        assertNull(device.batch)
        assertTrue(device.owner != null && device.owner != "alice")
        reports.onForeground(true)
        assertEquals(true, device.active)
        coordinator.applyPreference("alice", false)
        reports.onForeground(false)
        assertEquals(true, device.active)
        assertNull(device.owner)
    }

    @Test
    fun lateFirebaseResultCannotReleaseReportsAfterLogoutOptOutOrSwitch() = runTest {
        for (action in listOf("logout", "disable", "switch", "teardown")) {
            val device = CrashDevice()
            device.crash()
            val reports = device.launch()
            val coordinator = MobileTelemetryCoordinator(
                config.copy(apiKey = ""), InMemoryDayStore(), crashReports = reports,
                fetchPreference = { true }, sendEvent = { _, _ -> false },
            )
            coordinator.recordActiveIfAllowed("alice")
            when (action) {
                "teardown" -> device.verified = null
                "logout" -> coordinator.clear()
                "disable" -> coordinator.applyPreference("alice", false)
                "switch" -> coordinator.recordActiveIfAllowed("bob")
            }
            reports.onPending(true)
            coordinator.applyPreference("alice", true)
            assertTrue(device.delivered.isEmpty())
            assertNull(device.batch)
            assertNull(device.owner)
        }
    }

    @Test
    fun latePermissionCannotReviveOldBatchAndUnverifiedLaunchCannotTransferOwnership() = runTest {
        val device = CrashDevice()
        device.crash()
        val reports = device.launch()
        reports.onPending(true)
        val started = CompletableDeferred<Unit>()
        val allowed = CompletableDeferred<Boolean>()
        val coordinator = MobileTelemetryCoordinator(
            config, InMemoryDayStore(), crashReports = reports,
            fetchPreference = { started.complete(Unit); allowed.await() },
            sendEvent = { _, _ -> false },
        )
        val request = launch { coordinator.recordActiveIfAllowed("alice") }
        started.await()
        coordinator.clear()
        allowed.complete(true)
        request.join()
        assertNull(device.owner)
        assertNull(device.batch)
        device.batch = "unknown crash"
        device.launch().apply {
            onPreference("bob", true)
            onPending(true)
        }
        assertTrue(device.delivered.isEmpty())
        assertNull(device.batch)
        assertNull(device.owner)
    }
}
