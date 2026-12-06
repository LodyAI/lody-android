package app.lody.android.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.runtime.*
import kotlinx.coroutines.*

/** A device lifecycle call the computer refused; [code] is its error code, [detail] its message. */
class DevicePreviewFailure(val code: String, val detail: String? = null) : Exception(code)

private val DEFAULT_POLL_DELAYS_MS = longArrayOf(250L, 350L, 500L, 750L, 1_000L)

/**
 * One conversation's iOS Simulator or Android Emulator preview, hosted by [PreviewCache] so
 * switching conversations keeps it alive until [stop], eviction, or logout. Start / stop are never
 * retried; a newer action fences an older one's late reply.
 */
class DevicePreviewSession(
    val platform: DevicePlatform,
    private val call: suspend (DeviceCommand) -> DeviceControlReply,
    private val tasks: CoroutineScope,
    private val pollDelayMillis: Long? = null,
    private val onStopped: () -> Unit = {},
    private val onOperationChanged: () -> Unit = {},
) {
    var phase by mutableStateOf("closed"); private set
    var preview by mutableStateOf<DevicePreviewState?>(null); private set
    var name by mutableStateOf(""); private set
    var failure by mutableStateOf<DevicePreviewFailure?>(null); private set
    var devices by mutableStateOf<List<PreviewDevice>?>(null); private set
    var loading by mutableStateOf(false); private set
    var quality by mutableStateOf("balanced"); private set
    private var version = 0
    private var job: Job? = null

    val running: Boolean get() = phase != "closed" && phase != "failed"
    val connecting: Boolean get() = phase == "preparing" || phase == "booting" || phase == "connecting"
    val viewerUrl: String? get() = preview?.takeIf { phase == "ready" }?.viewerUrl

    /** Resumes an active preview immediately on `status` while listing devices concurrently. */
    fun open() {
        if (running || loading) return
        val token = ++version
        job?.cancel()
        loading = true; failure = null
        job = launchFenced(token, onFinally = { loading = false }) {
            val devicesJob = async<Result<List<PreviewDevice>>> {
                try { Result.success(request(DeviceCommand.Devices).devices.orEmpty()) }
                catch (c: CancellationException) { throw c }
                catch (e: Exception) { Result.failure(e) }
            }
            try {
                val reply = request(DeviceCommand.Status())
                if (token != version) { devicesJob.cancel(); return@launchFenced }
                val current = reply.preview?.takeIf { it.phase != "failed" && it.phase != "closed" }
                if (current != null) {
                    name = devices?.firstOrNull { it.id == current.deviceId }?.name ?: current.deviceId
                    apply(reply); loading = false
                    launch {
                        val list = devicesJob.await().getOrNull() ?: return@launch
                        if (token == version) { devices = list; list.firstOrNull { it.id == current.deviceId }?.let { name = it.name } }
                    }
                    polling(token)
                } else {
                    val list = devicesJob.await().getOrThrow()
                    if (token == version) { devices = list; preview = null; phase = "closed" }
                }
            } catch (e: Throwable) { devicesJob.cancel(); throw e }
        }
    }

    fun close() { version++; job?.cancel(); job = null; loading = false }
    fun refreshDevices() { if (!running) { phase = "closed"; preview = null; open() } }
    fun start(device: PreviewDevice) = start(device.id, device.name)

    fun changeQuality(next: String) {
        if (platform == DevicePlatform.ANDROID && next != quality) {
            quality = next; preview?.let { start(it.deviceId, name) }
        }
    }

    private fun start(deviceId: String, deviceName: String) {
        val token = ++version
        job?.cancel()
        if (preview != null) onOperationChanged()
        name = deviceName; preview = null; phase = "preparing"; failure = null; loading = false
        job = launchFenced(token) {
            val reply = request(DeviceCommand.Start(deviceId, quality.takeIf { platform == DevicePlatform.ANDROID }))
            if (token == version) { apply(reply); polling(token) }
        }
    }

    fun stop(shutdownDevice: Boolean = false, onFailure: (DevicePreviewFailure) -> Unit = {}) {
        val token = ++version
        job?.cancel(); job = null
        val operationId = preview?.operationId
        preview = null; phase = "closed"; failure = null; loading = operationId != null
        onStopped()
        if (operationId == null) { open(); return }
        tasks.launch {
            try { request(DeviceCommand.Stop(operationId, shutdownDevice)) }
            catch (c: CancellationException) { throw c }
            catch (e: Exception) { onFailure(asFailure(e)) }
            if (token == version) { loading = false; open() }
        }
    }

    private fun launchFenced(token: Int, onFinally: () -> Unit = {}, block: suspend CoroutineScope.() -> Unit) = tasks.launch {
        try { block() }
        catch (c: CancellationException) { throw c }
        catch (e: Exception) { if (token == version) { phase = "failed"; onStopped(); failure = asFailure(e) } }
        finally { if (token == version) onFinally() }
    }

    private suspend fun request(command: DeviceCommand) =
        call(command).also { if (!it.success) throw DevicePreviewFailure(it.error ?: "failed", it.message) }

    private fun apply(reply: DeviceControlReply) {
        preview?.operationId?.takeIf { it != reply.preview?.operationId }?.let { onOperationChanged() }
        preview = reply.preview; phase = reply.preview?.phase ?: "closed"
        if (!running) onStopped()
        if (phase == "failed") failure = DevicePreviewFailure("failed", reply.preview?.message)
    }

    private fun asFailure(e: Exception) =
        e as? DevicePreviewFailure ?: DevicePreviewFailure((e as? app.lody.android.runtime.RuntimeException)?.fault?.code ?: "failed")

    private suspend fun polling(token: Int) {
        repeat(180) { attempt ->
            val operationId = preview?.operationId
            if (token != version || !connecting || operationId == null) return
            delay(pollDelayMillis ?: DEFAULT_POLL_DELAYS_MS[attempt.coerceAtMost(DEFAULT_POLL_DELAYS_MS.lastIndex)])
            val reply = request(DeviceCommand.Status(operationId))
            if (token != version) return
            apply(reply)
        }
        if (token == version && connecting) throw DevicePreviewFailure("timeout")
    }
}
