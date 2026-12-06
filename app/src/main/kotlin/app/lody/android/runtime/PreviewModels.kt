package app.lody.android.runtime

import org.json.JSONObject

/** Remote preview models matching runtime `sessionPreview`, `iosSimulatorControl`, and `androidEmulatorControl`. */
data class BrowserPreview(val label: String, val active: Boolean)
enum class BrowserPreviewAction(val wire: String) { CREATE("create"), STATUS("status"), REVOKE("revoke") }
data class BrowserPreviewReply(val url: String? = null, val expiresAt: Long? = null, val active: Boolean? = null, val error: String? = null, val message: String? = null, val status: Int? = null)

enum class DevicePlatform(val method: String, val idField: String) {
    IOS("iosSimulatorControl", "udid"),
    ANDROID("androidEmulatorControl", "id"),
}

sealed interface DeviceCommand {
    data object Devices : DeviceCommand
    data class Start(val deviceId: String, val quality: String? = null) : DeviceCommand
    data class Status(val operationId: String? = null) : DeviceCommand
    data class Stop(val operationId: String, val shutdownDevice: Boolean = false) : DeviceCommand
}

data class PreviewDevice(
    val id: String, val name: String, val runtime: String, val deviceType: String, val state: String,
    val available: Boolean, val unavailableReason: String? = null, val occupancy: String = "available",
)
data class DevicePreviewState(
    val operationId: String, val deviceId: String, val phase: String, val transport: String,
    val viewerUrl: String? = null, val message: String? = null,
)
data class DeviceControlReply(
    val success: Boolean, val devices: List<PreviewDevice>? = null, val preview: DevicePreviewState? = null,
    val error: String? = null, val message: String? = null,
)

object PreviewJson {
    private val qualities = setOf("saver", "balanced", "clear")
    private val phases = setOf("preparing", "booting", "connecting", "ready", "closed", "failed")

    fun command(platform: DevicePlatform, command: DeviceCommand): JSONObject = when (command) {
        DeviceCommand.Devices -> JSONObject().put("action", "list")
        is DeviceCommand.Start -> JSONObject().put("action", "start").put(platform.idField, command.deviceId).apply {
            if (platform == DevicePlatform.ANDROID && command.quality in qualities) put("quality", command.quality)
        }
        is DeviceCommand.Status -> JSONObject().put("action", "status").apply { command.operationId?.let { put("operationId", it) } }
        is DeviceCommand.Stop -> JSONObject().put("action", "stop").put("operationId", command.operationId).apply {
            if (command.shutdownDevice) put("shutdownDevice", true)
        }
    }

    fun browser(json: JSONObject) = BrowserPreviewReply(
        url = json.text("url"),
        expiresAt = (json.opt("expiresAt") as? Number)?.toLong(),
        active = json.opt("active") as? Boolean,
        error = json.text("error"),
        message = json.text("message"),
        status = (json.opt("status") as? Number)?.toInt(),
    )

    /** Leniently drops malformed devices and previews missing required ids or valid phase. */
    fun reply(platform: DevicePlatform, json: JSONObject): DeviceControlReply {
        val devices = json.optJSONArray("devices")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val item = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = item.text(platform.idField) ?: return@mapNotNull null
                PreviewDevice(id, item.text("name") ?: id, item.optString("runtime"), item.optString("deviceType"), item.optString("state"),
                    item.optBoolean("available"), item.text("unavailableReason"), item.text("occupancy") ?: "available")
            }
        }
        val preview = json.optJSONObject("preview")?.let { item ->
            val opId = item.text("operationId") ?: return@let null
            val devId = item.text(platform.idField) ?: return@let null
            val phase = item.text("phase")?.takeIf { it in phases } ?: return@let null
            DevicePreviewState(opId, devId, phase, item.optString("transport"), item.text("viewerUrl"), item.text("message"))
        }
        return DeviceControlReply(json.optBoolean("success"), devices, preview, json.text("error"), json.text("message"))
    }

    fun summary(json: JSONObject?): BrowserPreview? = json?.text("label")?.let { BrowserPreview(it, json.optBoolean("active")) }
    private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotEmpty() }
}
