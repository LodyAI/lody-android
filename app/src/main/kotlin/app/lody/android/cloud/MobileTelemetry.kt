package app.lody.android.cloud

import android.content.Context
import android.os.Build
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.lody.android.BackendEnvironment
import app.lody.android.BuildConfig
import app.lody.android.auth.AccountController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

internal data class MobileTelemetryConfig(
    val apiKey: String,
    val host: String,
    val appVersion: String,
    val osVersion: String,
    val nativePlatform: String = "android",
    val lib: String = "Android",
    val osName: String = "Android",
) {
    private val normalizedKey = apiKey.trim()
    private val normalizedHost = host.trim().trimEnd('/')

    val isConfigured: Boolean
        get() = normalizedKey.isNotEmpty() && normalizedHost.startsWith("https://") && normalizedHost.length > "https://".length

    val captureUrl: String?
        get() = if (isConfigured) "$normalizedHost/capture/" else null

    val effectiveKey: String
        get() = normalizedKey
}

internal object MobileTelemetryPayload {
    private val validAccountId = Regex("^[a-zA-Z0-9_-]{1,128}$")
    private val utcDayFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC)

    fun isValidAccountId(value: String): Boolean = validAccountId.matches(value)

    fun utcDayKey(epochMs: Long): String = utcDayFormatter.format(Instant.ofEpochMilli(epochMs))

    fun activeEventBody(config: MobileTelemetryConfig, userId: String, epochMs: Long): String? {
        if (!config.isConfigured || !isValidAccountId(userId)) return null
        val properties = JSONObject()
            .put("user_id", userId)
            .put("platform", "mobile")
            .put("native_platform", config.nativePlatform)
            .put("\$lib", config.lib)
            .put("\$os", config.osName)
            .put("\$process_person_profile", false)
        val trimmedVersion = config.appVersion.trim()
        if (trimmedVersion.isNotEmpty()) properties.put("\$lib_version", trimmedVersion)
        val trimmedOs = config.osVersion.trim()
        if (trimmedOs.isNotEmpty()) properties.put("\$os_version", trimmedOs)
        return JSONObject()
            .put("api_key", config.effectiveKey)
            .put("event", "app/active")
            .put("distinct_id", userId)
            .put("properties", properties)
            .put("timestamp", Instant.ofEpochMilli(epochMs).toString())
            .toString()
    }
}

internal interface MobileTelemetryDayStore {
    fun lastRecordedDay(accountId: String): String?
    fun setLastRecordedDay(accountId: String, day: String?)
    fun clearAll()
}

private class SharedPrefsTelemetryDayStore(context: Context, storageSuffix: String) : MobileTelemetryDayStore {
    private val prefs = context.getSharedPreferences("lody-telemetry-v1$storageSuffix", Context.MODE_PRIVATE)

    override fun lastRecordedDay(accountId: String): String? = prefs.getString(accountId, null)

    override fun setLastRecordedDay(accountId: String, day: String?) {
        prefs.edit().apply {
            if (day == null) remove(accountId) else putString(accountId, day)
        }.apply()
    }

    override fun clearAll() {
        prefs.edit().clear().apply()
    }
}

internal class MobileTelemetryCoordinator(
    private val config: MobileTelemetryConfig,
    private val dayStore: MobileTelemetryDayStore,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val fetchPreference: suspend (accountId: String) -> Boolean,
    private val crashReports: CrashReports? = null,
    private val sendEvent: suspend (url: String, body: String) -> Boolean,
) {
    private val mutex = Mutex()
    private var activeAccountId: String? = null
    private val preferenceByAccount = mutableMapOf<String, Boolean>()
    private var epoch = 0L
    private var inFlightKey: String? = null

    suspend fun recordActiveIfAllowed(accountId: String) {
        val captureUrl = config.captureUrl
        if (captureUrl == null && crashReports?.needsPreference != true) return
        if (!MobileTelemetryPayload.isValidAccountId(accountId)) return

        val timestamp: Long
        val today: String
        val key: String
        val capturedEpoch: Long
        val shouldProceed = mutex.withLock {
            if (activeAccountId != accountId) {
                activeAccountId = accountId
                epoch += 1
                inFlightKey = null
            }
            if (preferenceByAccount[accountId] == false) return@withLock null
            val now = nowMs()
            val day = MobileTelemetryPayload.utcDayKey(now)
            if (crashReports?.needsPreference != true && dayStore.lastRecordedDay(accountId) == day) return@withLock null
            val candidate = "$accountId:$day"
            if (inFlightKey == candidate) return@withLock null
            inFlightKey = candidate
            Triple(now, day, epoch)
        } ?: return
        timestamp = shouldProceed.first
        today = shouldProceed.second
        capturedEpoch = shouldProceed.third
        key = "$accountId:$today"

        try {
            val allowed = try {
                fetchPreference(accountId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return
            }

            val stillValid = mutex.withLock {
                if (epoch != capturedEpoch || activeAccountId != accountId) return@withLock false
                crashReports?.onPreference(accountId, allowed)
                preferenceByAccount[accountId] = allowed
                if (!allowed) {
                    dayStore.setLastRecordedDay(accountId, null)
                    return@withLock false
                }
                dayStore.lastRecordedDay(accountId) != today
            }
            if (!stillValid || captureUrl == null) return

            val body = MobileTelemetryPayload.activeEventBody(config, accountId, timestamp) ?: return
            val delivered = try {
                sendEvent(captureUrl, body)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return
            }
            if (!delivered) return

            mutex.withLock {
                if (epoch == capturedEpoch && activeAccountId == accountId && preferenceByAccount[accountId] != false) {
                    dayStore.setLastRecordedDay(accountId, today)
                }
            }
        } finally {
            mutex.withLock {
                if (inFlightKey == key) inFlightKey = null
            }
        }
    }

    suspend fun applyPreference(accountId: String, enabled: Boolean) {
        mutex.withLock {
            epoch += 1
            inFlightKey = null
            crashReports?.onPreference(accountId, enabled)
            preferenceByAccount[accountId] = enabled
            if (!enabled) dayStore.setLastRecordedDay(accountId, null)
        }
    }

    suspend fun clear() {
        mutex.withLock {
            epoch += 1
            inFlightKey = null
            crashReports?.clearAccount()
            activeAccountId = null
            preferenceByAccount.clear()
            dayStore.clearAll()
        }
    }
}

/** Application-owned minimal telemetry honoring the unified account usage sharing toggle. */
class MobileTelemetry(
    context: Context,
    private val account: AccountController,
    private val scope: CoroutineScope,
) : DefaultLifecycleObserver {
    private val preferenceService = UsageSharingPreferenceService()
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .build()

    private val crashReports = openCrashReports(context) { account.authSnapshot()?.accountId }
    internal val hasCrashReports get() = crashReports != null

    private val coordinator = MobileTelemetryCoordinator(
        crashReports = crashReports,
        config = MobileTelemetryConfig(
            apiKey = BackendEnvironment.postHogKey,
            host = BackendEnvironment.postHogHost,
            appVersion = BuildConfig.VERSION_NAME,
            osVersion = Build.VERSION.RELEASE ?: "",
        ),
        dayStore = SharedPrefsTelemetryDayStore(context, BackendEnvironment.storageSuffix),
        fetchPreference = { accountId ->
            account.withVerifiedIdentity(accountId) { credential ->
                preferenceService.update(credential, null)
            }
        },
        sendEvent = { url, body ->
            withContext(Dispatchers.IO) {
                val request = Request.Builder()
                    .url(url)
                    .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                http.newCall(request).execute().use { response -> response.isSuccessful }
            }
        },
    )

    private var activeJob: Job? = null

    init {
        scope.launch {
            account.state.collectLatest { state ->
                val userId = if (state.verified) state.account?.id else null
                if (userId == null) {
                    activeJob?.cancel()
                    activeJob = null
                } else {
                    trigger(userId)
                }
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        crashReports?.onForeground(false)
    }

    override fun onStart(owner: LifecycleOwner) {
        crashReports?.onForeground(true)
        val state = account.state.value
        val userId = if (state.verified) state.account?.id else null
        if (userId != null) trigger(userId)
    }

    fun applyPreference(accountId: String, enabled: Boolean) {
        val current = account.state.value
        if (!current.verified || current.account?.id != accountId) return
        activeJob?.cancel()
        activeJob = scope.launch {
            coordinator.applyPreference(accountId, enabled)
            val state = account.state.value
            if (enabled && state.verified && state.account?.id == accountId) {
                coordinator.recordActiveIfAllowed(accountId)
            }
        }
    }

    fun clear() {
        activeJob?.cancel()
        activeJob = null
        scope.launch { coordinator.clear() }
    }

    private fun trigger(accountId: String) {
        activeJob?.cancel()
        activeJob = scope.launch { coordinator.recordActiveIfAllowed(accountId) }
    }
}
