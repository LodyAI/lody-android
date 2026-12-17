package app.lody.android.runtime.rust

import android.util.Log
import app.lody.android.today.TodayImageBox
import app.lody.android.today.TodayImageRef
import app.lody.android.today.TodayImageTransport
import app.lody.android.today.TodayNodeLink
import app.lody.android.today.TodayRichNative

/**
 * Today rich-node helpers backed by the UniFFI free functions `today_image_display_box_for` and
 * `today_node_link`. Both are pure; without the packaged `liblody_mobile_uniffi.so` they answer
 * `null` and the UI hides the dependent control.
 */
internal object UniFfiTodayRich : TodayRichNative {
    private const val TAG = "UniFfiTodayRich"

    override fun imageBox(image: TodayImageRef, available: Double, expanded: Boolean): TodayImageBox? {
        if (!UniFfiMobileClientFactory.isNativeLibraryAvailable()) return null
        return runCatching {
            val box = ReflectionUniFfiClient.todayImageDisplayBox(image.toBridge(), available, expanded)
            TodayImageBox(box.width, box.height, box.fullHeight, box.cropped)
        }.onFailure { Log.w(TAG, "todayImageDisplayBoxFor failed", it) }.getOrNull()
    }

    override fun nodeLink(
        workspaceId: String,
        userId: String,
        date: String,
        nodeId: String,
        labelText: String,
        webOrigin: String?,
        workspaceSlug: String?,
    ): TodayNodeLink? {
        if (!UniFfiMobileClientFactory.isNativeLibraryAvailable()) return null
        return runCatching {
            val link = ReflectionUniFfiClient.todayNodeLink(workspaceId, userId, date, nodeId, labelText, webOrigin, workspaceSlug)
            TodayNodeLink(link.lodyUrl, link.webUrl, link.plainText, link.markdown, link.html, link.label)
        }.onFailure { Log.w(TAG, "todayNodeLink failed", it) }.getOrNull()
    }
}

internal fun TodayImageRef.toBridge(): MobileTodayImage = MobileTodayImage(
    assetId = assetId,
    transport = if (transport == TodayImageTransport.Local) MobileTodayImageTransport.LOCAL else MobileTodayImageTransport.CLOUD,
    machineId = machineId,
    mime = mime,
    bytes = bytes,
    width = width,
    height = height,
    displayWidth = displayWidth,
    displayHeight = displayHeight,
    alt = alt,
    encrypted = encrypted,
)

internal fun MobileTodayImage.toToday(): TodayImageRef = TodayImageRef(
    assetId = assetId,
    transport = if (transport == MobileTodayImageTransport.LOCAL) TodayImageTransport.Local else TodayImageTransport.Cloud,
    machineId = machineId,
    mime = mime,
    bytes = bytes,
    width = width,
    height = height,
    displayWidth = displayWidth,
    displayHeight = displayHeight,
    alt = alt,
    encrypted = encrypted,
)
