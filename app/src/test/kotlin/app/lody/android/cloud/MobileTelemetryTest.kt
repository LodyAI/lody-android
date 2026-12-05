package app.lody.android.cloud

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
}
