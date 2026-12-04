package app.lody.android.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class DeliveryTest {
    @Test fun agentClaimedTurnsRemainDeliveredThroughExecution() {
        for (status in listOf("seen", "processing", "handled", "failed", "canceled")) {
            assertEquals(status, Delivery.Seen, delivery(status))
        }
    }

    @Test fun unconfirmedTurnsDoNotClaimDelivery() {
        for (status in listOf("", "prepared", "pending", "pending_apply")) {
            assertEquals(status, Delivery.Sent, delivery(status))
        }
        assertEquals(Delivery.Unknown, delivery("delivery_unknown"))
        assertEquals(Delivery.Sending, delivery("sending"))
        assertEquals(Delivery.Queued, delivery("queued"))
        assertEquals(Delivery.Failed, delivery("not_sent"))
    }

    @Test fun deliveredOverlayMarksPendingAndSteerAcceptedWithoutOverridingUnknownOrQueued() {
        assertEquals(Delivery.Seen, delivery("pending", delivered = true))
        assertEquals(Delivery.Seen, delivery("pending_apply", delivered = true))
        assertEquals(Delivery.Unknown, delivery("delivery_unknown", delivered = true))
        assertEquals(Delivery.Queued, delivery("queued", delivered = true))
        assertEquals(Delivery.Failed, delivery("not_sent", delivered = true))
    }
}
