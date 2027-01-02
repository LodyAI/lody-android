package app.lody.android.chat

import androidx.compose.ui.graphics.vector.VectorPath
import app.lody.android.designsystem.LodyIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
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

    @Test fun circleIconMatchesStateDoneOuterRingSpecAndRegistry() {
        val circle = LodyIcons.Circle
        val stateDone = LodyIcons.StateDone

        assertSame(circle, LodyIcons.all.firstOrNull { it.first == "circle" }?.second)
        assertEquals(stateDone.defaultWidth, circle.defaultWidth)
        assertEquals(stateDone.defaultHeight, circle.defaultHeight)
        assertEquals(stateDone.viewportWidth, circle.viewportWidth)
        assertEquals(stateDone.viewportHeight, circle.viewportHeight)

        val circlePath = circle.root.single() as VectorPath
        val stateDoneOuterPath = stateDone.root.first() as VectorPath
        assertEquals(stateDoneOuterPath.pathData, circlePath.pathData)
        assertEquals(stateDoneOuterPath.strokeLineWidth, circlePath.strokeLineWidth)
        assertEquals(stateDoneOuterPath.strokeLineCap, circlePath.strokeLineCap)
        assertEquals(stateDoneOuterPath.strokeLineJoin, circlePath.strokeLineJoin)
    }
}
