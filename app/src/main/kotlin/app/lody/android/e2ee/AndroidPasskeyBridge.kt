package app.lody.android.e2ee

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Base64
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialUnsupportedException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.security.SecureRandom

/** Errors raised by [AndroidPasskeyBridge] during WebAuthn + PRF recovery-vault ceremonies. */
sealed class PasskeyError(val code: String) {
    data object InvalidRpId : PasskeyError("e2ee_passkey_invalid_rp")
    data object InvalidArgs : PasskeyError("e2ee_passkey_invalid_args")
    data object Cancelled : PasskeyError("e2ee_passkey_cancelled")
    data object PrfUnsupported : PasskeyError("e2ee_recovery_prf_unavailable")
    data object UserVerificationRequired : PasskeyError("e2ee_passkey_uv_required")
    data object Unsupported : PasskeyError("e2ee_passkey_unsupported")
    data object NoCredential : PasskeyError("e2ee_passkey_no_credential")
    data object NoForegroundActivity : PasskeyError("e2ee_passkey_no_activity")
    data class Failed(val detail: String) : PasskeyError("e2ee_passkey_failed:$detail")
}

class PasskeyException(
    val error: PasskeyError,
    cause: Throwable? = null,
) : Exception(error.code, cause)

data class PasskeyRegistrationResult(
    val credentialId: String,
    val prfEnabled: Boolean,
    val prfFirst: ByteArray? = null,
) : AutoCloseable {
    override fun close() {
        prfFirst?.fill(0)
    }

    override fun toString(): String =
        "PasskeyRegistrationResult(credentialId=$credentialId, prfEnabled=$prfEnabled, hasPrf=${prfFirst != null})"
}

data class PasskeyAssertionResult(
    val credentialId: String,
    val userHandle: ByteArray?,
    val userVerified: Boolean,
    val prfFirst: ByteArray,
) : AutoCloseable {
    override fun close() {
        prfFirst.fill(0)
        userHandle?.fill(0)
    }

    override fun toString(): String =
        "PasskeyAssertionResult(credentialId=$credentialId, hasUserHandle=${userHandle != null}, userVerified=$userVerified)"
}

/**
 * Tracks the currently resumed Activity so UniFFI's synchronous `MobilePasskeyBridge` callbacks
 * can launch CredentialManager UI sheets without holding strong Activity references.
 */
internal class ForegroundActivityTracker : Application.ActivityLifecycleCallbacks {
    @Volatile
    private var currentRef: WeakReference<Activity>? = null

    fun current(): Activity? =
        currentRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

    override fun onActivityResumed(activity: Activity) {
        currentRef = WeakReference(activity)
    }

    override fun onActivityPaused(activity: Activity) {
        if (currentRef?.get() === activity) {
            currentRef = null
        }
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (currentRef?.get() === activity) {
            currentRef = null
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}

/**
 * Native Android WebAuthn + PRF bridge backed by `androidx.credentials:credentials:1.5.0`.
 *
 * Enforces:
 * - Strict RP ID `lody.ai`
 * - Fixed PRF input `lody-e2ee/vault-v1/prf-input\0`
 * - User Verification (`userVerification = "required"` + authenticatorData UV bit `0x04`)
 * - Explicit `e2ee_recovery_prf_unavailable` failure when PRF is unsupported so UI offers recovery file fallback
 * - Immediate zeroing of sensitive byte arrays (`challenge`, intermediate `authData`, and PRF outputs)
 */
internal class AndroidPasskeyBridge internal constructor(
    private val driver: CredentialDriver,
    private val random: SecureRandom = SecureRandom(),
) {
    constructor() : this(PlatformCredentialDriver)

    internal interface CredentialDriver {
        suspend fun createPasskey(activity: Activity, requestJson: String): String
        suspend fun getPasskey(activity: Activity, requestJson: String): String
    }

    private object PlatformCredentialDriver : CredentialDriver {
        override suspend fun createPasskey(activity: Activity, requestJson: String): String {
            val manager = CredentialManager.create(activity)
            val response = manager.createCredential(
                context = activity,
                request = CreatePublicKeyCredentialRequest(requestJson),
            )
            val created = response as? CreatePublicKeyCredentialResponse
                ?: throw PasskeyException(PasskeyError.Failed("unexpected_response_type"))
            return created.registrationResponseJson
        }

        override suspend fun getPasskey(activity: Activity, requestJson: String): String {
            val manager = CredentialManager.create(activity)
            val response = manager.getCredential(
                context = activity,
                request = GetCredentialRequest.Builder()
                    .addCredentialOption(GetPublicKeyCredentialOption(requestJson))
                    .build(),
            )
            val credential = response.credential as? PublicKeyCredential
                ?: throw PasskeyException(PasskeyError.Failed("unexpected_credential_type"))
            return credential.authenticationResponseJson
        }
    }

    suspend fun createCredential(
        activity: Activity,
        rpId: String = ALLOWED_RP_ID,
        userHandle: ByteArray,
        userName: String,
        excludeCredentialIds: List<String> = emptyList(),
        challenge: ByteArray? = null,
    ): PasskeyRegistrationResult {
        validateRpId(rpId)
        if (userHandle.isEmpty() || userName.isBlank()) {
            throw PasskeyException(PasskeyError.InvalidArgs)
        }
        val activeChallenge = challenge?.copyOf() ?: ByteArray(32).also(random::nextBytes)
        try {
            if (activeChallenge.size < 16) throw PasskeyException(PasskeyError.InvalidArgs)
            val requestJson = buildCreateRequestJson(
                rpId = rpId,
                challenge = activeChallenge,
                userHandle = userHandle,
                userName = userName,
                excludeCredentialIds = excludeCredentialIds,
            )
            val rawResponse = try {
                driver.createPasskey(activity, requestJson)
            } catch (cancelled: CreateCredentialCancellationException) {
                throw PasskeyException(PasskeyError.Cancelled, cancelled)
            } catch (unsupported: CreateCredentialUnsupportedException) {
                throw PasskeyException(PasskeyError.PrfUnsupported, unsupported)
            } catch (error: CreateCredentialException) {
                throw PasskeyException(classifyCreateFailure(error), error)
            }
            return parseRegistrationResponse(rawResponse)
        } finally {
            activeChallenge.fill(0)
        }
    }

    suspend fun getAssertion(
        activity: Activity,
        rpId: String = ALLOWED_RP_ID,
        allowCredentialIds: List<String> = emptyList(),
        challenge: ByteArray? = null,
    ): PasskeyAssertionResult {
        validateRpId(rpId)
        val activeChallenge = challenge?.copyOf() ?: ByteArray(32).also(random::nextBytes)
        try {
            if (activeChallenge.size < 16) throw PasskeyException(PasskeyError.InvalidArgs)
            val requestJson = buildAssertionRequestJson(
                rpId = rpId,
                challenge = activeChallenge,
                allowCredentialIds = allowCredentialIds,
            )
            val rawResponse = try {
                driver.getPasskey(activity, requestJson)
            } catch (cancelled: GetCredentialCancellationException) {
                throw PasskeyException(PasskeyError.Cancelled, cancelled)
            } catch (unsupported: GetCredentialUnsupportedException) {
                throw PasskeyException(PasskeyError.PrfUnsupported, unsupported)
            } catch (missing: NoCredentialException) {
                throw PasskeyException(PasskeyError.NoCredential, missing)
            } catch (error: GetCredentialException) {
                throw PasskeyException(classifyGetFailure(error), error)
            }
            return parseAssertionResponse(rawResponse)
        } finally {
            activeChallenge.fill(0)
        }
    }

    private fun classifyCreateFailure(error: CreateCredentialException): PasskeyError {
        val message = error.errorMessage?.toString().orEmpty().lowercase()
        return if ("prf" in message && ("unsupported" in message || "not supported" in message)) {
            PasskeyError.PrfUnsupported
        } else {
            PasskeyError.Failed(error.type)
        }
    }

    private fun classifyGetFailure(error: GetCredentialException): PasskeyError {
        val message = error.errorMessage?.toString().orEmpty().lowercase()
        return if ("prf" in message && ("unsupported" in message || "not supported" in message)) {
            PasskeyError.PrfUnsupported
        } else {
            PasskeyError.Failed(error.type)
        }
    }

    companion object {
        const val ALLOWED_RP_ID = "lody.ai"
        const val RP_NAME = "Lody recovery vault"
        const val PRF_KEY_BYTES = 32
        private const val AUTH_DATA_UV_FLAG = 0x04

        /** Fixed WebAuthn PRF input shared with desktop, web, and iOS (`lody-e2ee/vault-v1/prf-input\0`). */
        val PRF_INPUT: ByteArray = "lody-e2ee/vault-v1/prf-input\u0000".toByteArray(Charsets.UTF_8)

        internal fun validateRpId(rpId: String) {
            if (rpId != ALLOWED_RP_ID) {
                throw PasskeyException(PasskeyError.InvalidRpId)
            }
        }

        internal fun buildCreateRequestJson(
            rpId: String,
            challenge: ByteArray,
            userHandle: ByteArray,
            userName: String,
            excludeCredentialIds: List<String>,
        ): String {
            validateRpId(rpId)
            val excluded = JSONArray()
            for (id in excludeCredentialIds) {
                if (id.isNotBlank()) {
                    excluded.put(
                        JSONObject()
                            .put("type", "public-key")
                            .put("id", id),
                    )
                }
            }
            val pubKeyCredParams = JSONArray()
                .put(JSONObject().put("type", "public-key").put("alg", -7))
                .put(JSONObject().put("type", "public-key").put("alg", -257))
            val prfExtension = JSONObject().put(
                "eval",
                JSONObject().put("first", base64UrlEncode(PRF_INPUT)),
            )
            val root = JSONObject()
                .put("rp", JSONObject().put("id", rpId).put("name", RP_NAME))
                .put(
                    "user",
                    JSONObject()
                        .put("id", base64UrlEncode(userHandle))
                        .put("name", userName)
                        .put("displayName", userName),
                )
                .put("challenge", base64UrlEncode(challenge))
                .put("pubKeyCredParams", pubKeyCredParams)
                .put(
                    "authenticatorSelection",
                    JSONObject()
                        .put("residentKey", "required")
                        .put("requireResidentKey", true)
                        .put("userVerification", "required"),
                )
                .put("extensions", JSONObject().put("prf", prfExtension))
            if (excluded.length() > 0) {
                root.put("excludeCredentials", excluded)
            }
            return root.toString()
        }

        internal fun buildAssertionRequestJson(
            rpId: String,
            challenge: ByteArray,
            allowCredentialIds: List<String>,
        ): String {
            validateRpId(rpId)
            val allowed = JSONArray()
            for (id in allowCredentialIds) {
                if (id.isNotBlank()) {
                    allowed.put(
                        JSONObject()
                            .put("type", "public-key")
                            .put("id", id),
                    )
                }
            }
            val prfExtension = JSONObject().put(
                "eval",
                JSONObject().put("first", base64UrlEncode(PRF_INPUT)),
            )
            val root = JSONObject()
                .put("rpId", rpId)
                .put("challenge", base64UrlEncode(challenge))
                .put("userVerification", "required")
                .put("extensions", JSONObject().put("prf", prfExtension))
            if (allowed.length() > 0) {
                root.put("allowCredentials", allowed)
            }
            return root.toString()
        }

        internal fun parseRegistrationResponse(rawJson: String): PasskeyRegistrationResult {
            val json = runCatching { JSONObject(rawJson) }.getOrNull()
                ?: throw PasskeyException(PasskeyError.Failed("invalid_json"))
            val credentialId = json.optString("id").ifBlank { json.optString("rawId") }
            if (credentialId.isBlank()) {
                throw PasskeyException(PasskeyError.Failed("missing_credential_id"))
            }

            // If authenticatorData is included on registration, enforce the UV flag as well.
            val authDataB64 = json.optJSONObject("response")?.optString("authenticatorData").orEmpty()
            if (authDataB64.isNotBlank()) {
                val authData = base64UrlDecode(authDataB64)
                try {
                    if (!isUserVerified(authData)) {
                        throw PasskeyException(PasskeyError.UserVerificationRequired)
                    }
                } finally {
                    authData?.fill(0)
                }
            }

            val prf = json.optJSONObject("clientExtensionResults")?.optJSONObject("prf")
            val prfEnabled = prf?.optBoolean("enabled", false) == true
            val prfFirstB64 = prf?.optJSONObject("results")?.optString("first").orEmpty()
            val prfFirst = if (prfFirstB64.isNotBlank()) base64UrlDecode(prfFirstB64) else null
            if (!prfEnabled && (prfFirst == null || prfFirst.size != PRF_KEY_BYTES)) {
                prfFirst?.fill(0)
                throw PasskeyException(PasskeyError.PrfUnsupported)
            }
            if (prfFirst != null && prfFirst.size != PRF_KEY_BYTES) {
                prfFirst.fill(0)
                throw PasskeyException(PasskeyError.PrfUnsupported)
            }
            return PasskeyRegistrationResult(
                credentialId = credentialId,
                prfEnabled = true,
                prfFirst = prfFirst,
            )
        }

        internal fun parseAssertionResponse(rawJson: String): PasskeyAssertionResult {
            val json = runCatching { JSONObject(rawJson) }.getOrNull()
                ?: throw PasskeyException(PasskeyError.Failed("invalid_json"))
            val credentialId = json.optString("id").ifBlank { json.optString("rawId") }
            if (credentialId.isBlank()) {
                throw PasskeyException(PasskeyError.Failed("missing_credential_id"))
            }
            val response = json.optJSONObject("response")
                ?: throw PasskeyException(PasskeyError.Failed("missing_response"))
            val authDataB64 = response.optString("authenticatorData")
            val authData = base64UrlDecode(authDataB64)
            val userVerified = try {
                isUserVerified(authData)
            } finally {
                authData?.fill(0)
            }
            if (!userVerified) {
                throw PasskeyException(PasskeyError.UserVerificationRequired)
            }

            val prfFirstB64 = json.optJSONObject("clientExtensionResults")
                ?.optJSONObject("prf")
                ?.optJSONObject("results")
                ?.optString("first")
                .orEmpty()
            val prfFirst = if (prfFirstB64.isNotBlank()) base64UrlDecode(prfFirstB64) else null
            if (prfFirst == null || prfFirst.size != PRF_KEY_BYTES) {
                prfFirst?.fill(0)
                throw PasskeyException(PasskeyError.PrfUnsupported)
            }

            val userHandleB64 = response.opt("userHandle") as? String
            val userHandle = userHandleB64?.takeIf { it.isNotBlank() }?.let(::base64UrlDecode)
            return PasskeyAssertionResult(
                credentialId = credentialId,
                userHandle = userHandle,
                userVerified = true,
                prfFirst = prfFirst,
            )
        }

        /** WebAuthn authenticatorData layout: rpIdHash[32] || flags[1] || signCount[4]; bit 2 (0x04) is UV. */
        internal fun isUserVerified(authenticatorData: ByteArray?): Boolean =
            authenticatorData != null &&
                authenticatorData.size > 32 &&
                (authenticatorData[32].toInt() and AUTH_DATA_UV_FLAG) != 0

        internal fun base64UrlEncode(bytes: ByteArray): String =
            Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

        internal fun base64UrlDecode(value: String): ByteArray? = try {
            if (value.isBlank()) null
            else Base64.decode(value, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
