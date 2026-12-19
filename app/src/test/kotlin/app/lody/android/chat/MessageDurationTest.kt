package app.lody.android.chat

import app.lody.android.runtime.RoleSend
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SessionMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageDurationTest {
    @Test fun prefersTimestampAndSubtractsPermissionWait() {
        val message = SessionMessage(
            "t", "assistant", "answer", false,
            timestamp = "2026-01-01T00:00:00Z", startedAt = 1767225605000,
            endedAt = 1767225730000, permissionWaitMs = 2000,
        )
        assertEquals(128L, messageWorkSeconds(message))
    }

    @Test fun unknownAndLiveDurationsAreAbsent() {
        assertNull(messageWorkSeconds(SessionMessage("t", "assistant", "", false)))
        assertNull(messageWorkSeconds(SessionMessage("t", "assistant", "", true, startedAt = 1, endedAt = 20)))
    }

    @Test fun liveDurationRunsFromTheStartAndSkipsPermissionWait() {
        assertEquals(60L, liveWorkSeconds(startedAtMs = 1_000, nowMs = 61_000))
        assertEquals(55L, liveWorkSeconds(startedAtMs = 1_000, permissionWaitMs = 5_000, nowMs = 61_000))
        // A clock behind the recorded start has no trustworthy duration.
        assertNull(liveWorkSeconds(startedAtMs = 61_000, nowMs = 1_000))
        assertNull(liveWorkSeconds(startedAtMs = null, nowMs = 61_000))
    }

    @Test fun durationUsesMinutesAndHoursOnlyAboveTheirBoundaries() {
        val seconds = "%1\$ds"
        val minutes = "%1\$dm %2\$02ds"
        val hours = "%1\$dh %2\$02dm %3\$02ds"
        assertEquals("59s", formatWorkDuration(59, seconds, minutes, hours))
        assertEquals("1m 05s", formatWorkDuration(65, seconds, minutes, hours))
        assertEquals("1h 01m 05s", formatWorkDuration(3665, seconds, minutes, hours))
    }

    @Test fun pairedTurnStartPrefersPairedUserTurnClockAcrossStrategies() {
        val firstUser = SessionMessage("u1", "user", "first", false, timestamp = "2026-01-01T00:00:00Z")
        val secondUser = SessionMessage("u2", "user", "second", false, timestamp = "2026-01-01T00:00:10Z")
        val firstAssistant = SessionMessage("a1", "assistant", "r1", false, timestamp = "2026-01-01T00:00:02Z", startedAt = 1767225602000, endedAt = 1767225622000, userTurnId = "u1")
        val secondExplicit = SessionMessage("a2", "assistant", "r2", false, timestamp = "2026-01-01T00:00:15Z", startedAt = 1767225615000, endedAt = 1767225625000, userTurnId = "u1")
        val implicitPaired = SessionMessage("a3", "assistant", "r3", false, timestamp = "2026-01-01T00:00:12Z")
        val autonomousFollowUp = SessionMessage("a4", "assistant", "r4", false, timestamp = "2026-01-01T00:00:20Z")

        val list = listOf(firstUser, secondUser, firstAssistant, secondExplicit, implicitPaired)
        // Explicit userTurnId wins even over a later intervening user turn.
        assertEquals(1767225600000L, pairedTurnStartEpochMs(list, 2))
        assertEquals(22L, messageWorkSeconds(firstAssistant, startOverrideMs = pairedTurnStartEpochMs(list, 2)))
        // A second reply sharing the same userTurnId falls back to its own clock.
        assertEquals(1767225615000L, pairedTurnStartEpochMs(list, 3))
        // Implicit pairing falls back to own clock if an assistant reply sits between user and reply.
        assertEquals(1767225612000L, pairedTurnStartEpochMs(list, 4))

        // Immediately preceding user turn supplies the start clock when unlinked.
        val directPair = listOf(secondUser, implicitPaired, autonomousFollowUp)
        assertEquals(1767225610000L, pairedTurnStartEpochMs(directPair, 1))
        assertEquals(1767225620000L, pairedTurnStartEpochMs(directPair, 2))

        // Falls back to the assistant's own clock when no paired user turn carries a timestamp.
        val bareUser = SessionMessage("u0", "user", "hi", false)
        val barePair = listOf(bareUser, firstAssistant.copy(userTurnId = null))
        assertEquals(1767225602000L, pairedTurnStartEpochMs(barePair, 1))
    }

    @Test fun acceptedWithoutAssistantStopsWorkingEvenAfterReopenOrClockSkew() {
        val sent = 1767225600000L
        assertEquals(1L, pendingReplyRemainingMs(sent, sent + 29_999))
        assertEquals(0L, pendingReplyRemainingMs(sent, sent + 30_000))
        assertEquals(0L, pendingReplyRemainingMs(sent, sent + 600_000))
        assertEquals(0L, pendingReplyRemainingMs(sent, sent - 1))
        assertEquals(0L, pendingReplyRemainingMs(null, sent))
    }

    @Test fun pendingReplyStartsOnAcceptedNonGuideOutboxAndStopsOnReplyOrSupersede() {
        fun outbox(
            turnId: String = "t1",
            phase: String = "sent",
            rpcAccepted: Boolean? = true,
            guide: Boolean = false,
            creation: SessionOutbox.Creation? = null,
            at: String = "2026-01-01T00:00:00Z",
        ) = SessionOutbox.Record(
            scope = RuntimeScope("a", "w"),
            sessionId = "s1",
            turnId = turnId,
            text = "hello",
            shownText = "hello",
            shownReferences = emptyList(),
            quotes = emptyList(),
            files = emptyList(),
            previews = emptyList(),
            at = at,
            machineId = "m1",
            cliType = "builtin",
            agentType = "claude",
            resume = null,
            role = RoleSend.Inherit,
            agentConfigId = null,
            persist = true,
            phase = phase,
            rpcAccepted = rpcAccepted,
            creation = creation,
            guide = guide,
        )

        // RPC-accepted send starts ticking before the transcript carries the turn.
        assertEquals(
            1767225600000L,
            pendingReplyStartEpochMs(emptyList(), outbox(), accepted = null),
        )
        // Offline handoff, guide, queued, or uncreated session sends stay silent.
        assertNull(pendingReplyStartEpochMs(emptyList(), outbox(rpcAccepted = false), accepted = null))
        assertNull(pendingReplyStartEpochMs(emptyList(), outbox(guide = true), accepted = null))
        assertNull(pendingReplyStartEpochMs(emptyList(), outbox(phase = "queued"), accepted = null))
        assertNull(
            pendingReplyStartEpochMs(
                emptyList(),
                outbox(creation = SessionOutbox.Creation(projectId = null, branch = null, worktree = false, parentSessionId = null, title = "t")),
                accepted = null,
            ),
        )

        // Once the user entry lands (seen) and outbox clears, the remembered acceptance keeps its clock.
        val landed = SessionMessage("t1", "user", "hello", false, timestamp = "2026-01-01T00:00:02Z", status = "seen")
        val accepted = AcceptedPendingReply("t1", startedAtMs = 1767225600000L)
        assertEquals(1767225602000L, pendingReplyStartEpochMs(listOf(landed), outbox = null, accepted = accepted))

        // Streaming or replying assistant, failure, terminal user status, guide delivery, or newer user turn stops it.
        assertNull(
            pendingReplyStartEpochMs(
                listOf(landed, SessionMessage("a1", "assistant", "", true)),
                outbox = null,
                accepted = accepted,
            ),
        )
        assertNull(
            pendingReplyStartEpochMs(
                listOf(landed, SessionMessage("a1", "assistant", "done", false, userTurnId = "t1")),
                outbox = null,
                accepted = accepted,
            ),
        )
        assertNull(
            pendingReplyStartEpochMs(
                listOf(landed, SessionMessage("a2", "assistant", "done", false)),
                outbox = null,
                accepted = accepted,
            ),
        )
        assertNull(pendingReplyStartEpochMs(listOf(landed), outbox = null, accepted = accepted, hasFailure = true))
        for (status in listOf("failed", "canceled", "completed", "done")) {
            assertNull(pendingReplyStartEpochMs(listOf(landed.copy(status = status)), outbox = null, accepted = accepted))
        }
        assertNull(pendingReplyStartEpochMs(listOf(landed.copy(guideDelivery = "waiting")), outbox = null, accepted = accepted))
        assertNull(
            pendingReplyStartEpochMs(
                listOf(landed, SessionMessage("t2", "user", "next", false, status = "seen")),
                outbox = null,
                accepted = accepted,
            ),
        )
    }
}
