package app.lody.android.e2ee

import android.app.Activity
import android.app.Application
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class AndroidPasskeyBridgeTest {
    @Test
    fun prfInputAndRpIdConstantsMatchVaultV1Spec() {
        assertEquals("lody.ai", AndroidPasskeyBridge.ALLOWED_RP_ID)
        assertArrayEquals(
            "lody-e2ee/vault-v1/prf-input\u0000".toByteArray(Charsets.UTF_8),
            AndroidPasskeyBridge.PRF_INPUT,
        )
        assertEquals(29, AndroidPasskeyBridge.PRF_INPUT.size)
    }

    @Test
    fun createAndAssertRejectNonLodyRpId() = runTest {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        val bridge = AndroidPasskeyBridge(object : AndroidPasskeyBridge.CredentialDriver {
            override suspend fun createPasskey(activity: Activity, requestJson: String) = error("unused")
            override suspend fun getPasskey(activity: Activity, requestJson: String) = error("unused")
        })

        try {
            bridge.createCredential(activity, rpId = "evil.example", userHandle = byteArrayOf(1, 2), userName = "u")
            fail("Expected InvalidRpId")
        } catch (ex: PasskeyException) {
            assertEquals(PasskeyError.InvalidRpId, ex.error)
        }

        try {
            bridge.getAssertion(activity, rpId = "sub.lody.ai")
            fail("Expected InvalidRpId")
        } catch (ex: PasskeyException) {
            assertEquals(PasskeyError.InvalidRpId, ex.error)
        }
    }

    @Test
    fun createCredentialSendsPrfInputAndRejectsMissingPrfSupport() = runTest {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        var capturedRequest: String? = null
        var nextResponse = ""
        val bridge = AndroidPasskeyBridge(object : AndroidPasskeyBridge.CredentialDriver {
            override suspend fun createPasskey(activity: Activity, requestJson: String): String {
                capturedRequest = requestJson
                return nextResponse
            }
            override suspend fun getPasskey(activity: Activity, requestJson: String) = error("unused")
        })

        nextResponse = JSONObject()
            .put("id", "cred-1")
            .put("clientExtensionResults", JSONObject().put("prf", JSONObject().put("enabled", false)))
            .toString()

        try {
            bridge.createCredential(
                activity = activity,
                userHandle = ByteArray(32) { 0x11 },
                userName = "vault@lody.ai",
            )
            fail("Expected PrfUnsupported")
        } catch (ex: PasskeyException) {
            assertEquals(PasskeyError.PrfUnsupported, ex.error)
            assertEquals("e2ee_recovery_prf_unavailable", ex.error.code)
        }

        val req = JSONObject(capturedRequest!!)
        assertEquals("lody.ai", req.getJSONObject("rp").getString("id"))
        assertEquals("required", req.getJSONObject("authenticatorSelection").getString("userVerification"))
        assertEquals(
            AndroidPasskeyBridge.base64UrlEncode(AndroidPasskeyBridge.PRF_INPUT),
            req.getJSONObject("extensions").getJSONObject("prf").getJSONObject("eval").getString("first"),
        )

        // Supported PRF succeeds and zeroing close() clears PRF bytes.
        val prfBytes = ByteArray(32) { (it + 1).toByte() }
        nextResponse = JSONObject()
            .put("id", "cred-1")
            .put(
                "clientExtensionResults",
                JSONObject().put(
                    "prf",
                    JSONObject()
                        .put("enabled", true)
                        .put("results", JSONObject().put("first", AndroidPasskeyBridge.base64UrlEncode(prfBytes))),
                ),
            )
            .toString()
        val reg = bridge.createCredential(activity, userHandle = ByteArray(32) { 0x11 }, userName = "vault@lody.ai")
        assertTrue(reg.prfEnabled)
        assertArrayEquals(prfBytes, reg.prfFirst)
        reg.close()
        assertTrue(reg.prfFirst!!.all { it == 0.toByte() })
    }

    @Test
    fun getAssertionEnforcesUvBitAndPrfOutputAndZeroesSecrets() = runTest {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        var nextResponse = ""
        val bridge = AndroidPasskeyBridge(object : AndroidPasskeyBridge.CredentialDriver {
            override suspend fun createPasskey(activity: Activity, requestJson: String) = error("unused")
            override suspend fun getPasskey(activity: Activity, requestJson: String): String = nextResponse
        })

        val prfBytes = ByteArray(32) { (0x50 + it).toByte() }
        // 1. UV flag bit (0x04 at byte 32) missing -> rejected.
        val noUvAuthData = ByteArray(37) { 0x01 } // UP=1, UV=0
        nextResponse = assertionJson("cred-a", noUvAuthData, prfBytes)
        try {
            bridge.getAssertion(activity)
            fail("Expected UserVerificationRequired")
        } catch (ex: PasskeyException) {
            assertEquals(PasskeyError.UserVerificationRequired, ex.error)
        }

        // 2. UV set (0x05) but PRF output missing -> PrfUnsupported.
        val uvAuthData = ByteArray(37) { 0x00 }.apply { this[32] = 0x05 }
        nextResponse = assertionJson("cred-a", uvAuthData, null)
        try {
            bridge.getAssertion(activity)
            fail("Expected PrfUnsupported")
        } catch (ex: PasskeyException) {
            assertEquals(PasskeyError.PrfUnsupported, ex.error)
        }

        // 3. Valid UV + 32-byte PRF output -> succeeds; close() zeroes PRF and userHandle.
        val userHandle = ByteArray(32) { 0x22 }
        nextResponse = assertionJson("cred-a", uvAuthData, prfBytes, userHandle)
        val challenge = ByteArray(32) { 0x7F }
        val result = bridge.getAssertion(activity, challenge = challenge)
        assertEquals("cred-a", result.credentialId)
        assertTrue(result.userVerified)
        assertArrayEquals(prfBytes, result.prfFirst)
        assertArrayEquals(userHandle, result.userHandle)
        // Caller's input challenge buffer wasn't mutated, while internal copy was zeroed.
        assertFalse(challenge.all { it == 0.toByte() })
        result.close()
        assertTrue(result.prfFirst.all { it == 0.toByte() })
        assertTrue(result.userHandle!!.all { it == 0.toByte() })
    }

    @Test
    fun credentialManagerCancellationAndUnsupportedMapCleanly() = runTest {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        val cancelBridge = AndroidPasskeyBridge(object : AndroidPasskeyBridge.CredentialDriver {
            override suspend fun createPasskey(activity: Activity, requestJson: String): String =
                throw CreateCredentialCancellationException("user cancelled")
            override suspend fun getPasskey(activity: Activity, requestJson: String): String =
                throw GetCredentialCancellationException("user cancelled")
        })
        try {
            cancelBridge.createCredential(activity, userHandle = ByteArray(32) { 1 }, userName = "u")
            fail()
        } catch (ex: PasskeyException) {
            assertEquals(PasskeyError.Cancelled, ex.error)
        }
        try {
            cancelBridge.getAssertion(activity)
            fail()
        } catch (ex: PasskeyException) {
            assertEquals(PasskeyError.Cancelled, ex.error)
        }

        val unsupportedBridge = AndroidPasskeyBridge(object : AndroidPasskeyBridge.CredentialDriver {
            override suspend fun createPasskey(activity: Activity, requestJson: String) = error("unused")
            override suspend fun getPasskey(activity: Activity, requestJson: String): String =
                throw GetCredentialUnsupportedException("no passkeys")
        })
        try {
            unsupportedBridge.getAssertion(activity)
            fail()
        } catch (ex: PasskeyException) {
            assertEquals(PasskeyError.PrfUnsupported, ex.error)
        }
    }

    private fun assertionJson(
        credentialId: String,
        authData: ByteArray,
        prfFirst: ByteArray?,
        userHandle: ByteArray? = null,
    ): String {
        val response = JSONObject()
            .put("clientDataJSON", AndroidPasskeyBridge.base64UrlEncode("{}".toByteArray()))
            .put("authenticatorData", AndroidPasskeyBridge.base64UrlEncode(authData))
            .put("signature", AndroidPasskeyBridge.base64UrlEncode(byteArrayOf(1, 2, 3)))
        if (userHandle != null) {
            response.put("userHandle", AndroidPasskeyBridge.base64UrlEncode(userHandle))
        }
        val ext = JSONObject()
        if (prfFirst != null) {
            ext.put(
                "prf",
                JSONObject().put(
                    "results",
                    JSONObject().put("first", AndroidPasskeyBridge.base64UrlEncode(prfFirst)),
                ),
            )
        }
        return JSONObject()
            .put("id", credentialId)
            .put("response", response)
            .put("clientExtensionResults", ext)
            .toString()
    }
}
