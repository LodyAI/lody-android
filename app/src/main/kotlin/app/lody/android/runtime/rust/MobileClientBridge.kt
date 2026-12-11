package app.lody.android.runtime.rust

import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeException
import app.lody.android.runtime.RuntimeFault

/**
 * Kotlin contract matching `apps/cli-rs/crates/lody-mobile-uniffi` (`#4148`, UniFFI 0.32.2).
 *
 * When `liblody_mobile_uniffi.so` and generated `uniffi.lody_mobile_uniffi` bindings are staged
 * via `scripts/build-rust-uniffi.sh`, [UniFfiMobileClientFactory] binds to them dynamically.
 * Without prebuilt `.so` binaries in git, the app still compiles and passes all tests cleanly,
 * failing closed with `rust_native_unavailable` if Rust runtime is invoked without `.so` artifacts.
 */
data class MobileClientConfig(
    val serverId: String,
    val baseDataDir: String,
    val initialWorkspaceId: String? = null,
    val readOnlyOffline: Boolean = false,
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
    val workspaceId: String,
    val docId: String,
    val snapshotBytes: ByteArray,
)

data class MobileExternalDocUpdate(
    val handleId: String,
    val workspaceId: String,
    val docId: String,
    val seq: Long,
    val updateBytes: ByteArray,
)

class MobileClientException(
    val code: String,
    override val message: String,
    cause: Throwable? = null,
) : Exception("$code: $message", cause)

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
    fun trimMemory(maxBytes: Long, maxRooms: Int)
    fun lock(workspaceId: String?, reason: String)
    fun stop()
    fun executeJson(commandJson: String): String
    fun openExternalDoc(workspaceId: String, docId: String): MobileOpenedDoc
    fun applyExternalDocUpdate(handleId: String, updateBytes: ByteArray)
    fun closeExternalDoc(handleId: String)
    fun status(): MobileClientStatus
    fun isActive(): Boolean
    fun verifyPlaintextWorkspace(workspaceId: String)
}

fun interface NativeLodyClientFactory {
    fun create(config: MobileClientConfig): NativeLodyClient
}

/**
 * Default [NativeLodyClientFactory] loading `liblody_mobile_uniffi.so` and UniFFI-generated
 * `uniffi.lody_mobile_uniffi` bindings when present; fails closed with `rust_native_unavailable`
 * when prebuilt Rust binaries are not staged.
 */
internal object UniFfiMobileClientFactory : NativeLodyClientFactory {
    private const val LIB_NAME = "lody_mobile_uniffi"
    private const val UNIFFI_PKG = "uniffi.lody_mobile_uniffi"

    @Volatile
    private var nativeLoaded: Boolean = false

    fun isNativeLibraryAvailable(): Boolean {
        if (!nativeLoaded) {
            try {
                System.loadLibrary(LIB_NAME)
                nativeLoaded = true
            } catch (_: UnsatisfiedLinkError) {
                return false
            } catch (_: SecurityException) {
                return false
            }
        }
        return runCatching {
            Class.forName("$UNIFFI_PKG.Lody_mobile_uniffiKt")
            true
        }.getOrDefault(false)
    }

    override fun create(config: MobileClientConfig): NativeLodyClient {
        if (!isNativeLibraryAvailable()) {
            throw RuntimeException(
                RuntimeFault("rust_native_unavailable", RuntimeErrorCategory.UNSUPPORTED),
            )
        }
        return ReflectionUniFfiClient.create(config)
    }
}

/**
 * Reflective bridge to UniFFI-generated Kotlin symbols in `uniffi.lody_mobile_uniffi` so the
 * Android build stays green without committing generated `.kt`/`.so` artifacts into git.
 */
private class ReflectionUniFfiClient(
    private val target: Any,
) : NativeLodyClient {
    private val cls = target.javaClass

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

        val authProxy = proxyFor(authCls) { name, args ->
            if (name == "currentAuthToken") authBridge.currentAuthToken(args!![0] as String) else null
        }
        val kekProxy = kekCustody?.let { bridge ->
            proxyFor(kekCls) { name, args ->
                when (name) {
                    "wrapKek" -> bridge.wrapKek(args!![0] as String, args[1] as String, args[2] as ByteArray)
                    "unwrapKek" -> bridge.unwrapKek(args!![0] as String, args[1] as String, args[2] as ByteArray)
                    "deleteKek" -> { bridge.deleteKek(args!![0] as String, args[1] as String); Unit }
                    else -> null
                }
            }
        }
        val passkeyProxy = passkeyBridge?.let { bridge ->
            proxyFor(passkeyCls) { name, args ->
                when (name) {
                    "createCredential" -> bridge.createCredential(args!![0] as ByteArray, args[1] as String, args[2] as String)
                    "getAssertion" -> {
                        @Suppress("UNCHECKED_CAST")
                        bridge.getAssertion(args!![0] as ByteArray, args[1] as String, args[2] as List<ByteArray>)
                    }
                    else -> null
                }
            }
        }
        val listenerProxy = proxyFor(listenerCls) { name, args ->
            when (name) {
                "onClientEvent" -> eventListener.onClientEvent(convertEvent(args!![0]))
                "onExternalDocUpdate" -> eventListener.onExternalDocUpdate(convertDocUpdate(args!![0]))
            }
            Unit
        }

        invokeUniffi("start", arrayOf(authCls, kekCls, passkeyCls, listenerCls), authProxy, kekProxy, passkeyProxy, listenerProxy)
    }

    override fun setActive(active: Boolean) {
        invokeUniffi("setActive", arrayOf(Boolean::class.javaPrimitiveType!!), active)
    }

    override fun suspend(drainTimeoutMs: Long) {
        // UniFFI maps Rust u64 to Kotlin ULong (boxed or inline long in JVM bytecode).
        val method = cls.methods.firstOrNull { it.name == "suspend" && it.parameterCount == 1 }
            ?: throw MobileClientException("capability_unavailable", "suspend method not exported")
        invokeMethod(method, drainTimeoutMs)
    }

    override fun resume() {
        invokeUniffi("resume", emptyArray())
    }

    override fun trimMemory(maxBytes: Long, maxRooms: Int) {
        val sized = cls.methods.firstOrNull { it.name == "trimMemory" && it.parameterCount == 2 }
        if (sized != null) {
            invokeMethod(sized, maxBytes, maxRooms)
        } else {
            val zeroArg = cls.methods.firstOrNull { it.name == "trimMemory" && it.parameterCount == 0 }
                ?: throw MobileClientException("capability_unavailable", "trimMemory method not exported")
            invokeMethod(zeroArg)
        }
    }

    override fun lock(workspaceId: String?, reason: String) {
        val lockMethod = cls.methods.firstOrNull { it.name == "lock" }
        if (lockMethod != null) {
            when (lockMethod.parameterCount) {
                2 -> invokeMethod(lockMethod, workspaceId, reason)
                1 -> invokeMethod(lockMethod, workspaceId ?: "")
                0 -> invokeMethod(lockMethod)
            }
        } else {
            val cmd = if (workspaceId != null) {
                """{"schemaVersion":1,"command":{"domain":"e2ee","action":"lock","workspace_id":"$workspaceId","payload":{"reason":"$reason"}}}"""
            } else {
                """{"schemaVersion":1,"command":{"domain":"auth","action":"lock_all","payload":{"reason":"$reason"}}}"""
            }
            runCatching { executeJson(cmd) }
        }
    }

    override fun stop() {
        invokeUniffi("stop", emptyArray())
    }

    override fun executeJson(commandJson: String): String =
        invokeUniffi("executeJson", arrayOf(String::class.java), commandJson) as String

    override fun openExternalDoc(workspaceId: String, docId: String): MobileOpenedDoc {
        val raw = invokeUniffi("openExternalDoc", arrayOf(String::class.java, String::class.java), workspaceId, docId)
        val c = raw!!.javaClass
        return MobileOpenedDoc(
            handleId = c.getMethod("getHandleId").invoke(raw) as String,
            workspaceId = c.getMethod("getWorkspaceId").invoke(raw) as String,
            docId = c.getMethod("getDocId").invoke(raw) as String,
            snapshotBytes = c.getMethod("getSnapshotBytes").invoke(raw) as ByteArray,
        )
    }

    override fun applyExternalDocUpdate(handleId: String, updateBytes: ByteArray) {
        invokeUniffi("applyExternalDocUpdate", arrayOf(String::class.java, ByteArray::class.java), handleId, updateBytes)
    }

    override fun closeExternalDoc(handleId: String) {
        invokeUniffi("closeExternalDoc", arrayOf(String::class.java), handleId)
    }

    override fun status(): MobileClientStatus =
        convertStatus(invokeUniffi("status", emptyArray())!!)

    override fun isActive(): Boolean =
        invokeUniffi("isActive", emptyArray()) as Boolean

    override fun verifyPlaintextWorkspace(workspaceId: String) {
        invokeUniffi("verifyPlaintextWorkspace", arrayOf(String::class.java), workspaceId)
    }

    private fun invokeUniffi(name: String, paramTypes: Array<Class<*>>, vararg args: Any?): Any? {
        val method = cls.getMethod(name, *paramTypes)
        return invokeMethod(method, *args)
    }

    private fun invokeMethod(method: java.lang.reflect.Method, vararg args: Any?): Any? = try {
        method.invoke(target, *args)
    } catch (ite: java.lang.reflect.InvocationTargetException) {
        val cause = ite.targetException ?: ite
        throw mapUniffiException(cause)
    }

    companion object {
        private const val UNIFFI_PKG = "uniffi.lody_mobile_uniffi"

        fun create(config: MobileClientConfig): ReflectionUniFfiClient {
            val ktClass = Class.forName("$UNIFFI_PKG.Lody_mobile_uniffiKt")
            val cfgClass = Class.forName("$UNIFFI_PKG.MobileClientConfig")
            val ctor = cfgClass.constructors.first { it.parameterCount >= 2 }
            val cfgInstance = when (ctor.parameterCount) {
                4 -> ctor.newInstance(config.serverId, config.baseDataDir, config.initialWorkspaceId, config.readOnlyOffline)
                2 -> ctor.newInstance(config.serverId, config.baseDataDir)
                else -> error("Unsupported MobileClientConfig constructor arity ${ctor.parameterCount}")
            }
            val factoryMethod = ktClass.getMethod("createMobileLodyClient", cfgClass)
            val client = try {
                factoryMethod.invoke(null, cfgInstance)
            } catch (ite: java.lang.reflect.InvocationTargetException) {
                throw mapUniffiException(ite.targetException ?: ite)
            }
            return ReflectionUniFfiClient(client!!)
        }

        private fun proxyFor(iface: Class<*>, handler: (String, Array<Any?>?) -> Any?): Any =
            java.lang.reflect.Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, args ->
                handler(method.name, args)
            }

        private fun mapUniffiException(cause: Throwable): Throwable {
            if (cause is MobileClientException) return cause
            val simple = cause.javaClass.simpleName
            if (simple == "Failed" || cause.javaClass.name.contains("MobileClientException")) {
                val code = runCatching { cause.javaClass.getMethod("getCode").invoke(cause) as? String }.getOrNull() ?: "internal"
                val message = runCatching { cause.javaClass.getMethod("getMessage").invoke(cause) as? String }.getOrNull() ?: cause.message.orEmpty()
                return MobileClientException(code, message, cause)
            }
            return cause
        }

        private fun convertStatus(raw: Any): MobileClientStatus {
            val name = raw.javaClass.simpleName
            return when (name) {
                "Stopped" -> MobileClientStatus.Stopped
                "Starting" -> MobileClientStatus.Starting
                "Suspended" -> MobileClientStatus.Suspended
                "Ready" -> MobileClientStatus.Ready(
                    runCatching { raw.javaClass.getMethod("getActiveWorkspace").invoke(raw) as? String }.getOrNull(),
                )
                "Degraded" -> MobileClientStatus.Degraded(
                    runCatching { raw.javaClass.getMethod("getReason").invoke(raw) as? String }.getOrNull().orEmpty(),
                )
                else -> MobileClientStatus.Degraded("unknown_status:$name")
            }
        }

        private fun convertSecurityMode(raw: Any): MobileWorkspaceSecurityMode = when (raw.javaClass.simpleName) {
            "Plaintext" -> MobileWorkspaceSecurityMode.Plaintext
            "Encrypted" -> MobileWorkspaceSecurityMode.Encrypted(
                raw.javaClass.getMethod("getGenesisHash").invoke(raw) as String,
            )
            else -> MobileWorkspaceSecurityMode.Unknown
        }

        private fun convertE2eeState(raw: Any): MobileE2eeState {
            val c = raw.javaClass
            val wsId = c.getMethod("getWorkspaceId").invoke(raw) as String
            return when (c.simpleName) {
                "Locked" -> MobileE2eeState.Locked(wsId)
                "Unlocked" -> MobileE2eeState.Unlocked(wsId, c.getMethod("getGenesisHash").invoke(raw) as String)
                "Pairing" -> MobileE2eeState.Pairing(wsId, c.getMethod("getLookupId").invoke(raw) as? String)
                "PendingApproval" -> MobileE2eeState.PendingApproval(wsId, c.getMethod("getRequestId").invoke(raw) as? String)
                "UpgradeBlocked" -> MobileE2eeState.UpgradeBlocked(
                    workspaceId = wsId,
                    requiredAtMs = (c.getMethod("getRequiredAtMs").invoke(raw) as? Number)?.toLong(),
                    reason = c.getMethod("getReason").invoke(raw) as String,
                )
                "PinRejected" -> MobileE2eeState.PinRejected(wsId, c.getMethod("getReason").invoke(raw) as String)
                else -> MobileE2eeState.Locked(wsId)
            }
        }

        private fun convertEvent(raw: Any?): MobileClientEvent {
            val c = raw!!.javaClass
            val seq = (c.getMethod("getSeq").invoke(raw) as Number).toLong()
            val timestampMs = (c.getMethod("getTimestampMs").invoke(raw) as Number).toLong()
            val rawKind = c.getMethod("getKind").invoke(raw)!!
            val kc = rawKind.javaClass
            val kind = when (kc.simpleName) {
                "Status" -> MobileClientEventKind.Status(convertStatus(kc.getMethod("getStatus").invoke(rawKind)!!))
                "E2ee" -> MobileClientEventKind.E2ee(convertE2eeState(kc.getMethod("getState").invoke(rawKind)!!))
                "Catalog" -> {
                    val ev = kc.getMethod("getEvent").invoke(rawKind)!!
                    val ec = ev.javaClass
                    val wsId = ec.getMethod("getWorkspaceId").invoke(ev) as String
                    val cat = when (ec.simpleName) {
                        "WorkspaceAttached" -> MobileCatalogEvent.WorkspaceAttached(
                            wsId,
                            convertSecurityMode(ec.getMethod("getSecurityMode").invoke(ev)!!),
                        )
                        "WorkspaceDetached" -> MobileCatalogEvent.WorkspaceDetached(wsId)
                        else -> MobileCatalogEvent.SessionListUpdated(wsId)
                    }
                    MobileClientEventKind.Catalog(cat)
                }
                "Session" -> {
                    val ev = kc.getMethod("getEvent").invoke(rawKind)!!
                    val ec = ev.javaClass
                    val wsId = ec.getMethod("getWorkspaceId").invoke(ev) as String
                    val sId = ec.getMethod("getSessionId").invoke(ev) as String
                    val ses = when (ec.simpleName) {
                        "ActivityChanged" -> MobileSessionEvent.ActivityChanged(
                            wsId,
                            sId,
                            ec.getMethod("getState").invoke(ev) as String,
                        )
                        else -> MobileSessionEvent.HistoryAppended(
                            wsId,
                            sId,
                            (ec.getMethod("getRevision").invoke(ev) as Number).toLong(),
                        )
                    }
                    MobileClientEventKind.Session(ses)
                }
                else -> MobileClientEventKind.Status(MobileClientStatus.Degraded("unknown_event"))
            }
            return MobileClientEvent(seq, timestampMs, kind)
        }

        private fun convertDocUpdate(raw: Any?): MobileExternalDocUpdate {
            val c = raw!!.javaClass
            return MobileExternalDocUpdate(
                handleId = c.getMethod("getHandleId").invoke(raw) as String,
                workspaceId = c.getMethod("getWorkspaceId").invoke(raw) as String,
                docId = c.getMethod("getDocId").invoke(raw) as String,
                seq = (c.getMethod("getSeq").invoke(raw) as Number).toLong(),
                updateBytes = c.getMethod("getUpdateBytes").invoke(raw) as ByteArray,
            )
        }
    }
}
