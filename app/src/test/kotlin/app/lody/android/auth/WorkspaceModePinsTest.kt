package app.lody.android.auth

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceModePinsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun distinguishesAllowsRuntimeFromAllowsPlaintextOnlyFeatureAndBlocksDowngrade() {
        val file = File(tempFolder.root, "workspace-modes.json")
        val pins = WorkspaceModePins(file)

        // Unknown fails closed for both runtime and plaintext-only features.
        assertEquals(WorkspaceContentMode.UNKNOWN, pins.mode("ws-unknown"))
        assertFalse(pins.allowsRuntime("ws-unknown"))
        assertFalse(pins.allowsPlaintextOnlyFeature("ws-unknown"))

        // Plaintext allows both runtime and plaintext-only features.
        pins.observe("ws-plain", WorkspaceContentMode.PLAINTEXT)
        assertTrue(pins.allowsRuntime("ws-plain"))
        assertTrue(pins.allowsPlaintextOnlyFeature("ws-plain"))
        assertNull(pins.genesisHash("ws-plain"))

        // E2EE allows runtime (when Rust is active) but NEVER allows plaintext-only features.
        val genesis = "a".repeat(64)
        pins.observe("ws-secret", WorkspaceContentMode.E2EE, genesis)
        assertTrue(pins.allowsRuntime("ws-secret"))
        assertFalse(pins.allowsPlaintextOnlyFeature("ws-secret"))
        assertEquals(genesis, pins.genesisHash("ws-secret"))

        // Downgrade attempt from E2EE to PLAINTEXT is blocked forever and survives reopen.
        assertEquals(WorkspaceContentMode.E2EE, pins.observe("ws-secret", WorkspaceContentMode.PLAINTEXT))
        val reopened = WorkspaceModePins(file)
        assertEquals(WorkspaceContentMode.E2EE, reopened.mode("ws-secret"))
        assertTrue(reopened.allowsRuntime("ws-secret"))
        assertFalse(reopened.allowsPlaintextOnlyFeature("ws-secret"))
        assertEquals(genesis, reopened.genesisHash("ws-secret"))

        try {
            reopened.requirePlaintext("ws-secret")
            fail("Expected AuthFailure")
        } catch (ex: AuthFailure) {
            assertEquals("workspace_e2ee_unsupported", ex.code)
        }
        reopened.requireRuntimeAllowed("ws-secret")
    }
}
