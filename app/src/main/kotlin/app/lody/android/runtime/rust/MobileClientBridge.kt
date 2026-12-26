package app.lody.android.runtime.rust

import androidx.annotation.VisibleForTesting
import app.lody.android.BackendEnvironment
import java.lang.reflect.Constructor
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Pure-Kotlin mirror of UniFFI types from `lody-mobile-uniffi` (`uniffi.lody_mobile_uniffi`).
 *
 * Keeps `app` compiling cleanly in standalone CI even when the Rust `.so` and UniFFI bindings
 * have not been generated yet. When native `.so` + UniFFI bindings are generated via
 * `scripts/build-rust-android.sh`, [UniFfiMobileClientFactory] binds to them dynamically.
 */

data class MobileClientConfig(
    val serverId: String,
    val baseDataDir: String,
    val initialWorkspaceId: String? = null,
    val readOnlyOffline: Boolean = false,
    val instanceId: String = "",
    val userId: String? = null,
)

sealed interface MobileClientStatus {
    data object Stopped : MobileClientStatus
    data object Starting : MobileClientStatus
    data class Ready(val activeWorkspace: String?) : MobileClientStatus
    data object Suspended : MobileClientStatus
    data class Degraded(val reason: String) : MobileClientStatus
}

sealed interface MobileWorkspaceSecurityMode {
    data object Unknown : MobileWorkspaceSecurityMode
    data object Plaintext : MobileWorkspaceSecurityMode
    data class Encrypted(val genesisHash: String) : MobileWorkspaceSecurityMode
}

sealed interface MobileE2eeState {
    data class Plaintext(val workspaceId: String) : MobileE2eeState
    data class Revoked(val workspaceId: String, val reason: String, val pendingWipe: Boolean) : MobileE2eeState
    data class WaitingForKeys(val workspaceId: String, val epoch: Int?, val sealingHeld: Boolean) : MobileE2eeState
    data class Locked(val workspaceId: String) : MobileE2eeState
    data class Unlocked(val workspaceId: String, val genesisHash: String) : MobileE2eeState
    data class Pairing(val workspaceId: String, val lookupId: String?) : MobileE2eeState
    data class PendingApproval(val workspaceId: String, val requestId: String?) : MobileE2eeState
    data class UpgradeBlocked(val workspaceId: String, val requiredAtMs: Long?, val reason: String) : MobileE2eeState
    data class PinRejected(val workspaceId: String, val reason: String) : MobileE2eeState
}

sealed interface MobileCatalogEvent {
    data class WorkspaceAttached(val workspaceId: String, val securityMode: MobileWorkspaceSecurityMode) : MobileCatalogEvent
    data class WorkspaceDetached(val workspaceId: String) : MobileCatalogEvent
    data class SessionListUpdated(val workspaceId: String) : MobileCatalogEvent
}

sealed interface MobileSessionEvent {
    data class ActivityChanged(val workspaceId: String, val sessionId: String, val state: String) : MobileSessionEvent
    data class HistoryAppended(val workspaceId: String, val sessionId: String, val revision: Long) : MobileSessionEvent
}

sealed interface MobileClientEventKind {
    data class Runtime(val eventJson: String) : MobileClientEventKind
    data class Catalog(val event: MobileCatalogEvent) : MobileClientEventKind
    data class Session(val event: MobileSessionEvent) : MobileClientEventKind
    data class E2ee(val state: MobileE2eeState) : MobileClientEventKind
    data class Status(val status: MobileClientStatus) : MobileClientEventKind
}

data class MobileClientEvent(
    val seq: Long,
    val timestampMs: Long,
    val kind: MobileClientEventKind,
)

data class MobileOpenedDoc(
    val handleId: String,
    val snapshotBytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is MobileOpenedDoc && handleId == other.handleId && snapshotBytes.contentEquals(other.snapshotBytes))

    override fun hashCode(): Int = 31 * handleId.hashCode() + snapshotBytes.contentHashCode()
}

data class MobileExternalDocUpdate(
    val handleId: String,
    val updateBytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is MobileExternalDocUpdate && handleId == other.handleId && updateBytes.contentEquals(other.updateBytes))

    override fun hashCode(): Int = 31 * handleId.hashCode() + updateBytes.contentHashCode()
}

enum class MobileTodayTodoState {
    TODO,
    DONE,
}

enum class MobileTodaySetTodoState {
    TODO,
    DONE,
    NONE,
}

enum class MobileTodaySyncState {
    IDLE,
    SYNCING,
    LIVE,
    OFFLINE,
}

enum class MobileTodayPasteKind {
    PAGE_START,
    PAGE_END,
    AFTER,
    TEXT,
}

data class MobileTodayMention(
    val start: Int,
    val kind: String,
    val id: String,
)

data class MobileTodayRow(
    val id: String,
    val parentId: String?,
    val depth: Int,
    val text: String,
    val mentions: List<MobileTodayMention>,
    val collapsed: Boolean,
    val hasChildren: Boolean,
    val descendantCount: Int,
    val todo: MobileTodayTodoState?,
    val kind: MobileTodayNodeKind = MobileTodayNodeKind.TEXT,
    val lang: String? = null,
    val image: MobileTodayImage? = null,
    val table: MobileTodayTable? = null,
)

enum class MobileTodayTableAlign {
    LEFT,
    CENTER,
    RIGHT,
}

/** Mirrors UniFFI `MobileTodayTable`: plain-text cells (`|` unescaped, `<br>` as newlines). */
data class MobileTodayTable(
    val header: List<String>,
    val align: List<MobileTodayTableAlign?>,
    val rows: List<List<String>>,
)

data class MobileTodayThumbHashImage(val width: Int, val height: Int, val rgba: ByteArray)

enum class MobileTodayNodeKind {
    TEXT,
    CODE,
    TABLE,
}

enum class MobileTodayImageTransport {
    CLOUD,
    LOCAL,
}

/** Mirrors UniFFI `MobileTodayImage` (Today rich nodes §1); `encrypted` hides the manifest. */
data class MobileTodayImage(
    val assetId: String,
    val transport: MobileTodayImageTransport,
    val machineId: String?,
    val mime: String,
    val bytes: Long,
    val width: Long,
    val height: Long,
    val displayWidth: Double?,
    val displayHeight: Double?,
    val alt: String?,
    val encrypted: Boolean,
    val thumbhash: String? = null,
)

data class MobileTodayImageBox(val width: Int, val height: Int, val fullHeight: Int, val cropped: Boolean)

data class MobileTodayNodeLink(
    val lodyUrl: String,
    val webUrl: String?,
    val plainText: String,
    val markdown: String,
    val html: String,
    val label: String,
)

sealed interface MobileTodayFocusIntent {
    data class Caret(val nodeId: String, val offset: Int?, val toEnd: Boolean) : MobileTodayFocusIntent
    data class BlockSelect(val nodeIds: List<String>) : MobileTodayFocusIntent
}

data class MobileTodayBreadcrumb(
    val id: String,
    val text: String,
    val mentions: List<MobileTodayMention>,
)

data class MobileTodayPageSnapshotPayload(
    val workspaceId: String,
    val userId: String,
    val date: String,
    val visible: List<MobileTodayRow>,
    val isEmpty: Boolean,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val syncState: MobileTodaySyncState,
    val revision: Long,
    val focusIntent: MobileTodayFocusIntent?,
    val snapshotBase64: String?,
)

data class MobileTodaySubtreePayload(
    val workspaceId: String,
    val userId: String,
    val date: String,
    val rootId: String,
    val exists: Boolean,
    val root: MobileTodayRow?,
    val breadcrumbs: List<MobileTodayBreadcrumb>,
    val visible: List<MobileTodayRow>,
    val isEmpty: Boolean,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val syncState: MobileTodaySyncState,
    val revision: Long,
)

data class MobileTodayListDatesResult(
    val workspaceId: String,
    val userId: String,
    val dates: List<String>,
)

data class MobileTodayDatesChangedEvent(
    val workspaceId: String,
    val userId: String,
)

sealed interface MobileTodayCommand {
    data class SetSelection(
        val nodeId: String,
        val anchor: Int?,
        val focus: Int?,
        val blockSelect: List<String>?,
    ) : MobileTodayCommand

    data class EditText(
        val nodeId: String,
        val text: String,
        val mentions: List<MobileTodayMention>,
        val caretOffset: Int?,
    ) : MobileTodayCommand

    data class InsertFirst(val text: String, val parentId: String?) : MobileTodayCommand
    data class Split(val nodeId: String, val offset: Int, val intoChildren: Boolean?) : MobileTodayCommand
    data class EnterOnEmpty(val nodeId: String, val within: String?) : MobileTodayCommand
    data class MergeWithPrevious(val nodeId: String, val within: String?) : MobileTodayCommand
    data class MergeWithNext(val nodeId: String, val within: String?) : MobileTodayCommand
    data class Indent(val ids: List<String>) : MobileTodayCommand
    data class Outdent(val ids: List<String>, val within: String?) : MobileTodayCommand
    data class MoveUp(val ids: List<String>) : MobileTodayCommand
    data class MoveDown(val ids: List<String>) : MobileTodayCommand
    data class MoveTo(val ids: List<String>, val parentId: String?, val index: Int) : MobileTodayCommand
    data class MoveAcross(
        val ids: List<String>,
        val targetDate: String,
        val parentId: String?,
        val index: Int?,
        val within: String?,
    ) : MobileTodayCommand

    data class CycleTodo(val ids: List<String>) : MobileTodayCommand
    data class SetTodo(val ids: List<String>, val state: MobileTodaySetTodoState) : MobileTodayCommand
    data class SetCollapsed(val nodeId: String, val collapsed: Boolean) : MobileTodayCommand
    data class DeleteNodes(val ids: List<String>, val within: String?) : MobileTodayCommand
    data class InsertMention(
        val nodeId: String,
        val offset: Int,
        val deleteCount: Int,
        val kind: String,
        val id: String,
    ) : MobileTodayCommand

    data class InsertMentionNode(
        val parentId: String?,
        val index: Int,
        val kind: String,
        val id: String,
    ) : MobileTodayCommand

    data class ConvertToMention(
        val nodeId: String,
        val kind: String,
        val id: String,
        val expectedText: String,
        val expectedMentions: List<MobileTodayMention>,
    ) : MobileTodayCommand

    data class PasteText(
        val positionKind: MobileTodayPasteKind,
        val nodeId: String?,
        val offset: Int?,
        val text: String,
    ) : MobileTodayCommand

    data class PasteFragments(
        val positionKind: MobileTodayPasteKind,
        val nodeId: String?,
        val offset: Int?,
        val fragmentsJson: String,
    ) : MobileTodayCommand

    data object Undo : MobileTodayCommand
    data object Redo : MobileTodayCommand
}

data class MobileTodayCommandResult(
    val changed: Boolean,
    val page: MobileTodayPageSnapshotPayload,
    val otherPage: MobileTodayPageSnapshotPayload?,
)

data class MobileTodayExtractResult(
    val fragmentsJson: String,
    val markdown: String,
    val markdownWithAncestors: String?,
)

data class MobileTodayAppendSessionResult(
    val nodeId: String,
    val snapshotBase64: String?,
)

sealed interface MobileTodayEvent {
    data class TodayPageUpdated(val payload: MobileTodayPageSnapshotPayload) : MobileTodayEvent
    data class TodayDatesChanged(val event: MobileTodayDatesChangedEvent) : MobileTodayEvent
}

fun interface MobileTodayEventListener {
    fun onTodayEvent(event: MobileTodayEvent)
}

class MobileClientException(
    val code: String,
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

interface MobileAuthBridge {
    fun currentAuthToken(serverId: String): String?
}

interface MobileKekCustodyBridge {
    fun wrapKek(namespace: String, keyId: String, plaintextKek: ByteArray): ByteArray
    fun unwrapKek(namespace: String, keyId: String, wrappedKek: ByteArray): ByteArray
    fun deleteKek(namespace: String, keyId: String)
}

interface MobilePasskeyBridge {
    fun createCredential(challenge: ByteArray, rpId: String, userId: String): ByteArray
    fun getAssertion(challenge: ByteArray, rpId: String, allowCredentialIds: List<ByteArray>): ByteArray
}

interface MobileEventListener {
    fun onClientEvent(event: MobileClientEvent)
    fun onExternalDocUpdate(update: MobileExternalDocUpdate)
}

/** Facade over UniFFI's `MobileLodyClient` handle, enabling deterministic JVM unit tests without `.so`. */
interface NativeLodyClient {
    fun start(
        authBridge: MobileAuthBridge,
        kekCustody: MobileKekCustodyBridge?,
        passkeyBridge: MobilePasskeyBridge?,
        eventListener: MobileEventListener,
    )

    fun setActive(active: Boolean)
    fun suspend(drainTimeoutMs: Long)
    fun resume()
    fun trimMemory()
    fun stop()
    fun executeJson(commandJson: String): String
    fun refreshE2eeAttachmentToken(workspaceId: String, forceRefresh: Boolean): String =
        throw MobileClientException("capability_unavailable", "refreshE2eeAttachmentToken not available")
    fun runtimeCall(method: String, paramsJson: String): String =
        throw UnsupportedOperationException("Runtime call unavailable")
    fun openExternalDoc(workspaceId: String, docId: String): MobileOpenedDoc
    fun applyExternalDocUpdate(handleId: String, updateBytes: ByteArray)
    fun closeExternalDoc(handleId: String)
    fun status(): MobileClientStatus
    fun isActive(): Boolean
    fun verifyPlaintextWorkspace(workspaceId: String)
    fun setWorkspaceReadOnlyFor(workspaceId: String, readOnly: Boolean) {
        if (readOnly) throw MobileClientException("capability_unavailable", "Read-only workspace policy unavailable")
    }

    fun serverId(): String = ""
    fun officialCloudServerId(): String = ""
    fun baseDataDir(): String = ""

    fun setTodayEventListener(listener: MobileTodayEventListener?) {}

    fun todayListDates(workspaceId: String, userId: String): MobileTodayListDatesResult =
        throw MobileClientException("capability_unavailable", "todayListDates not available")

    fun todayOpenPage(
        workspaceId: String,
        userId: String,
        date: String,
        cachedSnapshotBase64: String?,
    ): MobileTodayPageSnapshotPayload =
        throw MobileClientException("capability_unavailable", "todayOpenPage not available")

    fun todayClosePage(workspaceId: String, userId: String, date: String) {}

    fun todayCloseAll() {}

    fun todayGetSubtree(
        workspaceId: String,
        userId: String,
        date: String,
        rootId: String,
    ): MobileTodaySubtreePayload =
        throw MobileClientException("capability_unavailable", "todayGetSubtree not available")

    fun todayCommand(
        workspaceId: String,
        userId: String,
        date: String,
        command: MobileTodayCommand,
    ): MobileTodayCommandResult =
        throw MobileClientException("capability_unavailable", "todayCommand not available")

    fun todayExtract(
        workspaceId: String,
        userId: String,
        date: String,
        ids: List<String>,
        includeAncestors: Boolean,
    ): MobileTodayExtractResult =
        throw MobileClientException("capability_unavailable", "todayExtract not available")

    fun todayAppendSession(
        workspaceId: String,
        userId: String,
        date: String,
        sessionId: String,
        cachedSnapshotBase64: String?,
    ): MobileTodayAppendSessionResult =
        throw MobileClientException("capability_unavailable", "todayAppendSession not available")

    /** The image of a node on an open page as a local file path (blocking: downloads on first use). */
    fun todayResolveImage(workspaceId: String, userId: String, date: String, nodeId: String): String =
        throw MobileClientException("capability_unavailable", "todayResolveImage not available")
}

fun interface NativeLodyClientFactory {
    fun create(config: MobileClientConfig): NativeLodyClient
}

/**
 * Default [NativeLodyClientFactory] loading `liblody_mobile_uniffi.so` and UniFFI-generated
 * classes via reflection when present, or failing cleanly when unavailable.
 */
internal object UniFfiMobileClientFactory : NativeLodyClientFactory {
    private const val UNIFFI_PKG = "uniffi.lody_mobile_uniffi"
    private const val NATIVE_LIB_NAME = "lody_mobile_uniffi"

    const val RUST_NATIVE_UNAVAILABLE_CODE = "rust_native_unavailable"
    const val RUST_NATIVE_UNAVAILABLE_MESSAGE =
        "Current build does not include the Rust encryption engine (liblody_mobile_uniffi.so), so encrypted workspaces cannot be opened."

    @Volatile
    private var nativeLibLoaded: Boolean? = null

    @VisibleForTesting
    internal var libraryLoadedOverride: Boolean? = null

    @VisibleForTesting
    internal var clientClassAvailableOverride: Boolean? = null

    fun isNativeLibraryAvailable(): Boolean {
        val loaded = libraryLoadedOverride ?: ensureLibraryLoaded()
        val hasClass = clientClassAvailableOverride ?: runCatching {
            Class.forName("$UNIFFI_PKG.MobileLodyClient")
            true
        }.getOrDefault(false)
        return loaded && hasClass
    }

    override fun create(config: MobileClientConfig): NativeLodyClient {
        if (!isNativeLibraryAvailable()) {
            throw app.lody.android.runtime.RuntimeException(
                app.lody.android.runtime.RuntimeFault(
                    code = RUST_NATIVE_UNAVAILABLE_CODE,
                    category = app.lody.android.runtime.RuntimeErrorCategory.UNSUPPORTED,
                ),
            )
        }
        return ReflectionUniFfiClient.create(config)
    }

    /** True once `System.loadLibrary` has been attempted in this process, whatever its outcome. */
    @VisibleForTesting
    internal val nativeLibraryProbed: Boolean
        get() = nativeLibLoaded != null

    @VisibleForTesting
    internal fun resetProbeForTests() {
        libraryLoadedOverride = null
        clientClassAvailableOverride = null
        nativeLibLoaded = null
    }

    private fun ensureLibraryLoaded(): Boolean {
        nativeLibLoaded?.let { return it }
        val loaded = try {
            System.loadLibrary(NATIVE_LIB_NAME)
            AndroidTls.initializeClients()
        } catch (_: Throwable) {
            false
        }
        nativeLibLoaded = loaded
        return loaded
    }
}

internal class ReflectionUniFfiClient private constructor(
    private val raw: Any,
    private val cls: Class<*>,
) : NativeLodyClient {

    override fun start(
        authBridge: MobileAuthBridge,
        kekCustody: MobileKekCustodyBridge?,
        passkeyBridge: MobilePasskeyBridge?,
        eventListener: MobileEventListener,
    ) {
        val authCls = Class.forName("$UNIFFI_PKG.MobileAuthBridge")
        val kekCls = Class.forName("$UNIFFI_PKG.MobileKekCustodyBridge")
        val passkeyCls = Class.forName("$UNIFFI_PKG.MobilePasskeyBridge")
        val listenerCls = Class.forName("$UNIFFI_PKG.MobileEventListener")

        val authProxy = Proxy.newProxyInstance(authCls.classLoader, arrayOf(authCls)) { _, method, args ->
            runCallback {
                if (method.name == "currentAuthToken") authBridge.currentAuthToken(args[0] as String) else null
            }
        }
        val kekProxy = kekCustody?.let { bridge ->
            Proxy.newProxyInstance(kekCls.classLoader, arrayOf(kekCls)) { _, method, args ->
                runCallback {
                    when (method.name) {
                        "wrapKek" -> bridge.wrapKek(args[0] as String, args[1] as String, args[2] as ByteArray)
                        "unwrapKek" -> bridge.unwrapKek(args[0] as String, args[1] as String, args[2] as ByteArray)
                        "deleteKek" -> {
                            bridge.deleteKek(args[0] as String, args[1] as String)
                            Unit
                        }
                        else -> null
                    }
                }
            }
        }
        val passkeyProxy = passkeyBridge?.let { bridge ->
            Proxy.newProxyInstance(passkeyCls.classLoader, arrayOf(passkeyCls)) { _, method, args ->
                runCallback {
                    when (method.name) {
                        "createCredential" -> bridge.createCredential(args[0] as ByteArray, args[1] as String, args[2] as String)
                        "getAssertion" -> {
                            @Suppress("UNCHECKED_CAST")
                            bridge.getAssertion(args[0] as ByteArray, args[1] as String, args[2] as List<ByteArray>)
                        }
                        else -> null
                    }
                }
            }
        }
        val listenerProxy = Proxy.newProxyInstance(listenerCls.classLoader, arrayOf(listenerCls)) { _, method, args ->
            when (method.name) {
                "onClientEvent" -> eventListener.onClientEvent(convertClientEvent(args[0]))
                "onExternalDocUpdate" -> eventListener.onExternalDocUpdate(convertDocUpdate(args[0]))
            }
            Unit
        }

        val startMethod = findMethod(cls, "start", 4)
        invokeOrThrow { startMethod.invoke(raw, authProxy, kekProxy, passkeyProxy, listenerProxy) }
    }

    override fun setActive(active: Boolean) {
        invokeOrThrow { findMethod(cls, "setActive", 1).invoke(raw, active) }
    }

    override fun suspend(drainTimeoutMs: Long) {
        val m = findOptionalMethod(cls, "suspend", 1)
            ?: throw MobileClientException("capability_unavailable", "suspend method not exported")
        invokeOrThrow { m.invoke(raw, coerceValue(drainTimeoutMs, m.parameterTypes[0])) }
    }

    override fun resume() {
        invokeOrThrow { findMethod(cls, "resume", 0).invoke(raw) }
    }

    override fun trimMemory() {
        val m = findOptionalMethod(cls, "trimMemory", 0)
            ?: findOptionalMethod(cls, "trim_memory", 0)
            ?: throw MobileClientException("capability_unavailable", "trimMemory method not exported")
        invokeOrThrow { m.invoke(raw) }
    }

    override fun stop() {
        invokeOrThrow { findMethod(cls, "stop", 0).invoke(raw) }
    }

    override fun runtimeCall(method: String, paramsJson: String): String =
        invokeOrThrow { findMethod(cls, "runtimeCall", 2).invoke(raw, method, paramsJson) as String }

    override fun executeJson(commandJson: String): String =
        invokeOrThrow { findMethod(cls, "executeJson", 1).invoke(raw, commandJson) as String }

    override fun refreshE2eeAttachmentToken(workspaceId: String, forceRefresh: Boolean): String =
        invokeOrThrow { findMethod(cls, "refreshE2eeAttachmentToken", 2).invoke(raw, workspaceId, forceRefresh) as String }

    override fun openExternalDoc(workspaceId: String, docId: String): MobileOpenedDoc {
        val result = invokeOrThrow { findMethod(cls, "openExternalDoc", 2).invoke(raw, workspaceId, docId) }!!
        return MobileOpenedDoc(
            handleId = propReq(result, "handleId") as String,
            snapshotBytes = propReq(result, "snapshotBytes") as ByteArray,
        )
    }

    override fun applyExternalDocUpdate(handleId: String, updateBytes: ByteArray) {
        invokeOrThrow { findMethod(cls, "applyExternalDocUpdate", 2).invoke(raw, handleId, updateBytes) }
    }

    override fun closeExternalDoc(handleId: String) {
        invokeOrThrow { findMethod(cls, "closeExternalDoc", 1).invoke(raw, handleId) }
    }

    override fun status(): MobileClientStatus =
        convertClientStatus(invokeOrThrow { findMethod(cls, "status", 0).invoke(raw) })

    override fun isActive(): Boolean =
        invokeOrThrow { findMethod(cls, "isActive", 0).invoke(raw) as Boolean }

    override fun setWorkspaceReadOnlyFor(workspaceId: String, readOnly: Boolean) {
        invokeOrThrow { findMethod(cls, "setWorkspaceReadOnlyFor", 2).invoke(raw, workspaceId, readOnly) }
    }

    override fun verifyPlaintextWorkspace(workspaceId: String) {
        invokeOrThrow { findMethod(cls, "verifyPlaintextWorkspace", 1).invoke(raw, workspaceId) }
    }

    override fun serverId(): String =
        invokeOrThrow { findMethod(cls, "serverId", 0).invoke(raw) as String }

    override fun officialCloudServerId(): String =
        invokeOrThrow { findMethod(cls, "officialCloudServerId", 0).invoke(raw) as String }

    override fun baseDataDir(): String =
        invokeOrThrow { findMethod(cls, "baseDataDir", 0).invoke(raw) as String }

    override fun setTodayEventListener(listener: MobileTodayEventListener?) {
        val m = findMethod(cls, "setTodayEventListener", 1)
        val proxy = listener?.let { target ->
            val listenerCls = Class.forName("$UNIFFI_PKG.MobileTodayEventListener")
            Proxy.newProxyInstance(listenerCls.classLoader, arrayOf(listenerCls)) { _, method, args ->
                if (method.name == "onTodayEvent" && args != null && args.isNotEmpty()) {
                    target.onTodayEvent(convertTodayEvent(args[0]))
                }
                Unit
            }
        }
        invokeOrThrow { m.invoke(raw, proxy) }
    }

    override fun todayListDates(workspaceId: String, userId: String): MobileTodayListDatesResult {
        val rawResult = invokeOrThrow { findMethod(cls, "todayListDates", 2).invoke(raw, workspaceId, userId) }!!
        return MobileTodayListDatesResult(
            workspaceId = propReq(rawResult, "workspaceId") as String,
            userId = propReq(rawResult, "userId") as String,
            dates = (propReq(rawResult, "dates") as List<*>).map { it as String },
        )
    }

    override fun todayOpenPage(
        workspaceId: String,
        userId: String,
        date: String,
        cachedSnapshotBase64: String?,
    ): MobileTodayPageSnapshotPayload {
        val rawResult = invokeOrThrow {
            findMethod(cls, "todayOpenPage", 4).invoke(raw, workspaceId, userId, date, cachedSnapshotBase64)
        }!!
        return convertTodayPageSnapshot(rawResult)
    }

    override fun todayClosePage(workspaceId: String, userId: String, date: String) {
        invokeOrThrow { findMethod(cls, "todayClosePage", 3).invoke(raw, workspaceId, userId, date) }
    }

    override fun todayCloseAll() {
        invokeOrThrow { findMethod(cls, "todayCloseAll", 0).invoke(raw) }
    }

    override fun todayGetSubtree(
        workspaceId: String,
        userId: String,
        date: String,
        rootId: String,
    ): MobileTodaySubtreePayload {
        val rawResult = invokeOrThrow {
            findMethod(cls, "todayGetSubtree", 4).invoke(raw, workspaceId, userId, date, rootId)
        }!!
        return convertTodaySubtree(rawResult)
    }

    override fun todayCommand(
        workspaceId: String,
        userId: String,
        date: String,
        command: MobileTodayCommand,
    ): MobileTodayCommandResult {
        val nativeCmd = toNativeTodayCommand(command)
        val rawResult = invokeOrThrow {
            findMethod(cls, "todayCommand", 4).invoke(raw, workspaceId, userId, date, nativeCmd)
        }!!
        return MobileTodayCommandResult(
            changed = propReq(rawResult, "changed") as Boolean,
            page = convertTodayPageSnapshot(propReq(rawResult, "page")),
            otherPage = prop(rawResult, "otherPage")?.let(::convertTodayPageSnapshot),
        )
    }

    override fun todayExtract(
        workspaceId: String,
        userId: String,
        date: String,
        ids: List<String>,
        includeAncestors: Boolean,
    ): MobileTodayExtractResult {
        val rawResult = invokeOrThrow {
            findMethod(cls, "todayExtract", 5).invoke(raw, workspaceId, userId, date, ids, includeAncestors)
        }!!
        return MobileTodayExtractResult(
            fragmentsJson = propReq(rawResult, "fragmentsJson") as String,
            markdown = propReq(rawResult, "markdown") as String,
            markdownWithAncestors = prop(rawResult, "markdownWithAncestors") as? String,
        )
    }

    override fun todayAppendSession(
        workspaceId: String,
        userId: String,
        date: String,
        sessionId: String,
        cachedSnapshotBase64: String?,
    ): MobileTodayAppendSessionResult {
        val rawResult = invokeOrThrow {
            findMethod(cls, "todayAppendSession", 5).invoke(raw, workspaceId, userId, date, sessionId, cachedSnapshotBase64)
        }!!
        return MobileTodayAppendSessionResult(
            nodeId = propReq(rawResult, "nodeId") as String,
            snapshotBase64 = prop(rawResult, "snapshotBase64") as? String,
        )
    }

    override fun todayResolveImage(workspaceId: String, userId: String, date: String, nodeId: String): String =
        invokeOrThrow {
            findMethod(cls, "todayResolveImage", 4).invoke(raw, workspaceId, userId, date, nodeId) as String
        }

    private fun <T> runCallback(block: () -> T): T {
        try {
            return block()
        } catch (err: MobileClientException) {
            throw toNativeException(err.code, err.message, err)
        }
    }

    private fun toNativeException(code: String, message: String, cause: Throwable?): Throwable {
        return try {
            val failedCls = Class.forName("$UNIFFI_PKG.MobileClientException\$Failed")
            val ctor = failedCls.getConstructor(String::class.java, String::class.java)
            (ctor.newInstance(code, message) as Throwable).apply {
                if (cause != null && this.cause == null) {
                    runCatching { initCause(cause) }
                }
            }
        } catch (_: Throwable) {
            cause ?: MobileClientException(code, message)
        }
    }

    private inline fun <T> invokeOrThrow(block: () -> T): T {
        try {
            return block()
        } catch (e: InvocationTargetException) {
            val target = e.targetException ?: e
            throw translateNativeException(target)
        }
    }

    private fun translateNativeException(target: Throwable): Throwable {
        if (target is MobileClientException) return target
        val code = runCatching { prop(target, "code") as? String }.getOrNull()
        val detail = runCatching { prop(target, "detail") as? String }.getOrNull()
        if (code != null) {
            return MobileClientException(code, detail ?: target.message.orEmpty(), target)
        }
        return target
    }

    companion object {
        private const val UNIFFI_PKG = "uniffi.lody_mobile_uniffi"

        fun create(config: MobileClientConfig): ReflectionUniFfiClient {
            val clientCls = Class.forName("$UNIFFI_PKG.MobileLodyClient")
            // The bare client has no production port. Start detached so a persisted mode
            // cannot select a workspace before the host verifies this account's pin.
            val cfgCls = Class.forName("$UNIFFI_PKG.MobileProductionConfig")
            val cfg = construct(
                cfgCls,
                listOf(
                    config.serverId, config.baseDataDir, null, config.readOnlyOffline,
                    config.instanceId, BackendEnvironment.convex, BackendEnvironment.site,
                    BackendEnvironment.worker.ifBlank { null }, requireNotNull(config.userId),
                ),
            )
            val rawClient = try {
                topLevel("openMobileLodyClientProduction", 1).invoke(null, cfg)!!
            } catch (e: InvocationTargetException) {
                val target = e.targetException ?: e
                val code = runCatching { prop(target, "code") as? String }.getOrNull()
                if (code != null) throw MobileClientException(code, target.message.orEmpty(), target)
                throw target
            }
            return ReflectionUniFfiClient(rawClient, clientCls)
        }

        private fun findOptionalMethod(cls: Class<*>, baseName: String, paramCount: Int): Method? =
            cls.methods.firstOrNull {
                it.parameterCount == paramCount &&
                    (it.name == baseName || it.name.startsWith("$baseName-"))
            }

        private fun findMethod(cls: Class<*>, baseName: String, paramCount: Int): Method =
            findOptionalMethod(cls, baseName, paramCount)
                ?: throw MobileClientException("capability_unavailable", "Method $baseName/$paramCount not exported")

        private fun propReq(target: Any, name: String): Any =
            prop(target, name) ?: error("Unexpected null for property '$name' on ${target::class.java.name}")

        private fun prop(target: Any, name: String): Any? {
            val cap = name.replaceFirstChar { it.uppercaseChar() }
            val cls = target::class.java
            val getter = cls.methods.firstOrNull { m ->
                m.parameterCount == 0 && (
                    m.name == "get$cap" ||
                        m.name.startsWith("get$cap-") ||
                        m.name == name ||
                        m.name.startsWith("$name-")
                    )
            } ?: throw NoSuchMethodException("No getter for property '$name' on ${cls.name}")
            return getter.invoke(target)
        }

        private fun construct(cls: Class<*>, args: List<Any?>): Any {
            val exact = cls.constructors.firstOrNull { it.parameterCount == args.size }
            if (exact != null) {
                val coerced = args.mapIndexed { idx, value -> coerceValue(value, exact.parameterTypes[idx]) }
                return exact.newInstance(*coerced.toTypedArray())
            }
            val mangled = cls.constructors.firstOrNull { ctor ->
                ctor.parameterCount == args.size + 1 &&
                    ctor.parameterTypes.last().name == "kotlin.jvm.internal.DefaultConstructorMarker"
            } ?: error("No matching constructor (${args.size} args) on ${cls.name}")
            val coerced = args.mapIndexed { idx, value -> coerceValue(value, mangled.parameterTypes[idx]) } + null
            return mangled.newInstance(*coerced.toTypedArray())
        }

        private fun singletonOrConstruct(cls: Class<*>): Any =
            cls.fields.firstOrNull { it.name == "INSTANCE" }?.get(null) ?: construct(cls, emptyList())

        private fun coerceValue(value: Any?, targetType: Class<*>): Any? {
            if (value == null) return null
            return when {
                targetType == Int::class.javaPrimitiveType || targetType == Int::class.javaObjectType ->
                    value.asIntOrNull() ?: value
                targetType == Long::class.javaPrimitiveType || targetType == Long::class.javaObjectType ->
                    value.asLongOrNull() ?: value
                targetType == UInt::class.java ->
                    value.asIntOrNull()?.toUInt() ?: value
                targetType == ULong::class.java ->
                    value.asLongOrNull()?.toULong() ?: value
                targetType.isEnum && value is Enum<*> ->
                    targetType.enumConstants?.firstOrNull { (it as Enum<*>).name == value.name } ?: value
                else -> value
            }
        }

        private fun Any?.asIntOrNull(): Int? = when (this) {
            null -> null
            is Number -> toInt()
            is UInt -> toInt()
            is ULong -> toInt()
            else -> null
        }

        private fun Any?.asLongOrNull(): Long? = when (this) {
            null -> null
            is Number -> toLong()
            is UInt -> toLong()
            is ULong -> toLong()
            else -> null
        }

        private fun convertClientEvent(raw: Any?): MobileClientEvent {
            requireNotNull(raw) { "MobileClientEvent must not be null" }
            val seq = prop(raw, "seq").asLongOrNull() ?: 0L
            val timestampMs = prop(raw, "timestampMs").asLongOrNull() ?: 0L
            val kindRaw = prop(raw, "kind")!!
            val kind = when (kindRaw::class.java.simpleName) {
                "Runtime" -> MobileClientEventKind.Runtime(propReq(kindRaw, "eventJson") as String)
                "Catalog" -> MobileClientEventKind.Catalog(convertCatalogEvent(prop(kindRaw, "event")!!))
                "Session" -> MobileClientEventKind.Session(convertSessionEvent(prop(kindRaw, "event")!!))
                "E2ee" -> MobileClientEventKind.E2ee(convertE2eeState(prop(kindRaw, "state")!!))
                "Status" -> MobileClientEventKind.Status(convertClientStatus(prop(kindRaw, "status")!!))
                else -> MobileClientEventKind.Status(MobileClientStatus.Stopped)
            }
            return MobileClientEvent(seq = seq, timestampMs = timestampMs, kind = kind)
        }

        private fun convertCatalogEvent(raw: Any): MobileCatalogEvent = when (raw::class.java.simpleName) {
            "WorkspaceAttached" -> MobileCatalogEvent.WorkspaceAttached(
                workspaceId = prop(raw, "workspaceId") as String,
                securityMode = convertSecurityMode(prop(raw, "securityMode")!!),
            )
            "WorkspaceDetached" -> MobileCatalogEvent.WorkspaceDetached(prop(raw, "workspaceId") as String)
            "SessionListUpdated" -> MobileCatalogEvent.SessionListUpdated(prop(raw, "workspaceId") as String)
            else -> error("Unknown MobileCatalogEvent: ${raw::class.java.simpleName}")
        }

        private fun convertSessionEvent(raw: Any): MobileSessionEvent = when (raw::class.java.simpleName) {
            "ActivityChanged" -> MobileSessionEvent.ActivityChanged(
                workspaceId = prop(raw, "workspaceId") as String,
                sessionId = prop(raw, "sessionId") as String,
                state = prop(raw, "state") as String,
            )
            "HistoryAppended" -> MobileSessionEvent.HistoryAppended(
                workspaceId = prop(raw, "workspaceId") as String,
                sessionId = prop(raw, "sessionId") as String,
                revision = prop(raw, "revision").asLongOrNull() ?: 0L,
            )
            else -> error("Unknown MobileSessionEvent: ${raw::class.java.simpleName}")
        }

        private fun convertSecurityMode(raw: Any): MobileWorkspaceSecurityMode = when (raw::class.java.simpleName) {
            "Plaintext" -> MobileWorkspaceSecurityMode.Plaintext
            "Encrypted" -> MobileWorkspaceSecurityMode.Encrypted(prop(raw, "genesisHash") as String)
            else -> MobileWorkspaceSecurityMode.Unknown
        }

        internal fun convertE2eeState(raw: Any): MobileE2eeState {
            val wsId = prop(raw, "workspaceId") as String
            return when (val variant = raw::class.java.simpleName) {
                "Plaintext" -> MobileE2eeState.Plaintext(wsId)
                "PendingWipe", "Wiped" -> MobileE2eeState.Revoked(
                    wsId, propReq(raw, "wipedReason") as String, pendingWipe = variant == "PendingWipe",
                )
                "AwaitingApproval" -> MobileE2eeState.Pairing(wsId, propReq(raw, "channelId") as String)
                "AwaitingKeys", "SealingHeld" -> MobileE2eeState.WaitingForKeys(
                    wsId, prop(raw, "epoch").asIntOrNull(), sealingHeld = variant == "SealingHeld",
                )
                "UpgradeRequired" -> MobileE2eeState.UpgradeBlocked(wsId, null, propReq(raw, "upgradeRequired") as String)
                "LocalDataIncompatible" -> MobileE2eeState.UpgradeBlocked(wsId, null, propReq(raw, "reason") as String)
                "Locked" -> MobileE2eeState.Locked(wsId)
                "Unlocked" -> MobileE2eeState.Unlocked(wsId, prop(raw, "genesisHash") as String)
                "Pairing" -> MobileE2eeState.Pairing(wsId, prop(raw, "lookupId") as? String)
                "PendingApproval" -> MobileE2eeState.PendingApproval(wsId, prop(raw, "requestId") as? String)
                "UpgradeBlocked" -> MobileE2eeState.UpgradeBlocked(
                    workspaceId = wsId,
                    requiredAtMs = prop(raw, "requiredAtMs").asLongOrNull(),
                    reason = prop(raw, "reason") as String,
                )
                "PinRejected" -> MobileE2eeState.PinRejected(wsId, prop(raw, "reason") as String)
                else -> MobileE2eeState.Locked(wsId)
            }
        }

        private fun convertClientStatus(raw: Any?): MobileClientStatus {
            if (raw == null) return MobileClientStatus.Stopped
            return when (raw::class.java.simpleName) {
                "Starting" -> MobileClientStatus.Starting
                "Ready" -> MobileClientStatus.Ready(prop(raw, "activeWorkspace") as? String)
                "Suspended" -> MobileClientStatus.Suspended
                "Degraded" -> MobileClientStatus.Degraded(prop(raw, "reason") as String)
                else -> MobileClientStatus.Stopped
            }
        }

        private fun convertDocUpdate(raw: Any?): MobileExternalDocUpdate {
            requireNotNull(raw) { "MobileExternalDocUpdate must not be null" }
            return MobileExternalDocUpdate(
                handleId = prop(raw, "handleId") as String,
                updateBytes = prop(raw, "updateBytes") as ByteArray,
            )
        }

        private fun convertTodayEvent(raw: Any?): MobileTodayEvent {
            requireNotNull(raw) { "MobileTodayEvent must not be null" }
            return when (raw::class.java.simpleName) {
                "TodayPageUpdated" -> MobileTodayEvent.TodayPageUpdated(
                    convertTodayPageSnapshot(prop(raw, "payload")!!),
                )
                "TodayDatesChanged" -> {
                    val ev = prop(raw, "event")!!
                    MobileTodayEvent.TodayDatesChanged(
                        MobileTodayDatesChangedEvent(
                            workspaceId = prop(ev, "workspaceId") as String,
                            userId = prop(ev, "userId") as String,
                        ),
                    )
                }
                else -> error("Unknown MobileTodayEvent: ${raw::class.java.simpleName}")
            }
        }

        private fun convertTodayPageSnapshot(raw: Any): MobileTodayPageSnapshotPayload {
            @Suppress("UNCHECKED_CAST")
            val rows = (prop(raw, "visible") as List<Any>).map(::convertTodayRow)
            return MobileTodayPageSnapshotPayload(
                workspaceId = prop(raw, "workspaceId") as String,
                userId = prop(raw, "userId") as String,
                date = prop(raw, "date") as String,
                visible = rows,
                isEmpty = prop(raw, "isEmpty") as Boolean,
                canUndo = prop(raw, "canUndo") as Boolean,
                canRedo = prop(raw, "canRedo") as Boolean,
                syncState = convertTodaySyncState(prop(raw, "syncState")!!),
                revision = prop(raw, "revision").asLongOrNull() ?: 0L,
                focusIntent = prop(raw, "focusIntent")?.let(::convertTodayFocusIntent),
                snapshotBase64 = prop(raw, "snapshotBase64") as? String,
            )
        }

        private fun convertTodaySubtree(raw: Any): MobileTodaySubtreePayload {
            @Suppress("UNCHECKED_CAST")
            val breadcrumbs = (prop(raw, "breadcrumbs") as List<Any>).map(::convertTodayBreadcrumb)
            @Suppress("UNCHECKED_CAST")
            val visible = (prop(raw, "visible") as List<Any>).map(::convertTodayRow)
            return MobileTodaySubtreePayload(
                workspaceId = prop(raw, "workspaceId") as String,
                userId = prop(raw, "userId") as String,
                date = prop(raw, "date") as String,
                rootId = prop(raw, "rootId") as String,
                exists = prop(raw, "exists") as Boolean,
                root = prop(raw, "root")?.let(::convertTodayRow),
                breadcrumbs = breadcrumbs,
                visible = visible,
                isEmpty = prop(raw, "isEmpty") as Boolean,
                canUndo = prop(raw, "canUndo") as Boolean,
                canRedo = prop(raw, "canRedo") as Boolean,
                syncState = convertTodaySyncState(prop(raw, "syncState")!!),
                revision = prop(raw, "revision").asLongOrNull() ?: 0L,
            )
        }

        private fun convertTodayRow(raw: Any): MobileTodayRow {
            @Suppress("UNCHECKED_CAST")
            val mentions = (prop(raw, "mentions") as List<Any>).map(::convertTodayMention)
            val todoRaw = prop(raw, "todo") as? Enum<*>
            val todo = when (todoRaw?.name) {
                "TODO" -> MobileTodayTodoState.TODO
                "DONE" -> MobileTodayTodoState.DONE
                else -> null
            }
            return MobileTodayRow(
                id = prop(raw, "id") as String,
                parentId = prop(raw, "parentId") as? String,
                depth = prop(raw, "depth").asIntOrNull() ?: 0,
                text = prop(raw, "text") as String,
                mentions = mentions,
                collapsed = prop(raw, "collapsed") as Boolean,
                hasChildren = prop(raw, "hasChildren") as Boolean,
                descendantCount = prop(raw, "descendantCount").asIntOrNull() ?: 0,
                todo = todo,
                kind = when ((optionalProp(raw, "kind") as? Enum<*>)?.name) {
                    "CODE" -> MobileTodayNodeKind.CODE
                    "TABLE" -> MobileTodayNodeKind.TABLE
                    else -> MobileTodayNodeKind.TEXT
                },
                lang = optionalProp(raw, "lang") as? String,
                image = optionalProp(raw, "image")?.let(::convertTodayImage),
                table = optionalProp(raw, "table")?.let(::convertTodayTable),
            )
        }

        internal fun convertTodayImage(raw: Any): MobileTodayImage = MobileTodayImage(
            assetId = prop(raw, "assetId") as String,
            transport = if ((prop(raw, "transport") as Enum<*>).name == "LOCAL") {
                MobileTodayImageTransport.LOCAL
            } else {
                MobileTodayImageTransport.CLOUD
            },
            machineId = prop(raw, "machineId") as? String,
            mime = prop(raw, "mime") as String,
            bytes = prop(raw, "bytes").asLongOrNull() ?: 0L,
            width = prop(raw, "width").asLongOrNull() ?: 0L,
            height = prop(raw, "height").asLongOrNull() ?: 0L,
            displayWidth = (prop(raw, "displayWidth") as? Number)?.toDouble(),
            displayHeight = (prop(raw, "displayHeight") as? Number)?.toDouble(),
            alt = prop(raw, "alt") as? String,
            encrypted = prop(raw, "encrypted") as Boolean,
            thumbhash = optionalProp(raw, "thumbhash") as? String,
        )

        @Suppress("UNCHECKED_CAST")
        private fun convertTodayTable(raw: Any): MobileTodayTable = MobileTodayTable(
            header = prop(raw, "header") as List<String>,
            align = (prop(raw, "align") as List<Any?>).map { value ->
                when ((value as? Enum<*>)?.name) {
                    "LEFT" -> MobileTodayTableAlign.LEFT
                    "CENTER" -> MobileTodayTableAlign.CENTER
                    "RIGHT" -> MobileTodayTableAlign.RIGHT
                    else -> null
                }
            },
            rows = prop(raw, "rows") as List<List<String>>,
        )

        /** Native record for [image], for the UniFFI free functions that take one. */
        internal fun nativeTodayImage(image: MobileTodayImage): Any {
            val transportCls = Class.forName("$UNIFFI_PKG.MobileTodayImageTransport")
            val transport = transportCls.enumConstants!!.first { (it as Enum<*>).name == image.transport.name }
            return construct(
                Class.forName("$UNIFFI_PKG.MobileTodayImage"),
                listOf(
                    image.assetId, transport, image.machineId, image.mime, image.bytes, image.width, image.height,
                    image.displayWidth, image.displayHeight, image.alt, image.encrypted, image.thumbhash,
                ),
            )
        }

        private fun topLevel(name: String, paramCount: Int): Method =
            findMethod(Class.forName("$UNIFFI_PKG.Lody_mobile_uniffiKt"), name, paramCount)

        /** UniFFI `today_image_display_box_for`: `[width, height, fullHeight]` plus `cropped`. */
        internal fun todayImageDisplayBox(image: MobileTodayImage, available: Double, expanded: Boolean): MobileTodayImageBox {
            val box = try {
                topLevel("todayImageDisplayBoxFor", 3).invoke(null, nativeTodayImage(image), available, expanded)!!
            } catch (e: InvocationTargetException) {
                throw e.targetException ?: e
            }
            return MobileTodayImageBox(
                width = prop(box, "width").asIntOrNull() ?: 0,
                height = prop(box, "height").asIntOrNull() ?: 0,
                fullHeight = prop(box, "fullHeight").asIntOrNull() ?: 0,
                cropped = prop(box, "cropped") as Boolean,
            )
        }

        /** UniFFI `today_thumbhash_rgba`: a ≤ 32 px RGBA preview of a ThumbHash. */
        internal fun todayThumbhashRgba(hash: String): MobileTodayThumbHashImage {
            val image = try {
                topLevel("todayThumbhashRgba", 1).invoke(null, hash)!!
            } catch (e: InvocationTargetException) {
                val target = e.targetException ?: e
                val code = runCatching { prop(target, "code") as? String }.getOrNull()
                if (code != null) throw MobileClientException(code, target.message.orEmpty(), target)
                throw target
            }
            return MobileTodayThumbHashImage(
                width = prop(image, "width").asIntOrNull() ?: 0,
                height = prop(image, "height").asIntOrNull() ?: 0,
                rgba = prop(image, "rgba") as ByteArray,
            )
        }

        /** UniFFI `today_node_link`: the "Copy link" clipboard payload. */
        internal fun todayNodeLink(
            workspaceId: String,
            userId: String,
            date: String,
            nodeId: String,
            labelText: String,
            webOrigin: String?,
            workspaceSlug: String?,
        ): MobileTodayNodeLink {
            val link = try {
                topLevel("todayNodeLink", 7).invoke(null, workspaceId, userId, date, nodeId, labelText, webOrigin, workspaceSlug)!!
            } catch (e: InvocationTargetException) {
                val target = e.targetException ?: e
                val code = runCatching { prop(target, "code") as? String }.getOrNull()
                if (code != null) throw MobileClientException(code, target.message.orEmpty(), target)
                throw target
            }
            return MobileTodayNodeLink(
                lodyUrl = prop(link, "lodyUrl") as String,
                webUrl = prop(link, "webUrl") as? String,
                plainText = prop(link, "plainText") as String,
                markdown = prop(link, "markdown") as String,
                html = prop(link, "html") as String,
                label = prop(link, "label") as String,
            )
        }

        /** A property older bindings may lack; reads as `null` there. */
        private fun optionalProp(target: Any, name: String): Any? =
            try {
                prop(target, name)
            } catch (_: NoSuchMethodException) {
                null
            }

        private fun convertTodayBreadcrumb(raw: Any): MobileTodayBreadcrumb {
            @Suppress("UNCHECKED_CAST")
            val mentions = (prop(raw, "mentions") as List<Any>).map(::convertTodayMention)
            return MobileTodayBreadcrumb(
                id = prop(raw, "id") as String,
                text = prop(raw, "text") as String,
                mentions = mentions,
            )
        }

        private fun convertTodayMention(raw: Any): MobileTodayMention = MobileTodayMention(
            start = prop(raw, "start").asIntOrNull() ?: 0,
            kind = prop(raw, "kind") as String,
            id = prop(raw, "id") as String,
        )

        private fun convertTodaySyncState(raw: Any): MobileTodaySyncState = when ((raw as Enum<*>).name) {
            "IDLE" -> MobileTodaySyncState.IDLE
            "SYNCING" -> MobileTodaySyncState.SYNCING
            "LIVE" -> MobileTodaySyncState.LIVE
            "OFFLINE" -> MobileTodaySyncState.OFFLINE
            else -> MobileTodaySyncState.IDLE
        }

        private fun convertTodayFocusIntent(raw: Any): MobileTodayFocusIntent = when (raw::class.java.simpleName) {
            "Caret" -> MobileTodayFocusIntent.Caret(
                nodeId = prop(raw, "nodeId") as String,
                offset = prop(raw, "offset").asIntOrNull(),
                toEnd = prop(raw, "toEnd") as Boolean,
            )
            "BlockSelect" -> {
                @Suppress("UNCHECKED_CAST")
                MobileTodayFocusIntent.BlockSelect(prop(raw, "nodeIds") as List<String>)
            }
            else -> error("Unknown MobileTodayFocusIntent: ${raw::class.java.simpleName}")
        }

        private fun toNativeTodayCommand(cmd: MobileTodayCommand): Any {
            fun variantCls(name: String) = Class.forName("$UNIFFI_PKG.MobileTodayCommand\$$name")
            fun pasteKind(kind: MobileTodayPasteKind): Any {
                val cls = Class.forName("$UNIFFI_PKG.MobileTodayPasteKind")
                return cls.enumConstants?.first { (it as Enum<*>).name == kind.name }!!
            }
            fun setTodoState(state: MobileTodaySetTodoState): Any {
                val cls = Class.forName("$UNIFFI_PKG.MobileTodaySetTodoState")
                return cls.enumConstants?.first { (it as Enum<*>).name == state.name }!!
            }
            fun nativeMentions(mentions: List<MobileTodayMention>): List<Any> {
                val mCls = Class.forName("$UNIFFI_PKG.MobileTodayMention")
                return mentions.map { m -> construct(mCls, listOf(m.start, m.kind, m.id)) }
            }

            return when (cmd) {
                is MobileTodayCommand.SetSelection ->
                    construct(variantCls("SetSelection"), listOf(cmd.nodeId, cmd.anchor, cmd.focus, cmd.blockSelect))
                is MobileTodayCommand.EditText ->
                    construct(variantCls("EditText"), listOf(cmd.nodeId, cmd.text, nativeMentions(cmd.mentions), cmd.caretOffset))
                is MobileTodayCommand.InsertFirst ->
                    construct(variantCls("InsertFirst"), listOf(cmd.text, cmd.parentId))
                is MobileTodayCommand.Split ->
                    construct(variantCls("Split"), listOf(cmd.nodeId, cmd.offset, cmd.intoChildren))
                is MobileTodayCommand.EnterOnEmpty ->
                    construct(variantCls("EnterOnEmpty"), listOf(cmd.nodeId, cmd.within))
                is MobileTodayCommand.MergeWithPrevious ->
                    construct(variantCls("MergeWithPrevious"), listOf(cmd.nodeId, cmd.within))
                is MobileTodayCommand.MergeWithNext ->
                    construct(variantCls("MergeWithNext"), listOf(cmd.nodeId, cmd.within))
                is MobileTodayCommand.Indent ->
                    construct(variantCls("Indent"), listOf(cmd.ids))
                is MobileTodayCommand.Outdent ->
                    construct(variantCls("Outdent"), listOf(cmd.ids, cmd.within))
                is MobileTodayCommand.MoveUp ->
                    construct(variantCls("MoveUp"), listOf(cmd.ids))
                is MobileTodayCommand.MoveDown ->
                    construct(variantCls("MoveDown"), listOf(cmd.ids))
                is MobileTodayCommand.MoveTo ->
                    construct(variantCls("MoveTo"), listOf(cmd.ids, cmd.parentId, cmd.index))
                is MobileTodayCommand.MoveAcross ->
                    construct(variantCls("MoveAcross"), listOf(cmd.ids, cmd.targetDate, cmd.parentId, cmd.index, cmd.within))
                is MobileTodayCommand.CycleTodo ->
                    construct(variantCls("CycleTodo"), listOf(cmd.ids))
                is MobileTodayCommand.SetTodo ->
                    construct(variantCls("SetTodo"), listOf(cmd.ids, setTodoState(cmd.state)))
                is MobileTodayCommand.SetCollapsed ->
                    construct(variantCls("SetCollapsed"), listOf(cmd.nodeId, cmd.collapsed))
                is MobileTodayCommand.DeleteNodes ->
                    construct(variantCls("DeleteNodes"), listOf(cmd.ids, cmd.within))
                is MobileTodayCommand.InsertMention ->
                    construct(variantCls("InsertMention"), listOf(cmd.nodeId, cmd.offset, cmd.deleteCount, cmd.kind, cmd.id))
                is MobileTodayCommand.InsertMentionNode ->
                    construct(variantCls("InsertMentionNode"), listOf(cmd.parentId, cmd.index, cmd.kind, cmd.id))
                is MobileTodayCommand.ConvertToMention ->
                    construct(
                        variantCls("ConvertToMention"),
                        listOf(cmd.nodeId, cmd.kind, cmd.id, cmd.expectedText, nativeMentions(cmd.expectedMentions)),
                    )
                is MobileTodayCommand.PasteText ->
                    construct(variantCls("PasteText"), listOf(pasteKind(cmd.positionKind), cmd.nodeId, cmd.offset, cmd.text))
                is MobileTodayCommand.PasteFragments ->
                    construct(variantCls("PasteFragments"), listOf(pasteKind(cmd.positionKind), cmd.nodeId, cmd.offset, cmd.fragmentsJson))
                MobileTodayCommand.Undo -> singletonOrConstruct(variantCls("Undo"))
                MobileTodayCommand.Redo -> singletonOrConstruct(variantCls("Redo"))
            }
        }
    }
}
