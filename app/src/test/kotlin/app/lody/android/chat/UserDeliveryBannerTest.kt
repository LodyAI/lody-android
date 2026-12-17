package app.lody.android.chat

import app.lody.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDeliveryBannerTest {
    @Test fun unknownDeliveryWithActionsShowsNeutralBannerAndMoreMenu() {
        val state = resolveUserDeliveryBanner(
            delivery = Delivery.Unknown,
            guideDelivery = null,
            canRetry = true,
            canForget = true,
            isRecovering = false,
        )
        assertNotNull(state)
        assertEquals(UserDeliveryBannerTone.Neutral, state!!.tone)
        assertEquals(R.string.chat_delivery_unknown, state.statusRes)
        assertEquals(
            UserDeliveryPrimaryAction(
                labelRes = R.string.chat_recover_action,
            ),
            state.primaryAction,
        )
        assertTrue(state.showMoreMenu)
        assertFalse(state.inProgress)
    }

    @Test fun unknownDeliveryWhileRecoveringShowsInProgressAndHidesActions() {
        val state = resolveUserDeliveryBanner(
            delivery = Delivery.Unknown,
            guideDelivery = null,
            canRetry = true,
            canForget = true,
            isRecovering = true,
        )
        assertNotNull(state)
        assertEquals(UserDeliveryBannerTone.Neutral, state!!.tone)
        assertEquals(R.string.chat_recover_checking, state.statusRes)
        assertNull(state.primaryAction)
        assertFalse(state.showMoreMenu)
        assertTrue(state.inProgress)
    }

    @Test fun failedDeliveryShowsDangerBannerWithoutMoreMenu() {
        val state = resolveUserDeliveryBanner(
            delivery = Delivery.Failed,
            guideDelivery = null,
            canRetry = true,
            canForget = true,
            isRecovering = false,
        )
        assertNotNull(state)
        assertEquals(UserDeliveryBannerTone.Danger, state!!.tone)
        assertEquals(R.string.chat_delivery_failed, state.statusRes)
        assertEquals(
            UserDeliveryPrimaryAction(
                labelRes = R.string.chat_retry,
            ),
            state.primaryAction,
        )
        assertFalse(state.showMoreMenu)
        assertFalse(state.inProgress)
    }

    @Test fun failedDeliveryWhileRecoveringShowsInProgressDangerBanner() {
        val state = resolveUserDeliveryBanner(
            delivery = Delivery.Failed,
            guideDelivery = null,
            canRetry = true,
            canForget = true,
            isRecovering = true,
        )
        assertNotNull(state)
        assertEquals(UserDeliveryBannerTone.Danger, state!!.tone)
        assertEquals(R.string.chat_error_retrying, state.statusRes)
        assertNull(state.primaryAction)
        assertFalse(state.showMoreMenu)
        assertTrue(state.inProgress)
    }

    @Test fun readOnlyBannerOmitsActionsAndMoreMenu() {
        for (recovering in listOf(false, true)) {
            val unknown = resolveUserDeliveryBanner(
                delivery = Delivery.Unknown,
                guideDelivery = null,
                canRetry = false,
                canForget = false,
                isRecovering = recovering,
            )
            assertNotNull(unknown)
            assertEquals(R.string.chat_delivery_unknown, unknown!!.statusRes)
            assertNull(unknown.primaryAction)
            assertFalse(unknown.showMoreMenu)
            assertFalse(unknown.inProgress)

            val failed = resolveUserDeliveryBanner(
                delivery = Delivery.Failed,
                guideDelivery = null,
                canRetry = false,
                canForget = false,
                isRecovering = recovering,
            )
            assertNotNull(failed)
            assertEquals(R.string.chat_delivery_failed, failed!!.statusRes)
            assertNull(failed.primaryAction)
            assertFalse(failed.showMoreMenu)
            assertFalse(failed.inProgress)
        }
    }

    @Test fun guideDeliveryOrNormalStatesHideBanner() {
        assertNull(
            resolveUserDeliveryBanner(
                delivery = Delivery.Unknown,
                guideDelivery = "confirming",
                canRetry = true,
                canForget = true,
                isRecovering = false,
            ),
        )
        assertNull(
            resolveUserDeliveryBanner(
                delivery = Delivery.Failed,
                guideDelivery = "unknown",
                canRetry = true,
                canForget = true,
                isRecovering = false,
            ),
        )
        for (delivery in listOf(Delivery.Waiting, Delivery.Sending, Delivery.Sent, Delivery.Queued, Delivery.Seen)) {
            assertNull(
                delivery.name,
                resolveUserDeliveryBanner(
                    delivery = delivery,
                    guideDelivery = null,
                    canRetry = true,
                    canForget = true,
                    isRecovering = false,
                ),
            )
        }
    }

    @Test fun pendingRecoveryGuardPreventsDuplicateInFlightRequests() {
        val (first, startedFirst) = beginPendingRecovery(emptySet(), "turn-1")
        assertTrue(startedFirst)
        assertEquals(setOf("turn-1"), first)

        val (duplicate, startedDuplicate) = beginPendingRecovery(first, "turn-1")
        assertFalse(startedDuplicate)
        assertEquals(setOf("turn-1"), duplicate)

        val (second, startedSecond) = beginPendingRecovery(duplicate, "turn-2")
        assertTrue(startedSecond)
        assertEquals(setOf("turn-1", "turn-2"), second)

        val afterFinish = finishPendingRecovery(second, "turn-1")
        assertEquals(setOf("turn-2"), afterFinish)

        val (restarted, startedAgain) = beginPendingRecovery(afterFinish, "turn-1")
        assertTrue(startedAgain)
        assertEquals(setOf("turn-2", "turn-1"), restarted)
    }
}
