package app.lody.android.runtime.rust

import android.content.Context
import app.lody.android.BackendEnvironment
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.diagnostics.Diagnostics
import app.lody.android.diagnostics.DiagnosticsStore
import app.lody.android.e2ee.AndroidKeystoreKekCustody
import app.lody.android.e2ee.AndroidPasskeyBridge
import app.lody.android.e2ee.CustodyException
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eeCommandGateway
import app.lody.android.e2ee.E2eeCreateVaultRequest
import app.lody.android.e2ee.E2eeCreateVaultResult
import app.lody.android.e2ee.E2eeDeviceInfo
import app.lody.android.e2ee.E2eeMachineOffer
import app.lody.android.e2ee.E2eeMemberSecurityInfo
import app.lody.android.e2ee.E2eePairingCodeResult
import app.lody.android.e2ee.E2eePairingSubmitResult
import app.lody.android.e2ee.E2eePendingInvite
import app.lody.android.e2ee.E2eePendingJoinRequest
import app.lody.android.e2ee.E2eeRecoveryVaultSummary
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.E2eeWorkspaceState
import app.lody.android.e2ee.E2eeWorkspaceStateKind
import app.lody.android.e2ee.ForegroundActivityTracker
import app.lody.android.e2ee.join.E2eeInviteLinks
import app.lody.android.e2ee.PasskeyError
import app.lody.android.e2ee.PasskeyException
import app.lody.android.e2ee.settings.E2eeCreatedInvite
import app.lody.android.e2ee.settings.E2eeExtendedGateway
import app.lody.android.e2ee.settings.E2eeInviteRecord
import app.lody.android.e2ee.settings.E2eeLedgerHistory
import app.lody.android.e2ee.settings.E2eeLedgerHistorySnapshot
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicy
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicyUpdate
import app.lody.android.e2ee.settings.E2eePasskeyVaultItem
import app.lody.android.e2ee.settings.E2eeSecurityEventItem
import app.lody.android.e2ee.settings.MachineSharingAccessMode
import app.lody.android.e2ee.settings.MachineSharingRule
import app.lody.android.notifications.SealedNotificationKeys
import app.lody.android.runtime.BillingProvider
import app.lody.android.runtime.CloudRuntime
import app.lody.android.runtime.EntitlementCache
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeEmission
import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeException as LodyRuntimeException
import app.lody.android.runtime.RuntimeFault
import app.lody.android.runtime.RuntimePhase
import app.lody.android.runtime.RuntimeProtocol
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.RuntimeStatus
import app.lody.android.runtime.SuspendableCloudRuntime
import app.lody.android.runtime.CatalogDelta
import app.lody.android.runtime.RoostPreferences
import app.lody.android.today.TodayAppendResult
import app.lody.android.today.TodayBreadcrumbItem
import app.lody.android.today.TodayCommandInput
import app.lody.android.today.TodayCommandOutcome
import app.lody.android.today.TodayExtractOutput
import app.lody.android.today.TodayFocusTarget
import app.lody.android.today.TodayMentionRef
import app.lody.android.today.TodayGfmTable
import app.lody.android.today.TodayNodeKind
import app.lody.android.today.TodayTableAlign
import app.lody.android.today.TodayNodeRow
import app.lody.android.today.TodayPageModel
import app.lody.android.today.TodayPasteKind
import app.lody.android.today.TodaySubtreeModel
import app.lody.android.today.TodaySyncStatus
import app.lody.android.today.TodayTodo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.CharBuffer
import java.util.Arrays
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Rust/UniFFI implementation of [CloudRuntime] backed by `lody-mobile-uniffi`.
 *
 * Isolates all native persistence inside `noBackupFilesDir/rust-repo<suffix>/`, wires host
 * authentication, [AndroidKeystoreKekCustody], [AndroidPasskeyBridge], [E2eeSessionStore],
 * zero-WebView native Today (`MobileLodyClient.today_*`), and `LoroE2eeRuntimeEngine`
 * actions behind [CloudRuntime] / [E2eeCommandGateway] / [E2eeExtendedGateway].
 */
internal class RustCloudRuntime internal constructor(
    override val scope: RuntimeScope,
    internal val rustDataDir: File,
    private val workspaceModePins: WorkspaceModePins,
    private val e2eeStore: E2eeSessionStore,
    private val kekCustody: AndroidKeystoreKekCustody,
    private val passkeyBridge: AndroidPasskeyBridge?,
    private val activityTracker: ForegroundActivityTracker?,
    private val authTokenProvider: () -> String?,
    private val billing: BillingProvider? = null,
    private val clientFactory: NativeLodyClientFactory = UniFfiMobileClientFactory,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val serverId: String = "",
    private val sealedNotificationKeys: SealedNotificationKeys? = null,
    private val workspaceReadOnly: suspend (RuntimeScope) -> Boolean = { false },
    private val preferRoost: () -> Boolean = { false },
    private val instanceId: String = java.util.UUID.randomUUID().toString(),
) : CloudRuntime, SuspendableCloudRuntime, E2eeCommandGateway, E2eeExtendedGateway {

    constructor(
        context: Context,
        scope: RuntimeScope,
        workspaceModePins: WorkspaceModePins,
        e2eeStore: E2eeSessionStore,
        kekCustody: AndroidKeystoreKekCustody,
        passkeyBridge: AndroidPasskeyBridge?,
        activityTracker: ForegroundActivityTracker?,
        authTokenProvider: () -> String?,
        billing: BillingProvider? = null,
        sealedNotificationKeys: SealedNotificationKeys? = null,
        workspaceReadOnly: suspend (RuntimeScope) -> Boolean = { false },
    ) : this(
        scope = scope,
        rustDataDir = File(rustRepoDirectory(context), accountDirectory(scope.accountId)),
        preferRoost = { RoostPreferences.enabled(context.applicationContext) },
        instanceId = installationId(context),
        workspaceReadOnly = workspaceReadOnly,
        workspaceModePins = workspaceModePins,
        e2eeStore = e2eeStore,
        kekCustody = kekCustody,
        passkeyBridge = passkeyBridge,
        activityTracker = activityTracker,
        authTokenProvider = authTokenProvider,
        billing = billing,
        sealedNotificationKeys = sealedNotificationKeys,
    )

    private val lifecycleMutex = Mutex()
    private val activationMutex = Mutex()
    private val attachmentTokenMutex = Mutex()
    private val accessEpoch = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var nativeClient: NativeLodyClient? = null
    @Volatile private var attachedEpoch: Long? = null
    private val attached: Boolean get() = attachedEpoch == accessEpoch.get()
    @Volatile private var foreground = true
    private var asyncScope: CoroutineScope? = null
    @Volatile private var generation = 0L
    private var lastEventSeq = 0L

    private val vaultIdsByWorkspace = ConcurrentHashMap<String, String>()
    private val cachedPasskeysByWorkspace = ConcurrentHashMap<String, List<E2eePasskeyVaultItem>>()
    private val cachedPasswordExistsByWorkspace = ConcurrentHashMap<String, Boolean>()
    private val cachedInvitesByWorkspace = ConcurrentHashMap<String, List<E2eeInviteRecord>>()
    private val cachedMachineOffersByWorkspace = ConcurrentHashMap<String, List<E2eeMachineOffer>>()
    private val pendingPairingCodesByWorkspace = ConcurrentHashMap<String, MutableMap<String, String>>()
    private val cachedSharingPoliciesByWorkspace = ConcurrentHashMap<String, E2eeMachineSharingPolicy>()
    private val cachedSecurityEventsByWorkspace = ConcurrentHashMap<String, MutableList<E2eeSecurityEventItem>>()

    private val mutableState = MutableStateFlow(RuntimeStatus())
    override val state: StateFlow<RuntimeStatus> = mutableState.asStateFlow()

    private fun publishState(next: RuntimeStatus) {
        val previous = mutableState.value
        mutableState.value = next
        if (next.phase != previous.phase || next.failure != previous.failure) {
            Diagnostics.record(
                category = "runtime",
                event = "phase_changed",
                fields = buildMap {
                    put("runtimeBackend", "rust")
                    put("runtimePhase", next.phase.name.lowercase())
                    put("generation", next.generation.toString())
                    DiagnosticsStore.normalizeCode(next.failure)?.let { put("failureCode", it) }
                },
            )
        }
    }

    private val mutableEvents = MutableSharedFlow<RuntimeEmission>(extraBufferCapacity = 64)
    override val events: Flow<RuntimeEmission> = mutableEvents.asSharedFlow()

    override suspend fun start() {
        lifecycleMutex.withLock {
            if (nativeClient != null) return
            workspaceModePins.requireRuntimeAllowed(scope.workspaceId)
            val nextGeneration = ++generation
            lastEventSeq = 0L
            publishState(RuntimeStatus(phase = RuntimePhase.STARTING, generation = nextGeneration))
            val callbackScope = CoroutineScope(SupervisorJob() + ioDispatcher)

            val client = withContext(ioDispatcher) {
                if (!rustDataDir.isDirectory && !rustDataDir.mkdirs()) {
                    callbackScope.cancel()
                    throw LodyRuntimeException(RuntimeFault("rust_data_dir_unavailable", RuntimeErrorCategory.RUNTIME))
                }
                val created = try {
                    clientFactory.create(
                        MobileClientConfig(
                            serverId = serverId,
                            baseDataDir = rustDataDir.absolutePath,
                            instanceId = instanceId,
                            userId = scope.accountId,
                            readOnlyOffline = false,
                        ),
                    )
                } catch (runtime: LodyRuntimeException) {
                    callbackScope.cancel()
                    publishState(
                        RuntimeStatus(
                            phase = RuntimePhase.FAILED,
                            generation = nextGeneration,
                            failure = runtime.fault.code,
                        ),
                    )
                    if (runtime.fault.code == UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_CODE &&
                        workspaceModePins.mode(scope.workspaceId) == WorkspaceContentMode.E2EE
                    ) {
                        e2eeStore.applyState(
                            E2eeWorkspaceState(
                                workspaceId = scope.workspaceId,
                                kind = E2eeWorkspaceStateKind.ERROR,
                                genesisHash = workspaceModePins.genesisHash(scope.workspaceId),
                                reason = UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_MESSAGE,
                            ),
                        )
                    }
                    throw runtime
                } catch (error: Throwable) {
                    callbackScope.cancel()
                    val mapped = mapRustException(error)
                    publishState(
                        RuntimeStatus(
                            phase = RuntimePhase.FAILED,
                            generation = nextGeneration,
                            failure = mapped.fault.code,
                        ),
                    )
                    throw mapped
                }

                try {
                    created.start(
                        authBridge = HostAuthBridge(),
                        kekCustody = HostKekCustodyBridge(),
                        passkeyBridge = passkeyBridge?.let { HostPasskeyBridge(it) },
                        eventListener = HostEventListener(nextGeneration),
                    )
                    created.setTodayEventListener(HostTodayEventListener(nextGeneration, callbackScope))
                    created.setActive(foreground)
                    val ws = scope.workspaceId
                    created.setWorkspaceReadOnlyFor(ws, workspaceReadOnly(scope))
                    when (workspaceModePins.mode(ws)) {
                        WorkspaceContentMode.PLAINTEXT -> created.verifyPlaintextWorkspace(ws)
                        WorkspaceContentMode.E2EE -> {
                            val genesis = requireNotNull(workspaceModePins.genesisHash(ws))
                            created.workspaceCommand(ws, "pin_security_mode",
                                JSONObject().put("mode", "encrypted").put("genesis_hash", genesis))
                        }
                        else -> throw MobileClientException("workspace_mode_unconfirmed", "Workspace mode is unknown")
                    }
                    created
                } catch (error: Throwable) {
                    runCatching { created.setTodayEventListener(null) }
                    runCatching { created.stop() }
                    callbackScope.cancel()
                    throw mapRustException(error)
                }
            }

            asyncScope = callbackScope
            nativeClient = client
            e2eeStore.commandGateway = this
            val ws = scope.workspaceId
            val encrypted = workspaceModePins.mode(ws) == WorkspaceContentMode.E2EE
            if (encrypted) {
                // A new installation may need pairing. Keep the gateway available
                // while locked without admitting any session traffic.
                try {
                    unlockWorkspace(ws)
                } catch (failure: E2eeCommandFailure) {
                    when (failure.code) {
                        "not_found", "locked", "e2ee_locked" -> syncWorkspaceState(ws)
                        "forbidden" -> {
                            // A wiped device cannot unlock. Keep its command gateway alive for
                            // explicit reset only when the SDK confirms this exact state.
                            val state = executeE2eeAction("get_state", ws)
                            if (state.optString("workspaceId") != ws ||
                                state.optString("genesisHash") != workspaceModePins.genesisHash(ws) ||
                                state.optString("phase") !in setOf("revoked", "pending_wipe")
                            ) throw failure
                            projectStateResponse(ws, state)
                        }
                        else -> throw failure
                    }
                }
            } else {
                attach(client, nextGeneration)
            }
            publishState(mapClientStatus(client.status(), nextGeneration))
        }
    }

    private fun blockSessions() {
        accessEpoch.incrementAndGet()
    }

    private suspend fun attach(client: NativeLodyClient, expected: Long) = activationMutex.withLock {
        val epoch = accessEpoch.get()
        if (nativeClient !== client || expected != generation || attached) return
        val ws = scope.workspaceId
        if (workspaceModePins.mode(ws) == WorkspaceContentMode.E2EE) {
            val genesis = requireNotNull(workspaceModePins.genesisHash(ws))
            val ledger = executeE2eeAction("sync_ledger", ws, JSONObject().put("genesisHash", genesis))
            if (epoch != accessEpoch.get()) throw E2eeCommandFailure("workspace_locked")
            if (ledger.optString("workspaceId") != ws || ledger.optString("genesisHash") != genesis ||
                ledger.optJSONObject("state")?.optString("workspaceId") != ws ||
                ledger.optJSONObject("state")?.optString("genesisHash", genesis) != genesis ||
                !projectStateResponse(ws, ledger.getJSONObject("state")).isReady) {
                blockSessions()
                e2eeStore.applyState(E2eeWorkspaceState(workspaceId = ws, kind = E2eeWorkspaceStateKind.LOCKED, genesisHash = genesis))
                throw E2eeCommandFailure("workspace_ledger_unverified")
            }
        } else {
            workspaceModePins.requirePlaintext(ws)
        }
        withContext(ioDispatcher) {
            fun current() = nativeClient === client && expected == generation && epoch == accessEpoch.get()
            if (!current()) return@withContext
            client.workspaceCommand(ws, "set_active")
            if (!current()) return@withContext
            attachedEpoch = epoch
            if (!current()) return@withContext
            publishState(mapClientStatus(client.status(), expected))
            try {
                client.requestCatalog(ws)
            } catch (_: MobileClientException) {
                if (current()) mutableEvents.tryEmit(RuntimeEmission(expected, RuntimeEvent.SyncFailed("catalog_unavailable")))
            }
        }
    }

    private suspend fun acceptUnlock(workspaceId: String, data: JSONObject, epoch: Long): E2eeWorkspaceState {
        if (epoch != accessEpoch.get()) throw E2eeCommandFailure("workspace_locked")
        val raw = data.optJSONObject("state") ?: data
        val pinned = workspaceModePins.genesisHash(workspaceId)
        if (raw.optString("workspaceId", workspaceId) != workspaceId ||
            (pinned != null && raw.has("genesisHash") && raw.optString("genesisHash") != pinned)) {
            throw E2eeCommandFailure("workspace_ledger_unverified")
        }
        val result = projectStateResponse(workspaceId, raw)
        if (result.isReady && workspaceId == scope.workspaceId) {
            nativeClient?.let { attach(it, generation) }
        }
        return result
    }

    override suspend fun setActive(active: Boolean) {
        foreground = active
        val client = nativeClient ?: return
        withContext(ioDispatcher) {
            runCatching { client.setActive(active) }
        }
    }

    override suspend fun suspendRuntime(drainTimeoutMs: Long) {
        lifecycleMutex.withLock {
            val client = nativeClient ?: return
            withContext(ioDispatcher) {
                try {
                    client.suspend(drainTimeoutMs)
                    publishState(mapClientStatus(client.status(), generation))
                } catch (error: Throwable) {
                    throw mapRustException(error)
                }
            }
        }
    }

    override suspend fun resumeRuntime() {
        lifecycleMutex.withLock {
            val client = nativeClient ?: return
            withContext(ioDispatcher) {
                try {
                    client.resume()
                    publishState(mapClientStatus(client.status(), generation))
                } catch (error: Throwable) {
                    throw mapRustException(error)
                }
            }
        }
    }

    override suspend fun trimMemory(maxBytes: Long, maxRooms: Int) {
        val client = nativeClient ?: return
        withContext(ioDispatcher) {
            runCatching { client.trimMemory() }
        }
    }

    override suspend fun lockE2ee(workspaceId: String?, reason: String) {
        if (nativeClient == null) return
        if (workspaceId != null) {
            runCatching { lockWorkspace(workspaceId, reason) }
        } else {
            runCatching { lockAll(reason) }
        }
    }

    override suspend fun stop() {
        lifecycleMutex.withLock {
            val client = nativeClient ?: run {
                publishState(RuntimeStatus(phase = RuntimePhase.STOPPED, generation = generation))
                return
            }
            nativeClient = null
            blockSessions()
            generation++
            asyncScope?.cancel()
            asyncScope = null
            entitlementCache?.clear()
            if (e2eeStore.commandGateway === this) {
                e2eeStore.commandGateway = null
            }
            withContext(ioDispatcher) {
                runCatching { client.setTodayEventListener(null) }
                runCatching { client.todayCloseAll() }
                runCatching { client.stop() }
            }
            publishState(RuntimeStatus(phase = RuntimePhase.STOPPED, generation = generation))
        }
    }

    private val entitlementCache = billing?.let { provider ->
        EntitlementCache(fetch = {
            withTimeoutOrNull(15_000) {
                try { provider.entitlement(scope) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            }
        })
    }

    private suspend fun withBilling(command: RuntimeCommand): RuntimeCommand {
        val cache = entitlementCache ?: return command
        return when (command) {
            is RuntimeCommand.CreateSession -> command.copy(billing = cache.get(asyncScope))
            is RuntimeCommand.CreateTab -> command.copy(billing = cache.get(asyncScope))
            is RuntimeCommand.SendText -> command.copy(billing = cache.get(asyncScope))
            is RuntimeCommand.TurnQuota -> command.copy(billing = cache.get(asyncScope))
            is RuntimeCommand.MessageAction -> if (command.kind == "edit" && command.payload.optString("action") == "send")
                command.copy(billing = cache.get(asyncScope)) else command
            else -> command
        }
    }

    override suspend fun execute(command: RuntimeCommand): RuntimeResult {
        val client = nativeClient ?: throw LodyRuntimeException(
            RuntimeFault("runtime_stopped", RuntimeErrorCategory.CANCELLED),
        )
        when (command) {
            is RuntimeCommand.Ping -> {
                val status = withContext(ioDispatcher) { client.status() }
                return RuntimeResult.Pong(status is MobileClientStatus.Ready)
            }
            is RuntimeCommand.WorkspacePlan -> {
                val ent = entitlementCache?.get(asyncScope)
                return RuntimeResult.Plan(ent?.optString("effectivePlanTier")?.ifBlank { null })
            }
            is RuntimeCommand.TodayListDates -> {
                ensurePlaintextTodayAllowed()
                val res = callNative(ioDispatcher) { client.todayListDates(scope.workspaceId, command.userId) }
                return RuntimeResult.TodayDates(res.dates)
            }
            is RuntimeCommand.TodayOpenPage -> {
                ensurePlaintextTodayAllowed()
                val res = callNative(ioDispatcher) {
                    client.todayOpenPage(scope.workspaceId, command.userId, command.date, command.cachedSnapshotBase64)
                }
                return RuntimeResult.TodayPage(mapTodayPage(res))
            }
            is RuntimeCommand.TodayClosePage -> {
                callNative(ioDispatcher) { client.todayClosePage(scope.workspaceId, command.userId, command.date) }
                return RuntimeResult.Accepted
            }
            is RuntimeCommand.TodayCloseAll -> {
                callNative(ioDispatcher) { client.todayCloseAll() }
                return RuntimeResult.Accepted
            }
            is RuntimeCommand.TodayGetSubtree -> {
                ensurePlaintextTodayAllowed()
                val res = callNative(ioDispatcher) {
                    client.todayGetSubtree(scope.workspaceId, command.userId, command.date, command.rootId)
                }
                return RuntimeResult.TodaySubtree(mapTodaySubtree(res))
            }
            is RuntimeCommand.TodayCommandCall -> {
                ensurePlaintextTodayAllowed()
                val nativeCmd = mapTodayCommand(command.command)
                val res = callNative(ioDispatcher) {
                    client.todayCommand(scope.workspaceId, command.userId, command.date, nativeCmd)
                }
                return RuntimeResult.TodayCommandOutcome(
                    TodayCommandOutcome(
                        changed = res.changed,
                        page = mapTodayPage(res.page),
                        otherPage = res.otherPage?.let(::mapTodayPage),
                    ),
                )
            }
            is RuntimeCommand.TodayExtract -> {
                ensurePlaintextTodayAllowed()
                val res = callNative(ioDispatcher) {
                    client.todayExtract(scope.workspaceId, command.userId, command.date, command.ids, command.includeAncestors)
                }
                return RuntimeResult.TodayExtracted(
                    TodayExtractOutput(
                        fragmentsJson = res.fragmentsJson,
                        markdown = res.markdown,
                        markdownWithAncestors = res.markdownWithAncestors,
                    ),
                )
            }
            is RuntimeCommand.TodayResolveImage -> {
                ensurePlaintextTodayAllowed()
                val path = callNative(ioDispatcher) {
                    client.todayResolveImage(scope.workspaceId, command.userId, command.date, command.nodeId)
                }
                return RuntimeResult.TodayImageFile(path)
            }
            is RuntimeCommand.TodayAppendSession -> {
                ensurePlaintextTodayAllowed()
                val res = callNative(ioDispatcher) {
                    client.todayAppendSession(
                        workspaceId = scope.workspaceId,
                        userId = command.userId,
                        date = command.date,
                        sessionId = command.sessionId,
                        cachedSnapshotBase64 = command.cachedSnapshotBase64,
                    )
                }
                return RuntimeResult.TodayAppended(
                    TodayAppendResult(nodeId = res.nodeId, snapshotBase64 = res.snapshotBase64),
                )
            }
            else -> Unit
        }

        val epoch = accessEpoch.get()
        if (!attached) throw LodyRuntimeException(RuntimeFault("workspace_locked", RuntimeErrorCategory.AUTH))
        val expected = generation
        val commandJson = encodeRuntimeCommand(withBilling(command))
        // Old SDKs accept the method but ignore the version, target and readOnly flag.
        // Probe this exact client and recheck the route after returning from native code.
        if (command.needsInputProtocol()) {
            val supported = callNative(ioDispatcher) {
                try {
                    JSONObject(client.runtimeCall("capabilities", "{}")).opt("sessionInputProtocol") == 1
                } catch (_: UnsupportedOperationException) {
                    false
                } catch (_: org.json.JSONException) {
                    false
                }
            }
            if (!supported) {
                if (command is RuntimeCommand.RetryPendingInput) return RuntimeResult.PendingInputRetried("pending")
                throw LodyRuntimeException(RuntimeFault("input_owner_unavailable", RuntimeErrorCategory.UNSUPPORTED))
            }
        }
        if (expected != generation || client !== nativeClient || !attached || epoch != accessEpoch.get()) {
            throw LodyRuntimeException(RuntimeFault("connection_switched", RuntimeErrorCategory.CANCELLED))
        }
        val rawReply = withContext(ioDispatcher) {
            try {
                client.executeJson(commandJson)
            } catch (error: Throwable) {
                throw mapRustException(error)
            }
        }
        if (expected != generation || client !== nativeClient || !attached || epoch != accessEpoch.get()) {
            throw LodyRuntimeException(RuntimeFault("connection_switched", RuntimeErrorCategory.CANCELLED))
        }
        return decodeRuntimeResult(command, rawReply)
    }

    private suspend inline fun <T> callNative(
        dispatcher: CoroutineDispatcher,
        crossinline block: () -> T,
    ): T = withContext(dispatcher) {
        try {
            block()
        } catch (error: Throwable) {
            throw mapRustException(error)
        }
    }

    private fun ensurePlaintextTodayAllowed() {
        if (!workspaceModePins.allowsPlaintextOnlyFeature(scope.workspaceId)) {
            throw LodyRuntimeException(
                RuntimeFault("e2ee_today_not_available", RuntimeErrorCategory.UNSUPPORTED),
            )
        }
        val wsState = e2eeStore.state(scope.workspaceId)
        if (wsState != null && wsState.kind != E2eeWorkspaceStateKind.PLAINTEXT) {
            throw LodyRuntimeException(
                RuntimeFault("e2ee_today_not_available", RuntimeErrorCategory.UNSUPPORTED),
            )
        }
    }

    // ---------------------------------------------------------------------------------------------
    // LoroE2eeRuntimeEngine actions via E2eeCommandGateway & E2eeExtendedGateway
    // ---------------------------------------------------------------------------------------------

    override suspend fun syncWorkspaceState(workspaceId: String): E2eeWorkspaceState {
        val data = executeE2eeAction("get_state", workspaceId)
        return projectStateResponse(workspaceId, data)
    }

    suspend fun syncLedger(workspaceId: String, genesisHash: String? = null): JSONObject {
        val payload = JSONObject().apply {
            genesisHash?.takeIf { it.isNotBlank() }?.let { put("genesisHash", it) }
        }
        val data = executeE2eeAction("sync_ledger", workspaceId, payload)
        data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
        return data
    }

    suspend fun syncEnvelopes(workspaceId: String): JSONObject {
        val data = executeE2eeAction("sync_envelopes", workspaceId)
        data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
        return data
    }

    private suspend fun pairingCall(method: String, params: JSONObject): JSONObject {
        val client = nativeClient ?: throw E2eeCommandFailure("e2ee_runtime_unavailable")
        val expected = generation
        // The requester emits awaiting_approval and awaiting_keys, which close
        // content access without replacing the client. Fence calls by client
        // identity and generation. Only acceptUnlock may attach, using its epoch.
        val raw = withContext(ioDispatcher) {
            try {
                client.runtimeCall(method, params.toString())
            } catch (error: MobileClientException) {
                throw E2eeCommandFailure(error.code, cause = error)
            }
        }
        if (expected != generation || client !== nativeClient) {
            throw E2eeCommandFailure("connection_switched")
        }
        return JSONObject(raw)
    }

    override suspend fun startPairing(workspaceId: String): E2eePairingCodeResult {
        // A locked installation has no local member ID. The requester contract resolves
        // membership and genesis from the signed-in account before creating a request.
        val result = pairingCall(
            "e2eePairStart",
            JSONObject().put("mode", "requester").put("workspaceId", workspaceId).put("deviceLabel", "Android"),
        )
        val code = result.optString("pairingCode")
        val id = result.optString("pairingSessionId")
        if (result.optString("status") != "pending" || code.isBlank() || id.isBlank()) {
            throw E2eeCommandFailure("e2ee_pairing_unavailable")
        }
        recordSecurityEvent(workspaceId, "pair_initiated", "Device pairing started")
        return E2eePairingCodeResult(code = code, lookupId = id, expiresAtMs = null)
    }

    override suspend fun pollPairing(workspaceId: String, sessionId: String): Boolean {
        val epoch = accessEpoch.get()
        val result = pairingCall(
            "e2eePairPoll",
            JSONObject().put("workspaceId", workspaceId).put("pairingSessionId", sessionId),
        )
        if (result.optString("pairingSessionId") != sessionId) throw E2eeCommandFailure("invalid_reply")
        return when (result.optString("status")) {
            "pending" -> false
            "completed" -> {
                if (result.optString("completedWorkspaceId") != workspaceId) throw E2eeCommandFailure("invalid_reply")
                acceptUnlock(workspaceId, executeE2eeAction("get_state", workspaceId), epoch).isReady
            }
            "expired" -> throw E2eeCommandFailure("e2ee_pairing_expired")
            "declined" -> throw E2eeCommandFailure("e2ee_pairing_declined")
            else -> throw E2eeCommandFailure("e2ee_pairing_unavailable")
        }
    }

    override suspend fun submitPairingCode(code: String): E2eePairingSubmitResult {
        // Preview only: never call `pair_approve` here, and never fall back to the workspace
        // ledger checksum (`securityCode.payload`) or an unrelated pending request.
        // A missing preview in `get_state` must produce an explicit error. A blank
        // preview would leave the Review screen permanently unapprovable.
        val targetWs = scope.workspaceId
        val data = executeE2eeAction("get_state", targetWs)
        projectStateResponse(targetWs, data)
        val resolvedWs = data.optString("workspaceId", targetWs).ifBlank { targetWs }
        val pendingArr = data.optJSONArray("pendingApprovals") ?: JSONArray()
        var matchedRequestId: String? = null
        var matchedSafety: String? = null
        for (idx in 0 until pendingArr.length()) {
            val obj = pendingArr.optJSONObject(idx) ?: continue
            val reqId = obj.optString("requestId")
            val devId = obj.optString("deviceId")
            val candidateCode = obj.optString("pairingCode")
            if (reqId.isNotBlank() && (reqId == code || devId == code || candidateCode == code)) {
                matchedRequestId = reqId
                matchedSafety = (obj.opt("safetyNumber") as? String)?.ifBlank { null }
                // Keep the request's real pairing code for `pair_approve`; never the request id.
                if (candidateCode.isNotBlank()) {
                    pendingPairingCodesByWorkspace.getOrPut(resolvedWs) { ConcurrentHashMap() }[reqId] = candidateCode
                }
                break
            }
        }
        if (matchedRequestId.isNullOrBlank() || matchedSafety.isNullOrBlank()) {
            throw E2eeCommandFailure(
                "e2ee_pairing_preview_unavailable",
                "Pairing preview with request-bound safety number is unavailable on this runtime version",
            )
        }
        return E2eePairingSubmitResult(
            workspaceId = resolvedWs,
            requestId = matchedRequestId,
            safetyNumber = matchedSafety,
            completed = false,
        )
    }

    override suspend fun completePairing(workspaceId: String): E2eeWorkspaceState {
        val epoch = accessEpoch.get()
        val data = executeE2eeAction("pair_complete", workspaceId)
        return acceptUnlock(workspaceId, data, epoch)
    }

    override suspend fun cancelPairing(workspaceId: String) {
        val state = syncWorkspaceState(workspaceId)
        if (!state.isReady && (state.lookupId != null || state.requestId != null)) {
            e2eeStore.applyState(state.copy(lookupId = null, requestId = null))
        }
    }

    override suspend fun checkRecoveryVault(workspaceId: String?): E2eeRecoveryVaultSummary {
        val targetWs = resolveWorkspaceId(workspaceId)
        val data = executeE2eeAction("get_state", targetWs)
        val projected = projectStateResponse(targetWs, data)
        val passkeys = parsePasskeys(data, cachedPasskeysByWorkspace[targetWs].orEmpty())
        cachedPasskeysByWorkspace[targetWs] = passkeys
        val hasPassword = data.optBoolean("hasPassword", cachedPasswordExistsByWorkspace[targetWs] ?: false)
        val hasRecoveryFile = data.optBoolean("hasRecoveryFile", false)
        val configured = data.optBoolean("exists", data.optBoolean("configured", projected.genesisHash != null && (hasPassword || passkeys.isNotEmpty() || hasRecoveryFile)))
        val vaultId = (data.opt("vaultId") as? String)?.ifBlank { null } ?: vaultIdsByWorkspace[targetWs]
        vaultId?.let { vaultIdsByWorkspace[targetWs] = it }
        return E2eeRecoveryVaultSummary(
            exists = configured,
            hasPasskey = passkeys.isNotEmpty() || data.optBoolean("hasPasskey", false),
            hasRecoveryFile = hasRecoveryFile,
            hasPassword = hasPassword,
            vaultId = vaultId,
        )
    }

    override suspend fun unlockWithPasskey(
        workspaceId: String?,
        credentialId: String,
        userHandle: ByteArray?,
        prfFirst: ByteArray,
    ) {
        val targetWs = resolveWorkspaceId(workspaceId)
        val vaultId = resolveVaultId(targetWs)
        try {
            val prfB64 = Base64.getEncoder().encodeToString(prfFirst)
            val passkeyJson = JSONObject()
                .put("credentialId", credentialId)
                .put("userVerified", true)
                .put("prfFirstB64", prfB64)
            userHandle?.let { passkeyJson.put("userHandleB64", Base64.getEncoder().encodeToString(it)) }
            val payload = JSONObject()
                .put("vaultId", vaultId)
                .put("passkey", passkeyJson)
            val data = executeE2eeAction("vault_unlock", targetWs, payload)
            data.optJSONObject("state")?.let { projectStateResponse(targetWs, it) }
            runCatching { unlockWorkspace(targetWs) }
            recordSecurityEvent(targetWs, "vault_unlocked", "Vault unlocked with passkey")
        } finally {
            Arrays.fill(prfFirst, 0.toByte())
        }
    }

    override suspend fun unlockWithRecoveryFile(workspaceId: String?, fileBytes: ByteArray) {
        val targetWs = resolveWorkspaceId(workspaceId)
        val vaultId = resolveVaultId(targetWs)
        val encoded = Base64.getEncoder().encodeToString(fileBytes)
        val payload = JSONObject()
            .put("vaultId", vaultId)
            .put("recoveryFileB64", encoded)
        val data = executeE2eeAction("vault_unlock", targetWs, payload)
        data.optJSONObject("state")?.let { projectStateResponse(targetWs, it) }
        runCatching { unlockWorkspace(targetWs) }
        recordSecurityEvent(targetWs, "vault_unlocked", "Vault unlocked with recovery file")
    }

    override suspend fun unlockWithPassword(workspaceId: String?, password: CharArray) {
        val targetWs = resolveWorkspaceId(workspaceId)
        val vaultId = resolveVaultId(targetWs)
        val byteBuf = Charsets.UTF_8.encode(CharBuffer.wrap(password))
        val pwString = String(password)
        try {
            val payload = JSONObject()
                .put("vaultId", vaultId)
                .put("password", pwString)
            val data = executeE2eeAction("vault_unlock", targetWs, payload)
            data.optJSONObject("state")?.let { projectStateResponse(targetWs, it) }
            runCatching { unlockWorkspace(targetWs) }
            recordSecurityEvent(targetWs, "vault_unlocked", "Vault unlocked with password")
        } finally {
            Arrays.fill(password, '\u0000')
            if (byteBuf.hasArray()) Arrays.fill(byteBuf.array(), 0.toByte())
        }
    }

    override suspend fun createRecoveryVault(request: E2eeCreateVaultRequest): E2eeCreateVaultResult {
        val targetWs = resolveWorkspaceId(request.workspaceId)
        var resolvedVaultId = ""
        var recoveryFileBytes: ByteArray? = null

        val password = request.password
        if (password != null && password.isNotEmpty()) {
            val payload = JSONObject()
                .put("kind", "password")
                .put("password", String(password))
            val data = try {
                executeE2eeAction("vault_create", targetWs, payload)
            } finally {
                Arrays.fill(password, '\u0000')
            }
            resolvedVaultId = data.optString("vaultId", resolvedVaultId)
            cachedPasswordExistsByWorkspace[targetWs] = true
            data.optJSONObject("state")?.let { projectStateResponse(targetWs, it) }
        } else {
            val fileData = executeE2eeAction("vault_create", targetWs, JSONObject().put("kind", "file"))
            resolvedVaultId = fileData.optString("vaultId", resolvedVaultId)
            val fileB64 = (fileData.opt("recoveryFileB64") as? String)?.ifBlank { null }
            recoveryFileBytes = fileB64?.let { Base64.getDecoder().decode(it) }
            fileData.optJSONObject("state")?.let { projectStateResponse(targetWs, it) }
        }

        if (resolvedVaultId.isNotBlank()) {
            vaultIdsByWorkspace[targetWs] = resolvedVaultId
        }

        val credId = request.passkeyCredentialId
        val prfBytes = request.passkeyPrfOutput
        if (!credId.isNullOrBlank() && prfBytes != null) {
            addRecoveryPasskey(targetWs, "Passkey", credId, prfBytes)
        }

        recordSecurityEvent(targetWs, "vault_created", "Recovery vault configured")
        return E2eeCreateVaultResult(
            vaultId = resolvedVaultId,
            recoveryFileBytes = recoveryFileBytes ?: ByteArray(0),
        )
    }

    override suspend fun listPendingApprovals(workspaceId: String): List<E2eePendingJoinRequest> {
        // `pair_list_pending` -> `{ pending: [AccountPairingSummary], state }`.
        val data = executeE2eeAction("pair_list_pending", workspaceId)
        data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
        val arr = data.optJSONArray("pending") ?: JSONArray()
        val codes = HashMap<String, String>()
        val parsed = (0 until arr.length()).mapNotNull { idx ->
            val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
            val requestId = obj.optString("requestId").ifBlank { return@mapNotNull null }
            val status = (obj.opt("status") as? String)?.ifBlank { null }
            if (status != null && status != "pending") return@mapNotNull null
            // `AccountPairingSummary` carries no pairing code; keep one only if the SDK supplies it.
            (obj.opt("pairingCode") as? String)?.trim()?.ifBlank { null }?.let { codes[requestId] = it }
            E2eePendingJoinRequest(
                requestId = requestId,
                deviceId = obj.optString("deviceId"),
                deviceName = obj.optString("deviceName").ifBlank { "Device" },
                platform = (obj.opt("platform") as? String)?.ifBlank { null },
                safetyNumber = (obj.opt("safetyNumber") as? String)?.ifBlank { null },
                createdAtMs = (obj.opt("requestedAt") as? Number)?.toLong()
                    ?: (obj.opt("createdAtMs") as? Number)?.toLong(),
                machineStatus = (obj.opt("machineStatus") as? String)?.ifBlank { null },
            )
        }
        pendingPairingCodesByWorkspace[workspaceId] = ConcurrentHashMap(codes)
        return parsed
    }

    override suspend fun decideApproval(
        workspaceId: String,
        requestId: String,
        approve: Boolean,
        verified: Boolean,
    ) {
        if (requestId.isBlank()) {
            throw E2eeCommandFailure("invalid_request_id")
        }
        if (approve) {
            if (!verified) {
                throw E2eeCommandFailure("safety_number_not_verified")
            }
            // `pair_approve` requires a real `pairingCode`; never pass the `requestId` in its place.
            val pairingCode = pendingPairingCodesByWorkspace[workspaceId]?.get(requestId)
                ?: throw E2eeCommandFailure(
                    "e2ee_pairing_preview_unavailable",
                    "No pairing code is available for this request on this runtime version",
                )
            val data = executeE2eeAction(
                action = "pair_approve",
                workspaceId = workspaceId,
                payload = JSONObject().put("pairingCode", pairingCode),
            )
            pendingPairingCodesByWorkspace[workspaceId]?.remove(requestId)
            data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
            recordSecurityEvent(workspaceId, "device_approved", "Pending device approved")
        } else {
            val data = executeE2eeAction(
                action = "pair_decline",
                workspaceId = workspaceId,
                payload = JSONObject().put("requestId", requestId),
            )
            pendingPairingCodesByWorkspace[workspaceId]?.remove(requestId)
            data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
            recordSecurityEvent(workspaceId, "device_rejected", "Pending device request rejected")
        }
    }

    suspend fun admitMember(
        workspaceId: String,
        membershipId: String?,
        userId: String?,
        requestId: String?,
        evidenceCborB64: String,
        keyBundle: JSONObject,
        expiresAt: Long? = null,
    ): JSONObject {
        val payload = JSONObject()
            .put("evidenceCborB64", evidenceCborB64)
            .put("keyBundle", keyBundle)
        membershipId?.let { payload.put("membershipId", it) }
        userId?.let { payload.put("userId", it) }
        requestId?.let { payload.put("requestId", it) }
        expiresAt?.let { payload.put("expiresAt", it) }
        val data = executeE2eeAction("admit_member", workspaceId, payload)
        data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
        recordSecurityEvent(workspaceId, "member_admitted", "Workspace member admitted")
        return data
    }

    override suspend fun listDevices(workspaceId: String): List<E2eeDeviceInfo> {
        val data = executeE2eeAction("get_state", workspaceId)
        projectStateResponse(workspaceId, data)
        val selfDeviceId = (data.opt("deviceId") as? String)?.ifBlank { null }
        val arr = data.optJSONArray("activeDevices")
            ?: data.optJSONArray("devices")
            ?: return emptyList()
        return (0 until arr.length()).mapNotNull { idx ->
            val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
            val deviceId = obj.optString("deviceId").ifBlank { return@mapNotNull null }
            val machineId = (obj.opt("machineId") as? String)?.ifBlank { null }
            E2eeDeviceInfo(
                deviceId = deviceId,
                name = obj.optString("name").ifBlank { machineId ?: "Device ${deviceId.take(6)}" },
                platform = (obj.opt("platform") as? String)?.ifBlank { null },
                isCurrentDevice = obj.optBoolean("isCurrentDevice", obj.optBoolean("isCurrent", selfDeviceId != null && selfDeviceId == deviceId)),
                isMachine = obj.optBoolean("isMachine", machineId != null),
                safetyNumber = (obj.opt("safetyNumber") as? String)?.ifBlank { null },
                lastSeenAtMs = (obj.opt("lastSeenAtMs") as? Number)?.toLong() ?: (obj.opt("lastSeenMs") as? Number)?.toLong(),
                revoked = obj.optBoolean("revoked", false),
            )
        }
    }

    override suspend fun revokeDevice(workspaceId: String, deviceId: String) {
        val data = executeE2eeAction(
            action = "revoke_device",
            workspaceId = workspaceId,
            payload = JSONObject().put("targetDeviceId", deviceId),
        )
        data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
        recordSecurityEvent(workspaceId, "device_revoked", "Device revoked (${deviceId.take(8)})")
    }

    override suspend fun listSecurityMembers(workspaceId: String): List<E2eeMemberSecurityInfo> {
        val data = executeE2eeAction("get_state", workspaceId)
        projectStateResponse(workspaceId, data)
        val selfMemberId = (data.opt("memberId") as? String)?.ifBlank { null }
        val arr = data.optJSONArray("activeMembers")
            ?: data.optJSONArray("members")
            ?: return emptyList()
        return (0 until arr.length()).mapNotNull { idx ->
            val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
            val memberId = obj.optString("membershipId").ifBlank { obj.optString("userId") }
            if (memberId.isBlank()) return@mapNotNull null
            E2eeMemberSecurityInfo(
                userId = memberId,
                displayName = obj.optString("displayName").ifBlank { memberId.take(12) },
                role = obj.optString("role").ifBlank { "member" },
                deviceCount = obj.optInt("deviceCount", 1),
                verified = obj.optBoolean("verified", true),
                isCurrentUser = obj.optBoolean("isCurrentUser", selfMemberId != null && selfMemberId == memberId),
            )
        }
    }

    override suspend fun removeSecurityMember(workspaceId: String, userId: String) {
        val data = executeE2eeAction(
            action = "remove_member",
            workspaceId = workspaceId,
            payload = JSONObject().put("membershipId", userId),
        )
        data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
        recordSecurityEvent(workspaceId, "member_removed", "Member removed (${userId.take(8)})")
    }

    override suspend fun rotateEpochKey(workspaceId: String): Int {
        val data = executeE2eeAction(
            action = "rotate_epoch",
            workspaceId = workspaceId,
            payload = JSONObject().put("kind", "publish_epoch"),
        )
        data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
        recordSecurityEvent(workspaceId, "epoch_rotated", "Epoch key rotated")
        return data.optInt("epoch", 1)
    }

    override suspend fun resumePendingRotations(workspaceId: String): List<Int> {
        val data = executeE2eeAction("resume_pending_rotations", workspaceId)
        data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
        val completed = data.optJSONArray("completedEpochs") ?: return emptyList()
        return (0 until completed.length()).mapNotNull { idx ->
            (completed.opt(idx) as? Number)?.toInt()
        }
    }

    override suspend fun listMachineOffers(workspaceId: String): List<E2eeMachineOffer> {
        val data = executeE2eeAction("get_state", workspaceId)
        projectStateResponse(workspaceId, data)
        // Machines already in the ledger (`activeDevices`) are authorized devices, not offers;
        // they are listed and revoked from the devices section, never offered here with Reject.
        val authorizedDeviceIds = HashSet<String>()
        val authorizedMachineIds = HashSet<String>()
        data.optJSONArray("activeDevices")?.let { devices ->
            for (idx in 0 until devices.length()) {
                val obj = devices.optJSONObject(idx) ?: continue
                (obj.opt("deviceId") as? String)?.ifBlank { null }?.let { authorizedDeviceIds += it }
                (obj.opt("machineId") as? String)?.ifBlank { null }?.let { authorizedMachineIds += it }
            }
        }
        val explicitOffers = data.optJSONArray("offers")
        val pending = if (explicitOffers != null) {
            val items = (0 until explicitOffers.length()).mapNotNull { idx ->
                val obj = explicitOffers.optJSONObject(idx) ?: return@mapNotNull null
                val machineId = obj.optString("machineId").ifBlank { return@mapNotNull null }
                E2eeMachineOffer(
                    machineId = machineId,
                    name = obj.optString("name").ifBlank { "Machine" },
                    status = obj.optString("status").ifBlank { "pending" },
                    fingerprint = (obj.opt("fingerprint") as? String)?.ifBlank { null },
                    createdAtMs = (obj.opt("createdAtMs") as? Number)?.toLong(),
                    requestId = (obj.opt("requestId") as? String)?.ifBlank { null },
                    deviceId = (obj.opt("deviceId") as? String)?.ifBlank { null },
                )
            }
            cachedMachineOffersByWorkspace[workspaceId] = items
            items
        } else {
            cachedMachineOffersByWorkspace[workspaceId].orEmpty()
        }
        return pending
            .filter { it.status == "pending" }
            .filterNot { it.machineId in authorizedMachineIds || (it.deviceId != null && it.deviceId in authorizedDeviceIds) }
            .distinctBy { it.machineId }
    }

    override suspend fun decideMachineOffer(workspaceId: String, machineId: String, approve: Boolean) {
        if (approve) {
            // The pinned Rust SDK has no machine-offer approve action.
            // Never pass `machineId` into `pair_approve` as a `pairingCode`.
            throw E2eeCommandFailure(
                "e2ee_machine_offer_unavailable",
                "Approving machine offers is unavailable on this runtime version",
            )
        }
        val offer = cachedMachineOffersByWorkspace[workspaceId].orEmpty().firstOrNull { it.machineId == machineId }
        val requestId = offer?.requestId
        val deviceId = offer?.deviceId?.takeIf { LEDGER_DEVICE_ID_HEX.matches(it) }
        // Decline by the offer's own request or ledger device id; never pass `machineId` as a device id.
        val data = when {
            requestId != null -> executeE2eeAction(
                action = "pair_decline",
                workspaceId = workspaceId,
                payload = JSONObject().put("requestId", requestId),
            )
            deviceId != null -> executeE2eeAction(
                action = "revoke_device",
                workspaceId = workspaceId,
                payload = JSONObject().put("targetDeviceId", deviceId),
            )
            else -> throw E2eeCommandFailure(
                "e2ee_machine_offer_id_missing",
                "This machine offer has no request or device id to decline",
            )
        }
        data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
        cachedMachineOffersByWorkspace[workspaceId] = cachedMachineOffersByWorkspace[workspaceId]
            .orEmpty()
            .filterNot { it.machineId == machineId }
        recordSecurityEvent(workspaceId, "machine_rejected", "Machine offer declined")
    }

    override suspend fun resetRevokedIdentity(workspaceId: String): E2eeWorkspaceState {
        val genesis = workspaceModePins.genesisHash(workspaceId)
        if (workspaceId != scope.workspaceId || workspaceModePins.mode(workspaceId) != WorkspaceContentMode.E2EE ||
            genesis.isNullOrBlank()
        ) throw E2eeCommandFailure("reset_workspace_mismatch")

        val expected = generation
        val before = executeE2eeAction("get_state", workspaceId)
        if (!before.optBoolean("supportsRevokedReset")) throw E2eeCommandFailure("revoked_reset_unsupported")
        val revision = before.optLong("persistedRevision", -1)
        if (expected != generation || before.optString("workspaceId") != workspaceId ||
            before.optString("genesisHash") != genesis || revision < 1 ||
            before.optString("phase") != "revoked" || before.optBoolean("pendingWipe", true)
        ) throw E2eeCommandFailure("reset_requires_completed_wipe")

        blockSessions()
        val reply = executeE2eeAction(
            "reset_revoked_identity", workspaceId,
            JSONObject().put("confirm", true).put("genesisHash", genesis).put("expectedRevision", revision),
        )
        val state = reply.optJSONObject("state") ?: throw E2eeCommandFailure("invalid_reply")
        if (expected != generation || !reply.optBoolean("identityReset") ||
            state.optString("workspaceId") != workspaceId || state.optString("genesisHash") != genesis ||
            state.optLong("persistedRevision", -1) <= revision || state.optString("phase") != "locked" ||
            state.optBoolean("pendingWipe", true) || state.optBoolean("revoked", true) ||
            !state.isNull("deviceId") || !state.isNull("memberId")
        ) throw E2eeCommandFailure("invalid_reply")
        return decodeWorkspaceState(workspaceId, state)
    }

    override suspend fun lockWorkspace(workspaceId: String, reason: String) {
        if (workspaceId == scope.workspaceId) blockSessions()
        val data = executeE2eeAction("lock", workspaceId)
        val stateObj = data.optJSONObject("state")
        if (stateObj != null) {
            projectStateResponse(workspaceId, stateObj)
        } else {
            e2eeStore.applyState(
                E2eeWorkspaceState(
                    workspaceId = workspaceId,
                    kind = E2eeWorkspaceStateKind.LOCKED,
                    genesisHash = e2eeStore.state(workspaceId)?.genesisHash,
                    reason = reason,
                ),
            )
        }
        recordSecurityEvent(workspaceId, "workspace_locked", reason)
    }

    override suspend fun lockAll(reason: String) {
        blockSessions()
        val candidateIds = LinkedHashSet<String>()
        e2eeStore.states.value.keys.forEach { candidateIds += it }
        candidateIds += scope.workspaceId
        var lockedAny = false
        for (wsId in candidateIds) {
            if (workspaceModePins.mode(wsId) == WorkspaceContentMode.PLAINTEXT) continue
            runCatching {
                executeE2eeAction("lock", wsId)
                e2eeStore.applyState(
                    E2eeWorkspaceState(
                        workspaceId = wsId,
                        kind = E2eeWorkspaceStateKind.LOCKED,
                        genesisHash = e2eeStore.state(wsId)?.genesisHash,
                        reason = reason,
                    ),
                )
                lockedAny = true
            }
        }
        if (!lockedAny && workspaceModePins.mode(scope.workspaceId) == WorkspaceContentMode.E2EE) {
            lockWorkspace(scope.workspaceId, reason)
        }
    }

    override suspend fun unlockWorkspace(workspaceId: String): E2eeWorkspaceState {
        val payload = JSONObject().apply {
            e2eeStore.state(workspaceId)?.genesisHash?.let { put("genesisHash", it) }
        }
        val epoch = accessEpoch.get()
        val data = executeE2eeAction("unlock", workspaceId, payload)
        return acceptUnlock(workspaceId, data, epoch)
    }

    override suspend fun completePendingWipe(workspaceId: String) {
        val data = executeE2eeAction("complete_pending_wipe", workspaceId)
        val stateObj = data.optJSONObject("state")
        if (stateObj != null) {
            projectStateResponse(workspaceId, stateObj)
        } else {
            e2eeStore.applyState(
                E2eeWorkspaceState(
                    workspaceId = workspaceId,
                    kind = E2eeWorkspaceStateKind.REVOKED,
                    pendingWipe = false,
                ),
            )
        }
    }

    override suspend fun rewrapKek(workspaceId: String, newKeyId: String, providerId: String?) {
        val payload = JSONObject().put("newKeyId", newKeyId).apply {
            providerId?.takeIf { it.isNotBlank() }?.let { put("providerId", it) }
        }
        val data = executeE2eeAction("rewrap_kek", workspaceId, payload)
        data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
    }

    override suspend fun acceptInvite(invite: E2eePendingInvite): String {
        val rawOffer = invite.offerJson?.takeIf { it.isNotBlank() }
        val parsed = when {
            rawOffer != null -> runCatching { JSONObject(rawOffer) }.getOrNull()
                ?: throw E2eeCommandFailure("invalid_invite_offer")
            !invite.secret.isNullOrBlank() -> E2eeInviteLinks.decodeSecretBundle(invite.secret) ?: JSONObject()
            else -> JSONObject()
        }
        val parsedWs = (parsed.opt("workspaceId") as? String)?.ifBlank { null }
        val explicitWs = invite.workspaceId?.takeIf { it.isNotBlank() }
        if (parsedWs != null && explicitWs != null && parsedWs != explicitWs) {
            throw E2eeCommandFailure("invalid_invite_workspace")
        }
        val resolvedWs = parsedWs ?: explicitWs
            ?: throw E2eeCommandFailure("invalid_invite_workspace")
        val genesisHash = (parsed.opt("genesisHash") as? String)?.ifBlank { null }

        // Invite links only sync metadata/envelopes and read state for explicit approval;
        // never invoke `pair_approve` or `admit_member` from link inputs.
        val ledgerData = executeE2eeAction(
            action = "sync_ledger",
            workspaceId = resolvedWs,
            payload = JSONObject().apply {
                genesisHash?.let { put("genesisHash", it) }
            },
        )
        val envData = executeE2eeAction("sync_envelopes", resolvedWs)
        val stateData = executeE2eeAction("get_state", resolvedWs)
        val stateObj = stateData.optJSONObject("state") ?: stateData
        val projected = projectStateResponse(resolvedWs, stateObj)
        val confirmedGenesis = projected.genesisHash
            ?: (envData.opt("genesisHash") as? String)?.ifBlank { null }
            ?: (ledgerData.opt("genesisHash") as? String)?.ifBlank { null }
            ?: genesisHash
        workspaceModePins.observe(resolvedWs, WorkspaceContentMode.E2EE, confirmedGenesis)
        recordSecurityEvent(resolvedWs, "invite_accepted", "Workspace invite accepted")
        return resolvedWs
    }

    override suspend fun createEncryptedWorkspace(name: String): String {
        val workspaceId = scope.workspaceId.takeIf {
            it.isNotBlank() && workspaceModePins.mode(it) != WorkspaceContentMode.PLAINTEXT
        } ?: "ws-e2ee-${UUID.randomUUID().toString().take(8)}"

        val payload = JSONObject().put("userId", scope.accountId)
        val data = executeE2eeAction("create_group", workspaceId, payload)
        val genesisHash = (data.opt("genesisHash") as? String)?.ifBlank { null }
        workspaceModePins.observe(workspaceId, WorkspaceContentMode.E2EE, genesisHash)
        val stateObj = data.optJSONObject("state")
        if (stateObj != null) {
            projectStateResponse(workspaceId, stateObj)
        } else {
            e2eeStore.applyState(
                E2eeWorkspaceState(
                    workspaceId = workspaceId,
                    kind = E2eeWorkspaceStateKind.READY,
                    genesisHash = genesisHash,
                    epoch = data.optInt("epoch", 0),
                    deviceId = (data.opt("deviceId") as? String)?.ifBlank { null },
                ),
            )
        }
        recordSecurityEvent(workspaceId, "group_created", "Encrypted workspace group created")
        return workspaceId
    }

    override suspend fun refreshAttachmentToken(workspaceId: String, forceRefresh: Boolean): String? {
        if (workspaceId != scope.workspaceId || workspaceModePins.mode(workspaceId) != WorkspaceContentMode.E2EE) return null
        val client = nativeClient ?: return null
        val epoch = accessEpoch.get()
        fun current() = client === nativeClient && attached && epoch == accessEpoch.get() &&
            e2eeStore.commandGateway === this && e2eeStore.isReady(workspaceId)

        // Serialize cache misses with forced eviction on this runtime. A lock or switch
        // during the wait or the blocking UniFFI call invalidates the result.
        return attachmentTokenMutex.withLock {
            val token = withContext(ioDispatcher) {
                if (!current()) return@withContext null
                client.refreshE2eeAttachmentToken(workspaceId, forceRefresh)
            }
            currentCoroutineContext().ensureActive()
            token?.takeIf { current() }
        }
    }

    override suspend fun listRecoveryPasskeys(workspaceId: String?): List<E2eePasskeyVaultItem> {
        val targetWs = resolveWorkspaceId(workspaceId)
        val data = executeE2eeAction("get_state", targetWs)
        projectStateResponse(targetWs, data)
        val parsed = parsePasskeys(data, cachedPasskeysByWorkspace[targetWs].orEmpty())
        cachedPasskeysByWorkspace[targetWs] = parsed
        return parsed
    }

    override suspend fun addRecoveryPasskey(
        workspaceId: String?,
        label: String?,
        credentialId: String,
        prfFirst: ByteArray,
    ) {
        val targetWs = resolveWorkspaceId(workspaceId)
        try {
            val prfB64 = Base64.getEncoder().encodeToString(prfFirst)
            val payload = JSONObject()
                .put("kind", "passkey")
                .put("label", label ?: "Passkey")
                .put("credentialId", credentialId)
                .put("prfEnabled", true)
                .put("userVerified", true)
                .put("prfFirstB64", prfB64)
            val data = executeE2eeAction("vault_add_slot", targetWs, payload)
            data.optJSONObject("state")?.let { projectStateResponse(targetWs, it) }
            val current = cachedPasskeysByWorkspace[targetWs].orEmpty().filterNot { it.credentialId == credentialId }
            cachedPasskeysByWorkspace[targetWs] = current + E2eePasskeyVaultItem(
                credentialId = credentialId,
                label = label?.ifBlank { null } ?: "Passkey",
                createdAtMs = System.currentTimeMillis(),
            )
            recordSecurityEvent(targetWs, "passkey_added", "Recovery passkey added")
        } finally {
            Arrays.fill(prfFirst, 0.toByte())
        }
    }

    override suspend fun removeRecoveryPasskey(workspaceId: String?, credentialId: String) {
        val targetWs = resolveWorkspaceId(workspaceId)
        val data = executeE2eeAction(
            action = "vault_remove_slot",
            workspaceId = targetWs,
            payload = JSONObject()
                .put("slotKind", "passkey")
                .put("credentialId", credentialId),
        )
        data.optJSONObject("state")?.let { projectStateResponse(targetWs, it) }
        cachedPasskeysByWorkspace[targetWs] = cachedPasskeysByWorkspace[targetWs]
            .orEmpty()
            .filterNot { it.credentialId == credentialId }
        recordSecurityEvent(targetWs, "passkey_removed", "Recovery passkey removed")
    }

    override suspend fun exportRecoveryFile(workspaceId: String?): ByteArray {
        val targetWs = resolveWorkspaceId(workspaceId)
        val data = executeE2eeAction("vault_create", targetWs, JSONObject().put("kind", "file"))
        data.optString("vaultId").ifBlank { null }?.let { vaultIdsByWorkspace[targetWs] = it }
        data.optJSONObject("state")?.let { projectStateResponse(targetWs, it) }
        val encoded = data.optString("recoveryFileB64").ifBlank { data.optString("fileBase64") }
        if (encoded.isBlank()) throw E2eeCommandFailure("recovery_file_missing")
        recordSecurityEvent(targetWs, "recovery_file_exported", "Recovery file exported")
        return Base64.getDecoder().decode(encoded)
    }

    override suspend fun listSecurityEvents(workspaceId: String?): List<E2eeSecurityEventItem> {
        val targetWs = resolveWorkspaceId(workspaceId)
        val data = executeE2eeAction("get_state", targetWs)
        projectStateResponse(targetWs, data)
        val arr = data.optJSONArray("events")
        val remote = if (arr != null) {
            (0 until arr.length()).mapNotNull { idx ->
                val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                E2eeSecurityEventItem(
                    id = obj.optString("id"),
                    kind = obj.optString("kind").ifBlank { "event" },
                    summary = obj.optString("summary").ifBlank { obj.optString("kind") },
                    actorName = (obj.opt("actorName") as? String)?.ifBlank { null },
                    deviceName = (obj.opt("deviceName") as? String)?.ifBlank { null },
                    timestampMs = (obj.opt("timestampMs") as? Number)?.toLong() ?: 0L,
                )
            }
        } else {
            emptyList()
        }
        val local = cachedSecurityEventsByWorkspace[targetWs].orEmpty()
        return (remote + local).distinctBy { it.id }
    }

    override suspend fun listPendingInvites(workspaceId: String): List<E2eeInviteRecord> {
        val data = executeE2eeAction("get_state", workspaceId)
        projectStateResponse(workspaceId, data)
        val arr = data.optJSONArray("invites")
        if (arr != null) {
            val remote = (0 until arr.length()).mapNotNull { idx ->
                val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                E2eeInviteRecord(
                    inviteId = obj.optString("inviteId"),
                    role = obj.optString("role").ifBlank { "member" },
                    createdAtMs = (obj.opt("createdAtMs") as? Number)?.toLong(),
                    expiresAtMs = (obj.opt("expiresAtMs") as? Number)?.toLong(),
                    status = obj.optString("status").ifBlank { "pending" },
                )
            }
            cachedInvitesByWorkspace[workspaceId] = remote
            return remote
        }
        return cachedInvitesByWorkspace[workspaceId].orEmpty()
    }

    override suspend fun createInviteLink(workspaceId: String, role: String): E2eeCreatedInvite {
        val payload = JSONObject().put("mode", "link")
        val data = executeE2eeAction("invite_member", workspaceId, payload)
        data.optJSONObject("state")?.let { projectStateResponse(workspaceId, it) }
        val inviteId = data.optString("tokenHex").ifBlank { UUID.randomUUID().toString() }
        val link = E2eeInviteLinks.buildBundleJoinLink(
            workspaceId = workspaceId,
            genesisHash = data.optString("genesisHash"),
            inviteId = inviteId,
            offerCborB64 = data.optString("offerCborB64"),
            signatureB64 = data.optString("signatureB64"),
        )
        val charBuf = link.toCharArray()
        val expiresAtMs = (data.opt("expiresAtMs") as? Number)?.toLong()
        val existing = cachedInvitesByWorkspace[workspaceId].orEmpty()
        cachedInvitesByWorkspace[workspaceId] = existing + E2eeInviteRecord(
            inviteId = inviteId,
            role = role,
            createdAtMs = System.currentTimeMillis(),
            expiresAtMs = expiresAtMs,
            status = "pending",
        )
        recordSecurityEvent(workspaceId, "invite_created", "Member invite offer created")
        return E2eeCreatedInvite(
            inviteId = inviteId,
            urlChars = charBuf,
        )
    }

    override suspend fun revokeInvite(workspaceId: String, inviteId: String) {
        rotateEpochKey(workspaceId)
        cachedInvitesByWorkspace[workspaceId] = cachedInvitesByWorkspace[workspaceId]
            .orEmpty()
            .filterNot { it.inviteId == inviteId }
        recordSecurityEvent(workspaceId, "invite_revoked", "Invite revoked via epoch rotation")
    }

    override suspend fun verifySafetyNumber(
        workspaceId: String,
        peerId: String?,
        deviceId: String?,
        safetyNumber: String,
    ): Boolean {
        val payload = JSONObject().put("scannedCode", safetyNumber).apply {
            peerId?.takeIf { it.isNotBlank() }?.let { put("peerId", it) }
            deviceId?.takeIf { it.isNotBlank() }?.let { put("deviceId", it) }
        }
        val data = executeE2eeAction("security_code", workspaceId, payload)
        // Older verified prefixes and newer checkpoints are not exact matches.
        val verified = data.optJSONObject("comparison")?.optString("kind") == "match"
        if (verified) {
            recordSecurityEvent(workspaceId, "safety_verified", "Safety code verified")
        }
        return verified
    }

    override suspend fun submitMachineOfferCode(workspaceId: String, offerCode: String): E2eeMachineOffer {
        // Preview only: never call `pair_approve` before the user compares a real request-bound
        // fingerprint and confirms, and never fabricate a fingerprint from the input code or
        // `securityCode.payload`.
        // Note: the pinned Rust SDK does not expose a machine-offer
        // preview RPC or `pendingApprovals`/`offers` on `get_state`. Fail explicitly instead of
        // opening a permanently disabled authorize sheet.
        val cleanCode = offerCode.substringAfter("code=").substringBefore('&').trim().ifBlank { offerCode.trim() }
        val data = executeE2eeAction("get_state", workspaceId)
        projectStateResponse(workspaceId, data)
        val pendingArr = data.optJSONArray("pendingApprovals") ?: JSONArray()
        var matchedName: String? = null
        var matchedId: String? = null
        var matchedRequestId: String? = null
        var matchedDeviceId: String? = null
        var matchedFingerprint: String? = null
        for (idx in 0 until pendingArr.length()) {
            val obj = pendingArr.optJSONObject(idx) ?: continue
            val reqId = obj.optString("requestId").ifBlank { null }
            val devId = obj.optString("deviceId").ifBlank { null }
            val pairingCode = obj.optString("pairingCode").ifBlank { null }
            if (cleanCode == devId || cleanCode == reqId || cleanCode == pairingCode) {
                matchedRequestId = reqId
                matchedDeviceId = devId
                // `machineId` is only the row key here; declines use `requestId` / `deviceId`.
                matchedId = obj.optString("machineId").ifBlank { null } ?: devId ?: reqId
                matchedName = (obj.opt("deviceName") as? String)?.ifBlank { null }
                matchedFingerprint = (obj.opt("fingerprint") as? String)?.ifBlank { null }
                    ?: (obj.opt("safetyNumber") as? String)?.ifBlank { null }
                break
            }
        }
        if (matchedId == null) {
            val offersArr = data.optJSONArray("offers") ?: JSONArray()
            for (idx in 0 until offersArr.length()) {
                val obj = offersArr.optJSONObject(idx) ?: continue
                val mId = obj.optString("machineId")
                val offerToken = obj.optString("offerCode").ifBlank { obj.optString("pairingCode") }
                if (mId == cleanCode || offerToken == cleanCode) {
                    matchedId = mId.ifBlank { null }
                    matchedRequestId = (obj.opt("requestId") as? String)?.ifBlank { null }
                    matchedDeviceId = (obj.opt("deviceId") as? String)?.ifBlank { null }
                    matchedName = (obj.opt("name") as? String)?.ifBlank { null }
                    matchedFingerprint = (obj.opt("fingerprint") as? String)?.ifBlank { null }
                    break
                }
            }
        }
        if (matchedId.isNullOrBlank() || matchedFingerprint.isNullOrBlank()) {
            throw E2eeCommandFailure(
                "e2ee_machine_offer_preview_unavailable",
                "Machine offer preview with request-bound fingerprint is unavailable on this runtime version",
            )
        }
        val offer = E2eeMachineOffer(
            machineId = matchedId,
            name = matchedName ?: "CLI Machine (${matchedId.take(6)})",
            status = "pending",
            fingerprint = matchedFingerprint,
            createdAtMs = System.currentTimeMillis(),
            requestId = matchedRequestId,
            deviceId = matchedDeviceId,
        )
        cachedMachineOffersByWorkspace[workspaceId] =
            cachedMachineOffersByWorkspace[workspaceId].orEmpty().filterNot { it.machineId == matchedId } + offer
        return offer
    }

    override suspend fun getMachineSharingPolicy(workspaceId: String): E2eeMachineSharingPolicy {
        val stateData = executeE2eeAction("get_state", workspaceId)
        projectStateResponse(workspaceId, stateData)
        return cachedSharingPoliciesByWorkspace[workspaceId]
            ?: parseMachineSharingPolicy(workspaceId, stateData)
    }

    override suspend fun updateMachineSharingPolicy(
        workspaceId: String,
        update: E2eeMachineSharingPolicyUpdate,
    ): E2eeMachineSharingPolicy {
        executeE2eeAction("get_state", workspaceId)
        val updated = E2eeMachineSharingPolicy(
            version = E2eeMachineSharingPolicy.POLICY_VERSION_V4,
            workspaceId = workspaceId,
            defaultAccess = update.defaultAccess,
            autoShareNewMachines = update.autoShareNewMachines,
            allowMemberMachineCreation = update.allowMemberMachineCreation,
            machineRules = update.machineRules,
            updatedAtMs = System.currentTimeMillis(),
        )
        cachedSharingPoliciesByWorkspace[workspaceId] = updated
        recordSecurityEvent(workspaceId, "sharing_policy_updated", "Machine sharing policy updated")
        return updated
    }

    override suspend fun getLedgerHistory(workspaceId: String): E2eeLedgerHistorySnapshot? {
        val direct = runCatching {
            pairingCall(
                "e2eeLedgerHistory",
                JSONObject().put("workspaceId", workspaceId).put("mode", "local"),
            )
        }.getOrNull()
        if (direct != null) {
            E2eeLedgerHistory.parseJson(direct, workspaceId)?.let { return it }
        }
        val stateData = runCatching { executeE2eeAction("get_state", workspaceId) }.getOrNull() ?: return null
        val embedded = stateData.optJSONObject("ledgerHistory") ?: return null
        return E2eeLedgerHistory.parseJson(embedded, workspaceId)
    }

    override suspend fun auditLedgerHistory(workspaceId: String): E2eeLedgerHistorySnapshot {
        val raw = try {
            pairingCall(
                "e2eeLedgerHistory",
                JSONObject().put("workspaceId", workspaceId).put("mode", "audit"),
            )
        } catch (err: E2eeCommandFailure) {
            val resolvedCode = E2eeLedgerHistory.extractAuditErrorCode(
                err.code,
                (err.cause as? MobileClientException)?.message ?: err.cause?.message ?: err.message,
            )
            throw E2eeCommandFailure(resolvedCode, cause = err)
        }
        return E2eeLedgerHistory.parseJson(raw, workspaceId)
            ?: throw E2eeCommandFailure("invalid_reply")
    }

    private fun parseMachineSharingPolicy(workspaceId: String, data: JSONObject): E2eeMachineSharingPolicy {
        val rulesArr = data.optJSONArray("machineRules")
        val rules = if (rulesArr != null) {
            (0 until rulesArr.length()).mapNotNull { idx ->
                val obj = rulesArr.optJSONObject(idx) ?: return@mapNotNull null
                val machineId = obj.optString("machineId")
                if (machineId.isBlank()) return@mapNotNull null
                MachineSharingRule(
                    machineId = machineId,
                    machineName = obj.optString("machineName").ifBlank { machineId },
                    sharedWithWorkspace = obj.optBoolean("sharedWithWorkspace", false),
                    allowAgentExecution = obj.optBoolean("allowAgentExecution", true),
                )
            }
        } else {
            val devicesArr = data.optJSONArray("activeDevices")
            if (devicesArr != null) {
                (0 until devicesArr.length()).mapNotNull { idx ->
                    val obj = devicesArr.optJSONObject(idx) ?: return@mapNotNull null
                    val machineId = (obj.opt("machineId") as? String)?.ifBlank { null } ?: return@mapNotNull null
                    MachineSharingRule(
                        machineId = machineId,
                        machineName = machineId,
                        sharedWithWorkspace = true,
                        allowAgentExecution = true,
                    )
                }
            } else {
                emptyList()
            }
        }
        return E2eeMachineSharingPolicy(
            version = data.optInt("version", E2eeMachineSharingPolicy.POLICY_VERSION_V4),
            workspaceId = workspaceId,
            defaultAccess = MachineSharingAccessMode.fromWire(data.opt("defaultAccess") as? String),
            autoShareNewMachines = data.optBoolean("autoShareNewMachines", false),
            allowMemberMachineCreation = data.optBoolean("allowMemberMachineCreation", true),
            machineRules = rules,
            updatedAtMs = (data.opt("updatedAtMs") as? Number)?.toLong(),
        )
    }

    private fun parsePasskeys(data: JSONObject, fallback: List<E2eePasskeyVaultItem>): List<E2eePasskeyVaultItem> {
        val passkeysArray = data.optJSONArray("passkeys") ?: data.optJSONArray("recoveryPasskeys")
            ?: return fallback
        return (0 until passkeysArray.length()).mapNotNull { idx ->
            val obj = passkeysArray.optJSONObject(idx) ?: return@mapNotNull null
            E2eePasskeyVaultItem(
                credentialId = obj.optString("credentialId"),
                label = obj.optString("label").ifBlank { "Passkey" },
                createdAtMs = (obj.opt("createdAtMs") as? Number)?.toLong() ?: (obj.opt("addedAtMs") as? Number)?.toLong(),
                lastUsedAtMs = (obj.opt("lastUsedAtMs") as? Number)?.toLong(),
                prfEnabled = obj.optBoolean("prfEnabled", true),
            )
        }
    }

    private fun projectStateResponse(workspaceId: String, data: JSONObject): E2eeWorkspaceState =
        decodeWorkspaceState(workspaceId, data).also(e2eeStore::applyState)

    private fun decodeWorkspaceState(workspaceId: String, data: JSONObject): E2eeWorkspaceState {
        val phase = data.optString("phase").ifBlank {
            when {
                data.optBoolean("pendingWipe", false) -> "pending_wipe"
                data.optBoolean("revoked", false) -> "revoked"
                data.optBoolean("upgradeRequired", false) -> "upgrade_required"
                data.optBoolean("awaitingApproval", false) -> "awaiting_approval"
                data.optBoolean("locked", false) -> "locked"
                data.optBoolean("sealingHeld", false) -> "sealing_held"
                data.optBoolean("awaitingKeys", false) -> "awaiting_keys"
                data.optBoolean("initialized", false) -> "unlocked"
                else -> "locked"
            }
        }
        val kind = if (workspaceModePins.mode(workspaceId) == WorkspaceContentMode.PLAINTEXT || phase == "plaintext") {
            E2eeWorkspaceStateKind.PLAINTEXT
        } else {
            E2eeWorkspaceStateKind.fromWire(phase)
        }
        val safetyCodePayload = data.optJSONObject("securityCode")?.optString("payload")?.ifBlank { null }
        return E2eeWorkspaceState(
            workspaceId = data.optString("workspaceId", workspaceId).ifBlank { workspaceId },
            kind = kind,
            genesisHash = (data.opt("genesisHash") as? String)?.ifBlank { null },
            epoch = (data.opt("epoch") as? Number)?.toInt(),
            deviceId = (data.opt("deviceId") as? String)?.ifBlank { null },
            safetyNumber = safetyCodePayload,
            reason = (data.opt("wipeReason") as? String)?.ifBlank { null },
            sealingHeld = data.optBoolean("sealingHeld", phase == "sealing_held"),
            pendingWipe = data.optBoolean("pendingWipe", phase == "pending_wipe"),
        )
    }

    private fun resolveWorkspaceId(explicit: String?): String =
        explicit?.takeIf { it.isNotBlank() } ?: scope.workspaceId

    private fun resolveVaultId(workspaceId: String): String =
        vaultIdsByWorkspace[workspaceId] ?: "default"

    private fun recordSecurityEvent(workspaceId: String, kind: String, summary: String) {
        val list = cachedSecurityEventsByWorkspace.getOrPut(workspaceId) { mutableListOf() }
        synchronized(list) {
            list.add(
                0,
                E2eeSecurityEventItem(
                    id = "${System.currentTimeMillis()}-${list.size}",
                    kind = kind,
                    summary = summary,
                    timestampMs = System.currentTimeMillis(),
                ),
            )
            if (list.size > 50) {
                list.removeAt(list.lastIndex)
            }
        }
    }

    private suspend fun executeE2eeAction(
        action: String,
        workspaceId: String,
        payload: JSONObject = JSONObject(),
    ): JSONObject {
        if (action in RecoveryBackupActions && !RecoveryBackupSupport.isAvailable) {
            throw E2eeCommandFailure(RecoveryBackupSupport.UNAVAILABLE_CODE)
        }
        val client = nativeClient ?: if (clientFactory === UniFfiMobileClientFactory &&
            !UniFfiMobileClientFactory.isNativeLibraryAvailable()
        ) {
            throw E2eeCommandFailure(
                UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_CODE,
                UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_MESSAGE,
            )
        } else {
            throw E2eeCommandFailure("e2ee_runtime_unavailable")
        }
        val envelope = JSONObject()
            .put("schemaVersion", MOBILE_JSON_SCHEMA_VERSION)
            .put(
                "command",
                JSONObject()
                    .put("domain", "e2ee")
                    .put("action", action)
                    .put("workspace_id", workspaceId)
                    .put("payload", payload),
            )
        val expected = generation
        val rawReply = withContext(ioDispatcher) {
            try {
                client.executeJson(envelope.toString())
            } catch (error: MobileClientException) {
                throw E2eeCommandFailure(error.code, error.message, error)
            } catch (error: Throwable) {
                throw E2eeCommandFailure("e2ee_command_failed", error.message, error)
            }
        }
        if (expected != generation || client !== nativeClient) throw E2eeCommandFailure("connection_switched")
        val replyJson = JSONObject(rawReply)
        val reply = replyJson.optJSONObject("reply") ?: throw E2eeCommandFailure("invalid_reply")
        return reply.optJSONObject("data") ?: reply
    }

    private inner class HostAuthBridge : MobileAuthBridge {
        override fun currentAuthToken(serverId: String): String? = authTokenProvider()
    }

    private inner class HostKekCustodyBridge : MobileKekCustodyBridge {
        override fun wrapKek(namespace: String, keyId: String, plaintextKek: ByteArray): ByteArray {
            val aad = scopeAad(namespace, keyId)
            return try {
                kekCustody.wrap(scope.accountId, namespace, keyId, aad, plaintextKek)
            } catch (error: CustodyException) {
                throw MobileClientException(error.error.code, error.message.orEmpty(), error)
            }
        }

        override fun unwrapKek(namespace: String, keyId: String, wrappedKek: ByteArray): ByteArray {
            val aad = scopeAad(namespace, keyId)
            return try {
                kekCustody.unwrap(scope.accountId, namespace, keyId, aad, wrappedKek)
            } catch (error: CustodyException) {
                throw MobileClientException(error.error.code, error.message.orEmpty(), error)
            }
        }

        override fun deleteKek(namespace: String, keyId: String) {
            try {
                kekCustody.deleteKek(scope.accountId, namespace, keyId)
            } catch (error: CustodyException) {
                throw MobileClientException(error.error.code, error.message.orEmpty(), error)
            }
        }

        private fun scopeAad(namespace: String, keyId: String): ByteArray {
            val out = ByteArrayOutputStream()
            out.write("lody-e2ee/mobile-kek/v1\u0000".toByteArray(Charsets.UTF_8))
            out.write(namespace.toByteArray(Charsets.UTF_8))
            out.write(0)
            out.write(keyId.toByteArray(Charsets.UTF_8))
            return out.toByteArray()
        }
    }

    private inner class HostPasskeyBridge(
        private val bridge: AndroidPasskeyBridge,
    ) : MobilePasskeyBridge {
        override fun createCredential(challenge: ByteArray, rpId: String, userId: String): ByteArray {
            val activity = activityTracker?.current()
                ?: throw MobileClientException(PasskeyError.NoForegroundActivity.code, "no_foreground_activity")
            return try {
                val result = runBlocking {
                    bridge.createCredential(
                        activity = activity,
                        rpId = rpId,
                        userHandle = userId.toByteArray(Charsets.UTF_8),
                        userName = "Lody recovery vault",
                        challenge = challenge,
                    )
                }
                result.use { reg ->
                    val json = JSONObject()
                        .put("credentialId", reg.credentialId)
                        .put("prfEnabled", reg.prfEnabled)
                    reg.prfFirst?.let {
                        json.put("prfFirstBase64", Base64.getEncoder().encodeToString(it))
                    }
                    json.toString().toByteArray(Charsets.UTF_8)
                }
            } catch (error: PasskeyException) {
                throw MobileClientException(error.error.code, error.message.orEmpty(), error)
            }
        }

        override fun getAssertion(
            challenge: ByteArray,
            rpId: String,
            allowCredentialIds: List<ByteArray>,
        ): ByteArray {
            val activity = activityTracker?.current()
                ?: throw MobileClientException(PasskeyError.NoForegroundActivity.code, "no_foreground_activity")
            val allowB64 = allowCredentialIds.map { AndroidPasskeyBridge.base64UrlEncode(it) }
            return try {
                val result = runBlocking {
                    bridge.getAssertion(
                        activity = activity,
                        rpId = rpId,
                        allowCredentialIds = allowB64,
                        challenge = challenge,
                    )
                }
                result.use { assertion ->
                    val json = JSONObject()
                        .put("credentialId", assertion.credentialId)
                        .put("userVerified", assertion.userVerified)
                        .put("prfFirstBase64", Base64.getEncoder().encodeToString(assertion.prfFirst))
                    assertion.userHandle?.let {
                        json.put("userHandleBase64", Base64.getEncoder().encodeToString(it))
                    }
                    json.toString().toByteArray(Charsets.UTF_8)
                }
            } catch (error: PasskeyException) {
                throw MobileClientException(error.error.code, error.message.orEmpty(), error)
            }
        }
    }

    private inner class HostEventListener(
        private val eventGeneration: Long,
    ) : MobileEventListener {
        private val pendingWipes = ConcurrentHashMap.newKeySet<String>()
        private var catalog = CatalogDelta()
        private var catalogEpoch: Long? = null
        @Volatile private var refreshing = false

        private fun emit(event: RuntimeEvent) {
            if (generation == eventGeneration && attached) mutableEvents.tryEmit(RuntimeEmission(eventGeneration, event))
        }

        private fun runtimeEvent(json: String) {
            if (!attached) return
            if (catalogEpoch != attachedEpoch) {
                catalogEpoch = attachedEpoch
                catalog = CatalogDelta()
                refreshing = false
            }
            val frame = JSONObject(json)
            if (frame.optInt("v") != 1 || frame.optString("kind") != "event" ||
                frame.optString("workspaceId") != scope.workspaceId) return
            val method = frame.getString("method")
            val payload = frame.getJSONObject("payload").put("type", method)
            when (method) {
                "session", "sessionCache", "syncError", "creationOptionsChanged" ->
                    RuntimeProtocol.event(payload)?.let(::emit)
                "machinePresence" -> emit(RuntimeEvent.PresenceUpdated(RuntimeProtocol.parseMachinePresence(payload.toString())))
                "catalogDelta", "synced" -> when (val result = catalog.receive(payload, json.length)) {
                    is CatalogDelta.Result.Committed -> {
                        if (refreshing && result.snapshot == null) return
                        refreshing = false
                        result.snapshot?.let { emit(RuntimeEvent.CatalogUpdated(it)) }
                        emit(result.synced)
                    }
                    CatalogDelta.Result.Limit -> emit(RuntimeEvent.SyncFailed("catalog_limit"))
                    CatalogDelta.Result.Gap -> if (!refreshing) {
                        refreshing = true
                        val client = nativeClient ?: return
                        asyncScope?.launch {
                            if (generation == eventGeneration && attached) {
                                runCatching { client.requestCatalog(scope.workspaceId) }.onFailure {
                                    refreshing = false
                                    emit(RuntimeEvent.SyncFailed("catalog_gap"))
                                }
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }

        @Synchronized
        override fun onClientEvent(event: MobileClientEvent) {
            if (eventGeneration != generation) return
            if (event.seq <= lastEventSeq) return
            lastEventSeq = event.seq

            when (val kind = event.kind) {
                is MobileClientEventKind.Runtime -> try {
                    runtimeEvent(kind.eventJson)
                } catch (_: Exception) {
                    emit(RuntimeEvent.SyncFailed("invalid_runtime_event"))
                }
                is MobileClientEventKind.Status -> {
                    publishState(mapClientStatus(kind.status, eventGeneration))
                }
                is MobileClientEventKind.E2ee -> {
                    val mapped = mapE2eeState(kind.state)
                    if (mapped.workspaceId == scope.workspaceId && !mapped.isReady &&
                        workspaceModePins.mode(scope.workspaceId) == WorkspaceContentMode.E2EE) blockSessions()
                    Diagnostics.record(
                        category = "e2ee",
                        event = "state_changed",
                        fields = buildMap {
                            put("workspace", DiagnosticsStore.correlation(mapped.workspaceId))
                            put("e2eeState", mapped.kind.name.lowercase())
                            DiagnosticsStore.normalizeCode(mapped.reason)?.let { put("failureCode", it) }
                        },
                    )
                    e2eeStore.applyState(mapped)
                    if (mapped.kind == E2eeWorkspaceStateKind.REVOKED) {
                        val genesis = workspaceModePins.genesisHash(mapped.workspaceId)?.takeIf { it.isNotBlank() }
                            ?: mapped.genesisHash?.takeIf { it.isNotBlank() }
                        if (genesis != null) {
                            runCatching { sealedNotificationKeys?.remove(genesis.lowercase()) }
                        }
                        // Both lock and completion emit state again. A Wiped event is terminal.
                        val ws = mapped.workspaceId
                        val tasks = asyncScope ?: return
                        if (mapped.pendingWipe && pendingWipes.add(ws)) {
                            tasks.launch {
                                try {
                                    if (generation != eventGeneration || e2eeStore.state(ws)?.pendingWipe != true) return@launch
                                    runCatching { lockWorkspace(ws, mapped.reason ?: "device_revoked") }
                                    if (generation == eventGeneration) runCatching { completePendingWipe(ws) }
                                } finally {
                                    pendingWipes.remove(ws)
                                }
                            }
                        }
                    }
                }
                is MobileClientEventKind.Catalog -> {
                    when (val cat = kind.event) {
                        is MobileCatalogEvent.WorkspaceAttached -> {
                            if (cat.workspaceId != scope.workspaceId) return
                            val matches = when (val mode = cat.securityMode) {
                                MobileWorkspaceSecurityMode.Plaintext -> workspaceModePins.allowsPlaintextOnlyFeature(cat.workspaceId)
                                is MobileWorkspaceSecurityMode.Encrypted -> workspaceModePins.genesisHash(cat.workspaceId) == mode.genesisHash
                                MobileWorkspaceSecurityMode.Unknown -> false
                            }
                            if (!matches) {
                                blockSessions()
                                publishState(RuntimeStatus(RuntimePhase.FAILED, eventGeneration, failure = "security_mode_mismatch"))
                                return
                            }
                            val modeName = if (cat.securityMode == MobileWorkspaceSecurityMode.Plaintext) "plaintext" else "e2ee"
                            Diagnostics.record(
                                category = "catalog",
                                event = "rust_workspace_attached",
                                fields = mapOf(
                                    "workspace" to DiagnosticsStore.correlation(cat.workspaceId),
                                    "contentMode" to modeName,
                                ),
                            )
                        }
                        is MobileCatalogEvent.WorkspaceDetached -> {
                            if (cat.workspaceId == scope.workspaceId) blockSessions()
                            Diagnostics.record(
                                category = "catalog",
                                event = "rust_workspace_detached",
                                fields = mapOf("workspace" to DiagnosticsStore.correlation(cat.workspaceId)),
                            )
                        }
                        is MobileCatalogEvent.SessionListUpdated -> Unit
                    }
                }
                // Only a matching runtime "synced" frame commits catalog rows.
                is MobileClientEventKind.Session -> Unit
            }
        }

        override fun onExternalDocUpdate(update: MobileExternalDocUpdate) {
            // Today external doc updates remain routed through MobileTodayState / plaintext gate.
        }
    }

    private inner class HostTodayEventListener(
        private val eventGeneration: Long,
        private val callbackScope: CoroutineScope,
    ) : MobileTodayEventListener {
        override fun onTodayEvent(event: MobileTodayEvent) {
            if (eventGeneration != generation) return
            when (event) {
                is MobileTodayEvent.TodayPageUpdated -> {
                    mutableEvents.tryEmit(
                        RuntimeEmission(
                            eventGeneration,
                            RuntimeEvent.TodayPageUpdated(mapTodayPage(event.payload)),
                        ),
                    )
                }
                is MobileTodayEvent.TodayDatesChanged -> {
                    callbackScope.launch {
                        val dates = runCatching {
                            nativeClient?.todayListDates(event.event.workspaceId, event.event.userId)?.dates
                        }.getOrNull().orEmpty()
                        mutableEvents.tryEmit(
                            RuntimeEmission(
                                eventGeneration,
                                RuntimeEvent.TodayDatesChanged(
                                    workspaceId = event.event.workspaceId,
                                    userId = event.event.userId,
                                    dates = dates,
                                ),
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun mapClientStatus(status: MobileClientStatus, gen: Long): RuntimeStatus = when (status) {
        MobileClientStatus.Stopped -> RuntimeStatus(phase = RuntimePhase.STOPPED, generation = gen)
        MobileClientStatus.Starting -> RuntimeStatus(phase = RuntimePhase.STARTING, generation = gen)
        is MobileClientStatus.Ready -> RuntimeStatus(
            phase = if (attached && (status.activeWorkspace == null || status.activeWorkspace == scope.workspaceId))
                RuntimePhase.READY else RuntimePhase.STARTING,
            generation = gen,
        )
        MobileClientStatus.Suspended -> RuntimeStatus(phase = RuntimePhase.SUSPENDED, generation = gen)
        is MobileClientStatus.Degraded -> RuntimeStatus(phase = RuntimePhase.FAILED, generation = gen, failure = status.reason)
    }

    private fun mapE2eeState(state: MobileE2eeState): E2eeWorkspaceState = when (state) {
        is MobileE2eeState.Plaintext -> E2eeWorkspaceState(
            workspaceId = state.workspaceId,
            kind = if (workspaceModePins.allowsPlaintextOnlyFeature(state.workspaceId))
                E2eeWorkspaceStateKind.PLAINTEXT else E2eeWorkspaceStateKind.LOCKED,
        )
        is MobileE2eeState.Revoked -> E2eeWorkspaceState(
            workspaceId = state.workspaceId, kind = E2eeWorkspaceStateKind.REVOKED,
            reason = state.reason, pendingWipe = state.pendingWipe,
        )
        is MobileE2eeState.WaitingForKeys -> E2eeWorkspaceState(
            workspaceId = state.workspaceId, kind = E2eeWorkspaceStateKind.AWAITING_KEYS,
            epoch = state.epoch, sealingHeld = state.sealingHeld,
        )
        is MobileE2eeState.Locked -> E2eeWorkspaceState(
            workspaceId = state.workspaceId,
            kind = E2eeWorkspaceStateKind.LOCKED,
        )
        is MobileE2eeState.Unlocked -> E2eeWorkspaceState(
            workspaceId = state.workspaceId,
            kind = E2eeWorkspaceStateKind.READY,
            genesisHash = state.genesisHash,
        )
        is MobileE2eeState.Pairing -> E2eeWorkspaceState(
            workspaceId = state.workspaceId,
            kind = E2eeWorkspaceStateKind.AWAITING_APPROVAL,
            lookupId = state.lookupId,
        )
        is MobileE2eeState.PendingApproval -> E2eeWorkspaceState(
            workspaceId = state.workspaceId,
            kind = E2eeWorkspaceStateKind.AWAITING_APPROVAL,
            requestId = state.requestId,
        )
        is MobileE2eeState.UpgradeBlocked -> E2eeWorkspaceState(
            workspaceId = state.workspaceId,
            kind = E2eeWorkspaceStateKind.UPGRADE_REQUIRED,
            requiredAtMs = state.requiredAtMs,
            reason = state.reason,
        )
        is MobileE2eeState.PinRejected -> mapPinRejectedState(state.workspaceId, state.reason)
    }

    private fun mapPinRejectedState(workspaceId: String, rawReason: String): E2eeWorkspaceState {
        return when {
            rawReason.startsWith(REASON_UPGRADE_REQUIRED) -> E2eeWorkspaceState(
                workspaceId = workspaceId,
                kind = E2eeWorkspaceStateKind.UPGRADE_REQUIRED,
                reason = rawReason.removePrefix(REASON_UPGRADE_REQUIRED),
            )
            rawReason.startsWith(REASON_PENDING_WIPE) -> E2eeWorkspaceState(
                workspaceId = workspaceId,
                kind = E2eeWorkspaceStateKind.REVOKED,
                reason = rawReason.removePrefix(REASON_PENDING_WIPE),
                pendingWipe = true,
            )
            rawReason.startsWith(REASON_REVOKED) -> E2eeWorkspaceState(
                workspaceId = workspaceId,
                kind = E2eeWorkspaceStateKind.REVOKED,
                reason = rawReason.removePrefix(REASON_REVOKED),
            )
            rawReason.startsWith(REASON_SEALING_HELD) -> E2eeWorkspaceState(
                workspaceId = workspaceId,
                kind = E2eeWorkspaceStateKind.AWAITING_KEYS,
                reason = rawReason.removePrefix(REASON_SEALING_HELD),
                sealingHeld = true,
            )
            rawReason.startsWith(REASON_PAIRING) -> E2eeWorkspaceState(
                workspaceId = workspaceId,
                kind = E2eeWorkspaceStateKind.AWAITING_APPROVAL,
                lookupId = rawReason.removePrefix(REASON_PAIRING).ifBlank { null },
            )
            rawReason.startsWith(REASON_AWAITING_APPROVAL) -> E2eeWorkspaceState(
                workspaceId = workspaceId,
                kind = E2eeWorkspaceStateKind.AWAITING_APPROVAL,
                requestId = rawReason.removePrefix(REASON_AWAITING_APPROVAL).ifBlank { null },
            )
            rawReason.startsWith(REASON_AWAITING_KEYS) -> E2eeWorkspaceState(
                workspaceId = workspaceId,
                kind = E2eeWorkspaceStateKind.AWAITING_KEYS,
                reason = rawReason.removePrefix(REASON_AWAITING_KEYS),
            )
            else -> E2eeWorkspaceState(
                workspaceId = workspaceId,
                kind = E2eeWorkspaceStateKind.ERROR,
                reason = rawReason,
            )
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Native Today (MobileLodyClient <-> TodayModels)
    // ---------------------------------------------------------------------------------------------

    private fun mapTodayPage(raw: MobileTodayPageSnapshotPayload): TodayPageModel = TodayPageModel(
        workspaceId = raw.workspaceId,
        userId = raw.userId,
        date = raw.date,
        visible = raw.visible.map(::mapTodayRow),
        isEmpty = raw.isEmpty,
        canUndo = raw.canUndo,
        canRedo = raw.canRedo,
        syncState = mapTodaySyncState(raw.syncState),
        revision = raw.revision.toInt(),
        focusIntent = raw.focusIntent?.let(::mapTodayFocusIntent),
        snapshotBase64 = raw.snapshotBase64,
    )

    private fun mapTodaySubtree(raw: MobileTodaySubtreePayload): TodaySubtreeModel = TodaySubtreeModel(
        workspaceId = raw.workspaceId,
        userId = raw.userId,
        date = raw.date,
        rootId = raw.rootId,
        exists = raw.exists,
        root = raw.root?.let(::mapTodayRow),
        breadcrumbs = raw.breadcrumbs.map { bc ->
            TodayBreadcrumbItem(
                id = bc.id,
                text = bc.text,
                mentions = bc.mentions.map(::mapTodayMention),
            )
        },
        visible = raw.visible.map(::mapTodayRow),
        isEmpty = raw.isEmpty,
        canUndo = raw.canUndo,
        canRedo = raw.canRedo,
        syncState = mapTodaySyncState(raw.syncState),
        revision = raw.revision.toInt(),
    )

    private fun mapTodayRow(row: MobileTodayRow): TodayNodeRow = TodayNodeRow(
        id = row.id,
        parentId = row.parentId,
        depth = row.depth,
        text = row.text,
        mentions = row.mentions.map(::mapTodayMention),
        collapsed = row.collapsed,
        hasChildren = row.hasChildren,
        descendantCount = row.descendantCount,
        todo = when (row.todo) {
            MobileTodayTodoState.TODO -> TodayTodo.Todo
            MobileTodayTodoState.DONE -> TodayTodo.Done
            null -> null
        },
        kind = when (row.kind) {
            MobileTodayNodeKind.TEXT -> TodayNodeKind.Text
            MobileTodayNodeKind.CODE -> TodayNodeKind.Code
            MobileTodayNodeKind.TABLE -> TodayNodeKind.Table
        },
        lang = row.lang,
        image = row.image?.toToday(),
        table = row.table?.let { grid ->
            TodayGfmTable(
                header = grid.header,
                alignments = grid.header.indices.map { index ->
                    when (grid.align.getOrNull(index)) {
                        MobileTodayTableAlign.CENTER -> TodayTableAlign.Center
                        MobileTodayTableAlign.RIGHT -> TodayTableAlign.End
                        MobileTodayTableAlign.LEFT, null -> TodayTableAlign.Start
                    }
                },
                rows = grid.rows.map { cells -> List(grid.header.size) { index -> cells.getOrElse(index) { "" } } },
            )
        },
    )

    private fun mapTodayMention(mention: MobileTodayMention): TodayMentionRef =
        TodayMentionRef(start = mention.start, kind = mention.kind, id = mention.id)

    private fun mapTodaySyncState(syncState: MobileTodaySyncState): TodaySyncStatus = when (syncState) {
        MobileTodaySyncState.IDLE -> TodaySyncStatus.Idle
        MobileTodaySyncState.SYNCING -> TodaySyncStatus.Syncing
        MobileTodaySyncState.LIVE -> TodaySyncStatus.Live
        MobileTodaySyncState.OFFLINE -> TodaySyncStatus.Offline
    }

    private fun mapTodayFocusIntent(intent: MobileTodayFocusIntent): TodayFocusTarget = when (intent) {
        is MobileTodayFocusIntent.Caret -> TodayFocusTarget.Caret(
            nodeId = intent.nodeId,
            offset = intent.offset,
            toEnd = intent.toEnd,
        )
        is MobileTodayFocusIntent.BlockSelect -> TodayFocusTarget.BlockSelect(intent.nodeIds)
    }

    private fun mapTodayCommand(cmd: TodayCommandInput): MobileTodayCommand {
        fun nativeMentions(mentions: List<TodayMentionRef>): List<MobileTodayMention> =
            mentions.map { MobileTodayMention(start = it.start, kind = it.kind, id = it.id) }

        fun pasteKind(kind: TodayPasteKind): MobileTodayPasteKind = when (kind) {
            TodayPasteKind.PageStart -> MobileTodayPasteKind.PAGE_START
            TodayPasteKind.PageEnd -> MobileTodayPasteKind.PAGE_END
            TodayPasteKind.After -> MobileTodayPasteKind.AFTER
            TodayPasteKind.Text -> MobileTodayPasteKind.TEXT
        }

        return when (cmd) {
            is TodayCommandInput.SetSelection -> MobileTodayCommand.SetSelection(
                nodeId = cmd.nodeId.orEmpty(),
                anchor = cmd.anchor,
                focus = cmd.focus,
                blockSelect = cmd.blockSelect,
            )
            is TodayCommandInput.EditText -> MobileTodayCommand.EditText(
                nodeId = cmd.nodeId,
                text = cmd.text,
                mentions = nativeMentions(cmd.mentions),
                caretOffset = cmd.caretOffset,
            )
            is TodayCommandInput.InsertFirst -> MobileTodayCommand.InsertFirst(
                text = cmd.text.orEmpty(),
                parentId = cmd.parentId,
            )
            is TodayCommandInput.Split -> MobileTodayCommand.Split(
                nodeId = cmd.nodeId,
                offset = cmd.offset,
                intoChildren = cmd.intoChildren,
            )
            is TodayCommandInput.EnterOnEmpty -> MobileTodayCommand.EnterOnEmpty(cmd.nodeId, cmd.within)
            is TodayCommandInput.MergeWithPrevious -> MobileTodayCommand.MergeWithPrevious(cmd.nodeId, cmd.within)
            is TodayCommandInput.MergeWithNext -> MobileTodayCommand.MergeWithNext(cmd.nodeId, cmd.within)
            is TodayCommandInput.Indent -> MobileTodayCommand.Indent(cmd.ids)
            is TodayCommandInput.Outdent -> MobileTodayCommand.Outdent(cmd.ids, cmd.within)
            is TodayCommandInput.MoveUp -> MobileTodayCommand.MoveUp(cmd.ids)
            is TodayCommandInput.MoveDown -> MobileTodayCommand.MoveDown(cmd.ids)
            is TodayCommandInput.MoveTo -> MobileTodayCommand.MoveTo(cmd.ids, cmd.parentId, cmd.index)
            is TodayCommandInput.MoveAcross -> MobileTodayCommand.MoveAcross(
                ids = cmd.ids,
                targetDate = cmd.targetDate,
                parentId = cmd.parentId,
                index = cmd.index,
                within = cmd.within,
            )
            is TodayCommandInput.CycleTodo -> MobileTodayCommand.CycleTodo(cmd.ids)
            is TodayCommandInput.SetTodo -> MobileTodayCommand.SetTodo(
                ids = cmd.ids,
                state = when (cmd.state.trim().lowercase()) {
                    "todo" -> MobileTodaySetTodoState.TODO
                    "done" -> MobileTodaySetTodoState.DONE
                    else -> MobileTodaySetTodoState.NONE
                },
            )
            is TodayCommandInput.SetCollapsed -> MobileTodayCommand.SetCollapsed(cmd.nodeId, cmd.collapsed)
            is TodayCommandInput.DeleteNodes -> MobileTodayCommand.DeleteNodes(cmd.ids, cmd.within)
            is TodayCommandInput.InsertMention -> MobileTodayCommand.InsertMention(
                nodeId = cmd.nodeId,
                offset = cmd.offset,
                deleteCount = cmd.deleteCount,
                kind = cmd.kind,
                id = cmd.id,
            )
            is TodayCommandInput.InsertMentionNode -> MobileTodayCommand.InsertMentionNode(
                parentId = cmd.parentId,
                index = cmd.index,
                kind = cmd.kind,
                id = cmd.id,
            )
            is TodayCommandInput.ConvertToMention -> MobileTodayCommand.ConvertToMention(
                nodeId = cmd.nodeId,
                kind = cmd.kind,
                id = cmd.id,
                expectedText = cmd.expectedText,
                expectedMentions = nativeMentions(cmd.expectedMentions),
            )
            is TodayCommandInput.PasteText -> MobileTodayCommand.PasteText(
                positionKind = pasteKind(cmd.positionKind),
                nodeId = cmd.nodeId,
                offset = cmd.offset,
                text = cmd.text,
            )
            is TodayCommandInput.PasteFragments -> MobileTodayCommand.PasteFragments(
                positionKind = pasteKind(cmd.positionKind),
                nodeId = cmd.nodeId,
                offset = cmd.offset,
                fragmentsJson = cmd.fragmentsJson,
            )
            TodayCommandInput.Undo -> MobileTodayCommand.Undo
            TodayCommandInput.Redo -> MobileTodayCommand.Redo
        }
    }

    // ---------------------------------------------------------------------------------------------
    // General RuntimeCommand JSON bridge
    // ---------------------------------------------------------------------------------------------

    internal fun encodeRuntimeCommand(command: RuntimeCommand): String =
        encodeRustRuntimeCommand(scope, command, preferRoost())

    internal fun decodeRuntimeResult(command: RuntimeCommand, rawReply: String): RuntimeResult =
        decodeRustRuntimeResult(command, rawReply)

    private fun mapRustException(error: Throwable): LodyRuntimeException =
        mapRustClientException(error)

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    companion object {
        const val MOBILE_JSON_SCHEMA_VERSION = 1

        private const val REASON_UPGRADE_REQUIRED = "upgrade_required:"

        /** A ledger device id is 32 bytes, hex encoded. */
        private val LEDGER_DEVICE_ID_HEX = Regex("^[0-9a-fA-F]{64}$")
        private const val REASON_PENDING_WIPE = "pending_wipe:"
        private const val REASON_REVOKED = "revoked:"
        private const val REASON_SEALING_HELD = "sealing_held:"
        private const val REASON_PAIRING = "pairing:"
        private const val REASON_AWAITING_APPROVAL = "awaiting_approval:"
        private const val REASON_AWAITING_KEYS = "awaiting_keys:"

        private fun accountDirectory(id: String): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }

        @Synchronized
        private fun installationId(context: Context): String {
            val prefs = context.getSharedPreferences("lody.rust", Context.MODE_PRIVATE)
            return prefs.getString("instanceId", null) ?: java.util.UUID.randomUUID().toString().also {
                check(prefs.edit().putString("instanceId", it).commit())
            }
        }

        fun rustRepoDirectory(context: Context): File =
            File(context.noBackupFilesDir, "rust-repo${BackendEnvironment.storageSuffix}")
    }
}

internal fun encodeRustRuntimeCommand(scope: RuntimeScope, command: RuntimeCommand, preferRoost: Boolean = false): String {
    val extendedRuntime: Pair<String, JSONObject>? = when (command) {
        is RuntimeCommand.ListDir -> "listDir" to JSONObject()
            .put("workspaceId", scope.workspaceId)
            .put("userId", scope.accountId)
            .put("sessionId", command.sessionId)
            .put("relativePath", command.relativePath)
            .apply {
                command.cursor?.trim()?.takeIf { it.isNotEmpty() }?.let { put("cursor", it) }
                app.lody.android.runtime.CodeCollabPaging.clampLimit(command.limit)?.let { put("limit", it) }
            }
        is RuntimeCommand.WorkspaceChanges -> "workspaceChanges" to JSONObject()
            .put("workspaceId", scope.workspaceId)
            .put("sessionId", command.sessionId)
            .apply {
                command.scope?.wire?.let { put("scope", it) }
                command.cursor?.trim()?.takeIf { it.isNotEmpty() }?.let { put("cursor", it) }
                app.lody.android.runtime.CodeCollabPaging.clampLimit(command.limit)?.let { put("limit", it) }
            }
        is RuntimeCommand.FileDiff -> "fileDiff" to JSONObject()
            .put("workspaceId", scope.workspaceId)
            .put("sessionId", command.sessionId)
            .put("path", command.path)
            .apply {
                command.scope?.wire?.let { put("scope", it) }
                command.cursor?.trim()?.takeIf { it.isNotEmpty() }?.let { put("cursor", it) }
            }
        is RuntimeCommand.TurnDiff -> "turnDiff" to JSONObject()
            .put("workspaceId", scope.workspaceId)
            .put("sessionId", command.sessionId)
            .put("entryId", command.entryId)
            .put("path", command.path)
            .apply {
                command.cursor?.trim()?.takeIf { it.isNotEmpty() }?.let { put("cursor", it) }
            }
        is RuntimeCommand.ReadFile -> "readFile" to JSONObject()
            .put("workspaceId", scope.workspaceId)
            .put("sessionId", command.sessionId)
            .put("path", command.path)
        is RuntimeCommand.ReadFileChunk -> "readFileChunk" to JSONObject()
            .put("workspaceId", scope.workspaceId)
            .put("sessionId", command.sessionId)
            .put("path", command.path)
            .put("offset", command.offset)
            .apply {
                command.revision?.takeIf { it.isNotEmpty() }?.let { put("revision", it) }
            }
        is RuntimeCommand.MarkRead -> "markSessionRead" to JSONObject()
            .put("workspaceId", scope.workspaceId)
            .put("sessionId", command.id)
            .apply {
                command.lastReadAt?.let { put("lastReadAt", it) }
                command.seenFailedUserMsgId?.takeIf { it.isNotEmpty() }?.let { put("seenFailedUserMsgId", it) }
            }
        is RuntimeCommand.MarkUnread -> "markSessionUnread" to JSONObject()
            .put("workspaceId", scope.workspaceId)
            .put("sessionId", command.id)
        is RuntimeCommand.GitHosts -> "gitHosts" to app.lody.android.runtime.GitHostsJson.request(command.action)
            .put("workspaceId", scope.workspaceId)
            .put("userId", scope.accountId)
        else -> sessionCall(scope, command, preferRoost)
    }
    val (action, payload) = extendedRuntime ?: throw LodyRuntimeException(
        RuntimeFault("unsupported_command", RuntimeErrorCategory.UNSUPPORTED),
    )
    return runtimeEnvelope(action, payload)
}

internal fun runtimeEnvelope(action: String, payload: JSONObject): String =
    JSONObject().put("schemaVersion", RustCloudRuntime.MOBILE_JSON_SCHEMA_VERSION)
        .put("command", JSONObject()
            .put("domain", "extended").put("namespace", "runtime")
            .put("schema_version", RustCloudRuntime.MOBILE_JSON_SCHEMA_VERSION)
            .put("action", action).put("payload", payload))
        .toString()

internal fun decodeRustRuntimeResult(command: RuntimeCommand, rawReply: String): RuntimeResult {
    val envelope = JSONObject(rawReply)
    val reply = envelope.getJSONObject("reply")
    val data = reply.optJSONObject("data") ?: reply
    return sessionResult(command, data) ?: when (command) {
        is RuntimeCommand.ListDir -> RuntimeResult.Directory(RuntimeProtocol.directory(data))
        is RuntimeCommand.WorkspaceChanges -> RuntimeResult.WorkspaceChanges(RuntimeProtocol.workspaceChanges(data))
        is RuntimeCommand.FileDiff, is RuntimeCommand.TurnDiff -> RuntimeResult.Diff(RuntimeProtocol.diff(data))
        is RuntimeCommand.ReadFile -> RuntimeResult.File(RuntimeProtocol.file(data, command.path))
        is RuntimeCommand.ReadFileChunk -> RuntimeResult.FileChunkResult(RuntimeProtocol.fileChunk(data, command.path))
        is RuntimeCommand.GitHosts -> RuntimeResult.GitHosts(app.lody.android.runtime.GitHostsJson.outcome(data))
        else -> RuntimeResult.Accepted
    }
}

/** Commands that need a vault holding workspace keys; see [RecoveryBackupSupport]. */
private val RecoveryBackupActions = setOf(
    "vault_create",
    "vault_unlock",
    "vault_add_slot",
    "vault_remove_slot",
    "create_group",
)
private val RUST_PERMISSION_DETAIL_CODES = setOf("permission_denied", "forbidden", "unauthorized")
private val RUST_STALE_DETAIL_CODES = setOf("stale", "context_mismatch", "handle_expired", "invalid_cursor", "cursor_expired")
private val RUST_ARCHIVED_DETAIL_CODES = setOf("session_archived")
private val RUST_TRAILING_TOKEN_REGEX = Regex("""([A-Za-z0-9_]+)\s*$""")

internal fun mapRustClientException(error: Throwable): LodyRuntimeException {
    if (error is LodyRuntimeException) return error
    val mobileError = error as? MobileClientException
    val rawCode = mobileError?.code?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "rust_runtime_error"
    val trailingToken = mobileError?.message
        ?.let { RUST_TRAILING_TOKEN_REGEX.find(it)?.groupValues?.getOrNull(1)?.lowercase() }
    val resolvedCode = when {
        rawCode in RUST_PERMISSION_DETAIL_CODES || rawCode in RUST_STALE_DETAIL_CODES || rawCode in RUST_ARCHIVED_DETAIL_CODES -> rawCode
        trailingToken != null && (
            trailingToken in RUST_PERMISSION_DETAIL_CODES ||
                trailingToken in RUST_STALE_DETAIL_CODES ||
                trailingToken in RUST_ARCHIVED_DETAIL_CODES ||
                trailingToken == "budget_too_small"
            ) -> trailingToken
        else -> rawCode
    }
    val category = when {
        resolvedCode in RUST_PERMISSION_DETAIL_CODES -> RuntimeErrorCategory.AUTH
        resolvedCode in RUST_ARCHIVED_DETAIL_CODES -> RuntimeErrorCategory.BUSINESS
        resolvedCode in RUST_STALE_DETAIL_CODES || rawCode == "conflict" -> RuntimeErrorCategory.CANCELLED
        resolvedCode == "budget_too_small" -> RuntimeErrorCategory.RUNTIME
        rawCode == "capability_unavailable" || rawCode == "unsupported" -> RuntimeErrorCategory.UNSUPPORTED
        rawCode == "timeout" || rawCode == "upstream_unavailable" || rawCode == "rate_limited" -> RuntimeErrorCategory.NETWORK
        else -> RuntimeErrorCategory.RUNTIME
    }
    return LodyRuntimeException(RuntimeFault(resolvedCode, category), cause = error)
}
