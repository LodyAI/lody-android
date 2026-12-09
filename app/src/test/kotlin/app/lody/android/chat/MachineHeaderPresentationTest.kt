package app.lody.android.chat

import app.lody.android.R
import app.lody.android.designsystem.LodyIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MachineHeaderPresentationTest {
    @Test
    fun onlineKeepsSecondaryCheckPresentation() {
        val presentation = machineHeaderPresentation(online = true)
        assertEquals(LodyIcons.Check, presentation.icon)
        assertEquals(R.string.machine_online, presentation.statusRes)
        assertEquals(MachineHeaderTone.Secondary, presentation.tone)
        assertFalse(presentation.showOfflineSuffix)
    }

    @Test
    fun offlineUsesWarningAlertAndExplicitOfflineSuffix() {
        val presentation = machineHeaderPresentation(online = false)
        assertEquals(LodyIcons.Alert, presentation.icon)
        assertEquals(R.string.home_offline, presentation.statusRes)
        assertEquals(MachineHeaderTone.Warning, presentation.tone)
        assertTrue(presentation.showOfflineSuffix)
    }

    @Test
    fun unknownKeepsSecondaryCloudPresentation() {
        val presentation = machineHeaderPresentation(online = null)
        assertEquals(LodyIcons.Cloud, presentation.icon)
        assertEquals(R.string.machine_status_unknown, presentation.statusRes)
        assertEquals(MachineHeaderTone.Secondary, presentation.tone)
        assertFalse(presentation.showOfflineSuffix)
    }
}
