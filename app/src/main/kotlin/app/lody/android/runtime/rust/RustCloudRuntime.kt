package app.lody.android.runtime.rust

import android.content.Context
import android.util.Base64
import app.lody.android.BackendEnvironment
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.auth.WorkspaceModePins
import app.lody.android.e2ee.AndroidKeystoreKekCustody
import app.lody.android.e2ee.AndroidPasskeyBridge
import app.lody.android.e2ee.CustodyException
import app.lody.android.e2ee.E2eeApprovalState
import app.lody.android.e2ee.E2eeAttachmentToken
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eeCommandGateway
import app.lody.android.e2ee.E2eeCreateVaultRequest
import app.lody.android.e2ee.E2eeCreateVaultResult
import app.lody.android.e2ee.E2eeDeviceInfo
import app.lody.android.e2ee.E2eeMemberSecurityInfo
import app.lody.android.e2ee.E2eeMachineOffer
import app.lody.android.e2ee.E2eePairingCodeResult
import app.lody.android.e2ee.E2eePairingSubmitResult
import app.lody.android.e2ee.E2eePendingInvite
import app.lody.android.e2ee.E2eePendingJoinRequest
import app.lody.android.e2ee.E2eeRecoveryVaultSummary
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.E2eeWorkspaceState
import app.lody.android.e2ee.E2eeWorkspaceStateKind
import app.lody.android.e2ee.ForegroundActivityTracker
import app.lody.android.e2ee.PasskeyError
import app.lody.android.e2ee.PasskeyException
import app.lody.android.e2ee.settings.E2eeCreatedInvite
import app.lody.android.e2ee.settings.E2eeExtendedGateway
import app.lody.android.e2ee.settings.E2eeInviteRecord
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicy
import app.lody.android.e2ee.settings.E2eeMachineSharingPolicyUpdate
import app.lody.android.e2ee.settings.E2eePasskeyVaultItem
import app.lody.android.e2ee.settings.E2eeSecurityEventItem
import app.lody.android.e2ee.settings.MachineSharingAccessMode
import app.lody.android.e2ee.settings.MachineSharingRule
import app.lody.android.runtime.BillingProvider
import app.lody.android.runtime.CatalogJson
import app.lody.android.runtime.CloudRuntime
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Rust/UniFFI implementation of [CloudRuntime] backed by `lody-mobile-uniffi` (`#4148`).
 *
 * Isolates all native persistence inside `noBackupFilesDir/rust-repo<suffix>/`, wires host
 * authentication, [AndroidKeystoreKekCustody], [AndroidPasskeyBridge], and [E2eeSessionStore],
 * and keeps JSON command/reply serialization encapsulated behind [CloudRuntime].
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
    ) : this(
        scope = scope,
        rustDataDir = rustRepoDirectory(context),
        workspaceModePins = workspaceModePins,
        e2eeStore = e2eeStore,
        kekCustody = kekCustody,
        passkeyBridge = passkeyBridge,
        activityTracker = activityTracker,
        authTokenProvider = authTokenProvider,
        billing = billing,
    )

    private val lifecycleMutex = Mutex()
    private var nativeClient: NativeLodyClient? = null
    private var generation = 0L
    private var lastEventSeq = 0L

    private val mutableState = MutableStateFlow(RuntimeStatus())
    override val state: StateFlow<RuntimeStatus> = mutableState.asStateFlow()

    private val mutableEvents = MutableSharedFlow<RuntimeEmission>(extraBufferCapacity = 64)
    override val events: Flow<RuntimeEmission> = mutableEvents.asSharedFlow()

    override suspend fun start() {
        lifecycleMutex.withLock {
            if (nativeClient != null) return
            workspaceModePins.requireRuntimeAllowed(scope.workspaceId)
            val nextGeneration = ++generation
            lastEventSeq = 0L
            mutableState.value = RuntimeStatus(phase = RuntimePhase.STARTING, generation = nextGeneration)

            val client = withContext(ioDispatcher) {
                if (!rustDataDir.isDirectory && !rustDataDir.mkdirs()) {
                    throw LodyRuntimeException(RuntimeFault("rust_data_dir_unavailable", RuntimeErrorCategory.RUNTIME))
                }
                val created = try {
                    clientFactory.create(
                        MobileClientConfig(
                            serverId = serverId,
                            baseDataDir = rustDataDir.absolutePath,
                            initialWorkspaceId = scope.workspaceId,
                            readOnlyOffline = false,
                        ),
                    )
                } catch (runtime: LodyRuntimeException) {
                    throw runtime
                } catch (error: Throwable) {
                    throw mapRustException(error)
                }

                try {
                    created.start(
                        authBridge = HostAuthBridge(),
                        kekCustody = HostKekCustodyBridge(),
                        passkeyBridge = passkeyBridge?.let { HostPasskeyBridge(it) },
                        eventListener = HostEventListener(nextGeneration),
                    )
                    if (workspaceModePins.mode(scope.workspaceId) == WorkspaceContentMode.PLAINTEXT) {
                        created.verifyPlaintextWorkspace(scope.workspaceId)
                    }
                    created
                } catch (error: Throwable) {
                    runCatching { created.stop() }
                    throw mapRustException(error)
                }
            }

            nativeClient = client
            e2eeStore.commandGateway = this
            val ready = mapClientStatus(client.status(), nextGeneration)
            mutableState.value = ready
        }
    }

    override suspend fun setActive(active: Boolean) {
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
                    mutableState.value = mapClientStatus(client.status(), generation)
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
                    mutableState.value = mapClientStatus(client.status(), generation)
                } catch (error: Throwable) {
                    throw mapRustException(error)
                }
            }
        }
    }

    override suspend fun trimMemory(maxBytes: Long, maxRooms: Int) {
        val client = nativeClient ?: return
        withContext(ioDispatcher) {
            runCatching { client.trimMemory(maxBytes, maxRooms) }
        }
    }

    override suspend fun lockE2ee(workspaceId: String?, reason: String) {
        val client = nativeClient ?: return
        withContext(ioDispatcher) {
            runCatching { client.lock(workspaceId, reason) }
        }
    }

    override suspend fun stop() {
        lifecycleMutex.withLock {
            val client = nativeClient ?: run {
                mutableState.value = RuntimeStatus(phase = RuntimePhase.STOPPED, generation = generation)
                return
            }
            nativeClient = null
            if (e2eeStore.commandGateway === this) {
                e2eeStore.commandGateway = null
            }
            withContext(ioDispatcher) {
                runCatching { client.stop() }
            }
            mutableState.value = RuntimeStatus(phase = RuntimePhase.STOPPED, generation = generation)
        }
    }

    override suspend fun execute(command: RuntimeCommand): RuntimeResult {
        val client = nativeClient ?: throw LodyRuntimeException(
            RuntimeFault("runtime_stopped", RuntimeErrorCategory.CANCELLED),
        )
        if (command is RuntimeCommand.Ping) {
            val status = withContext(ioDispatcher) { client.status() }
            return RuntimeResult.Pong(status is MobileClientStatus.Ready)
        }
        if (command is RuntimeCommand.WorkspacePlan) {
            val ent = runCatching { billing?.entitlement(scope) }.getOrNull()
            return RuntimeResult.Plan(ent?.optString("effectivePlanTier")?.ifBlank { null })
        }

        val commandJson = encodeRuntimeCommand(command)
        val rawReply = withContext(ioDispatcher) {
            try {
                client.executeJson(commandJson)
            } catch (error: Throwable) {
                throw mapRustException(error)
            }
        }
        return decodeRuntimeResult(command, rawReply)
    }

    // --- E2eeCommandGateway ---

    override suspend fun startPairing(workspaceId: String): E2eePairingCodeResult {
        val data = executeE2eeAction("start_pairing", workspaceId)
        return E2eePairingCodeResult(
            code = data.optString("code"),
            lookupId = data.opt("lookupId") as? String,
            expiresAtMs = (data.opt("expiresAtMs") as? Number)?.toLong(),
        )
    }

    override suspend fun submitPairingCode(code: String): E2eePairingSubmitResult {
        val data = executeE2eeAction("submit_pairing_code", scope.workspaceId, JSONObject().put("code", code))
        return E2eePairingSubmitResult(
            workspaceId = data.opt("workspaceId") as? String,
            requestId = data.opt("requestId") as? String,
            safetyNumber = data.opt("safetyNumber") as? String,
            completed = data.optBoolean("completed", false),
        )
    }

    override suspend fun cancelPairing(workspaceId: String) {
        executeE2eeAction("cancel_pairing", workspaceId)
    }

    override suspend fun checkRecoveryVault(workspaceId: String?): E2eeRecoveryVaultSummary {
        val data = executeE2eeAction("check_recovery_vault", workspaceId ?: scope.workspaceId)
        return E2eeRecoveryVaultSummary(
            exists = data.optBoolean("exists", false),
            hasPasskey = data.optBoolean("hasPasskey", false),
            hasRecoveryFile = data.optBoolean("hasRecoveryFile", false),
            hasPassword = data.optBoolean("hasPassword", false),
            vaultId = data.opt("vaultId") as? String,
        )
    }

    override suspend fun unlockWithPasskey(
        workspaceId: String?,
        credentialId: String,
        userHandle: ByteArray?,
        prfFirst: ByteArray,
    ) {
        val payload = JSONObject()
            .put("credentialId", credentialId)
            .put("prfFirstBase64", Base64.encodeToString(prfFirst, Base64.NO_WRAP))
        if (userHandle != null) {
            payload.put("userHandleBase64", Base64.encodeToString(userHandle, Base64.NO_WRAP))
        }
        executeE2eeAction("unlock_with_passkey", workspaceId ?: scope.workspaceId, payload)
    }

    override suspend fun unlockWithRecoveryFile(workspaceId: String?, fileBytes: ByteArray) {
        val payload = JSONObject().put("fileBase64", Base64.encodeToString(fileBytes, Base64.NO_WRAP))
        executeE2eeAction("unlock_with_recovery_file", workspaceId ?: scope.workspaceId, payload)
    }

    override suspend fun unlockWithPassword(workspaceId: String?, password: CharArray) {
        val payload = JSONObject().put("password", String(password))
        executeE2eeAction("unlock_with_password", workspaceId ?: scope.workspaceId, payload)
    }

    override suspend fun createRecoveryVault(request: E2eeCreateVaultRequest): E2eeCreateVaultResult {
        val payload = JSONObject()
        request.password?.let { payload.put("password", String(it)) }
        request.passkeyCredentialId?.let { payload.put("passkeyCredentialId", it) }
        request.passkeyPrfOutput?.let {
            payload.put("passkeyPrfBase64", Base64.encodeToString(it, Base64.NO_WRAP))
        }
        val data = executeE2eeAction("create_recovery_vault", request.workspaceId ?: scope.workspaceId, payload)
        val fileBytes = Base64.decode(data.optString("recoveryFileBase64"), Base64.DEFAULT)
        return E2eeCreateVaultResult(
            vaultId = data.optString("vaultId"),
            recoveryFileBytes = fileBytes,
        )
    }

    override suspend fun listPendingApprovals(workspaceId: String): List<E2eePendingJoinRequest> {
        val data = executeE2eeAction("list_pending_approvals", workspaceId)
        val rows = data.optJSONArray("requests") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val obj = rows.optJSONObject(i) ?: return@mapNotNull null
            E2eePendingJoinRequest(
                requestId = obj.optString("requestId"),
                deviceId = obj.optString("deviceId"),
                deviceName = obj.optString("deviceName").ifBlank { "Device" },
                platform = obj.opt("platform") as? String,
                safetyNumber = obj.opt("safetyNumber") as? String,
                createdAtMs = (obj.opt("createdAtMs") as? Number)?.toLong(),
                machineStatus = obj.opt("machineStatus") as? String,
            )
        }
    }

    override suspend fun decideApproval(
        workspaceId: String,
        requestId: String,
        approve: Boolean,
        verified: Boolean,
    ) {
        executeE2eeAction(
            action = if (approve) "approve_device" else "reject_device",
            workspaceId = workspaceId,
            payload = JSONObject().put("requestId", requestId).put("verified", verified),
        )
    }

    override suspend fun listDevices(workspaceId: String): List<E2eeDeviceInfo> {
        val data = executeE2eeAction("list_devices", workspaceId)
        val rows = data.optJSONArray("devices") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val obj = rows.optJSONObject(i) ?: return@mapNotNull null
            E2eeDeviceInfo(
                deviceId = obj.optString("deviceId"),
                name = obj.optString("name").ifBlank { "Device" },
                platform = obj.opt("platform") as? String,
                isCurrentDevice = obj.optBoolean("isCurrentDevice", false),
                isMachine = obj.optBoolean("isMachine", false),
                safetyNumber = obj.opt("safetyNumber") as? String,
                lastSeenAtMs = (obj.opt("lastSeenAtMs") as? Number)?.toLong(),
                revoked = obj.optBoolean("revoked", false),
            )
        }
    }

    override suspend fun revokeDevice(workspaceId: String, deviceId: String) {
        executeE2eeAction("revoke_device", workspaceId, JSONObject().put("deviceId", deviceId))
    }

    override suspend fun listSecurityMembers(workspaceId: String): List<E2eeMemberSecurityInfo> {
        val data = executeE2eeAction("list_members", workspaceId)
        val rows = data.optJSONArray("members") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val obj = rows.optJSONObject(i) ?: return@mapNotNull null
            E2eeMemberSecurityInfo(
                userId = obj.optString("userId"),
                displayName = obj.optString("displayName"),
                role = obj.opt("role") as? String,
                deviceCount = obj.optInt("deviceCount", 0),
                verified = obj.optBoolean("verified", false),
                isCurrentUser = obj.optBoolean("isCurrentUser", false),
            )
        }
    }

    override suspend fun removeSecurityMember(workspaceId: String, userId: String) {
        executeE2eeAction("remove_member", workspaceId, JSONObject().put("userId", userId))
    }

    override suspend fun rotateEpochKey(workspaceId: String): Int {
        val data = executeE2eeAction("rotate_keys", workspaceId)
        return data.optInt("epoch", 0)
    }

    override suspend fun listMachineOffers(workspaceId: String): List<E2eeMachineOffer> {
        val data = executeE2eeAction("list_machine_offers", workspaceId)
        val rows = data.optJSONArray("offers") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val obj = rows.optJSONObject(i) ?: return@mapNotNull null
            E2eeMachineOffer(
                machineId = obj.optString("machineId"),
                name = obj.optString("name"),
                status = obj.optString("status"),
                fingerprint = obj.opt("fingerprint") as? String,
                createdAtMs = (obj.opt("createdAtMs") as? Number)?.toLong(),
            )
        }
    }

    override suspend fun decideMachineOffer(workspaceId: String, machineId: String, approve: Boolean) {
        executeE2eeAction(
            action = if (approve) "approve_machine" else "reject_machine",
            workspaceId = workspaceId,
            payload = JSONObject().put("machineId", machineId),
        )
    }

    override suspend fun lockWorkspace(workspaceId: String, reason: String) {
        lockE2ee(workspaceId, reason)
    }

    override suspend fun lockAll(reason: String) {
        lockE2ee(null, reason)
    }

    override suspend fun acceptInvite(invite: E2eePendingInvite): String {
        val payload = JSONObject()
            .put("inviteId", invite.inviteId)
            .apply {
                invite.offerJson?.let { put("offerJson", it) }
                invite.secret?.let { put("secret", it) }
            }
        val data = executeE2eeAction("accept_invite", invite.workspaceId ?: scope.workspaceId, payload)
        return data.optString("workspaceId", invite.workspaceId ?: scope.workspaceId)
    }

    override suspend fun createEncryptedWorkspace(name: String): String {
        val data = executeE2eeAction("create_workspace", scope.workspaceId, JSONObject().put("name", name))
        return data.optString("workspaceId")
    }

    override suspend fun refreshAttachmentToken(workspaceId: String): E2eeAttachmentToken? {
        val data = runCatching { executeE2eeAction("attachment_token", workspaceId) }.getOrNull() ?: return null
        val token = data.optString("token")
        val expiresAtMs = data.optLong("expiresAtMs", 0L)
        if (token.isBlank() || expiresAtMs <= 0L) return null
        return E2eeAttachmentToken(token, expiresAtMs)
    }

    // --- E2eeExtendedGateway ---

    override suspend fun listRecoveryPasskeys(workspaceId: String?): List<E2eePasskeyVaultItem> {
        val data = executeE2eeAction("list_recovery_passkeys", workspaceId ?: scope.workspaceId)
        val rows = data.optJSONArray("passkeys") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val obj = rows.optJSONObject(i) ?: return@mapNotNull null
            val id = obj.optString("credentialId")
            if (id.isBlank()) return@mapNotNull null
            E2eePasskeyVaultItem(
                credentialId = id,
                label = obj.optString("label").ifBlank { "Passkey" },
                createdAtMs = (obj.opt("createdAtMs") as? Number)?.toLong(),
                lastUsedAtMs = (obj.opt("lastUsedAtMs") as? Number)?.toLong(),
                prfEnabled = obj.optBoolean("prfEnabled", true),
            )
        }
    }

    override suspend fun addRecoveryPasskey(
        workspaceId: String?,
        label: String?,
        credentialId: String,
        prfFirst: ByteArray,
    ) {
        try {
            val payload = JSONObject()
                .put("credentialId", credentialId)
                .put("prfFirstBase64", Base64.encodeToString(prfFirst, Base64.NO_WRAP))
                .apply {
                    if (!label.isNullOrBlank()) put("label", label.trim())
                }
            executeE2eeAction("add_recovery_passkey", workspaceId ?: scope.workspaceId, payload)
        } finally {
            prfFirst.fill(0)
        }
    }

    override suspend fun removeRecoveryPasskey(workspaceId: String?, credentialId: String) {
        executeE2eeAction(
            "remove_recovery_passkey",
            workspaceId ?: scope.workspaceId,
            JSONObject().put("credentialId", credentialId),
        )
    }

    override suspend fun exportRecoveryFile(workspaceId: String?): ByteArray {
        val data = executeE2eeAction("export_recovery_file", workspaceId ?: scope.workspaceId)
        val b64 = data.optString("recoveryFileBase64")
        if (b64.isBlank()) throw E2eeCommandFailure("invalid_recovery_file")
        return Base64.decode(b64, Base64.DEFAULT)
    }

    override suspend fun listSecurityEvents(workspaceId: String?): List<E2eeSecurityEventItem> {
        val data = executeE2eeAction("list_security_events", workspaceId ?: scope.workspaceId)
        val rows = data.optJSONArray("events") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val obj = rows.optJSONObject(i) ?: return@mapNotNull null
            E2eeSecurityEventItem(
                id = obj.optString("id").ifBlank { "ev-$i" },
                kind = obj.optString("kind").ifBlank { "event" },
                summary = obj.optString("summary"),
                actorName = (obj.opt("actorName") as? String)?.ifBlank { null },
                deviceName = (obj.opt("deviceName") as? String)?.ifBlank { null },
                timestampMs = (obj.opt("timestampMs") as? Number)?.toLong() ?: 0L,
            )
        }
    }

    override suspend fun listPendingInvites(workspaceId: String): List<E2eeInviteRecord> {
        val data = executeE2eeAction("list_invites", workspaceId)
        val rows = data.optJSONArray("invites") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            val obj = rows.optJSONObject(i) ?: return@mapNotNull null
            val inviteId = obj.optString("inviteId")
            if (inviteId.isBlank()) return@mapNotNull null
            E2eeInviteRecord(
                inviteId = inviteId,
                role = obj.optString("role").ifBlank { "member" },
                createdByName = (obj.opt("createdByName") as? String)?.ifBlank { null },
                createdAtMs = (obj.opt("createdAtMs") as? Number)?.toLong(),
                expiresAtMs = (obj.opt("expiresAtMs") as? Number)?.toLong(),
                status = obj.optString("status").ifBlank { "pending" },
            )
        }
    }

    override suspend fun createInviteLink(workspaceId: String, role: String): E2eeCreatedInvite {
        val data = executeE2eeAction("create_invite", workspaceId, JSONObject().put("role", role))
        val inviteId = data.optString("inviteId")
        val url = data.optString("inviteUrl").ifBlank { data.optString("url") }
        if (url.isBlank()) throw E2eeCommandFailure("invite_generation_failed")
        return E2eeCreatedInvite(inviteId = inviteId, urlChars = url.toCharArray())
    }

    override suspend fun revokeInvite(workspaceId: String, inviteId: String) {
        executeE2eeAction("revoke_invite", workspaceId, JSONObject().put("inviteId", inviteId))
    }

    override suspend fun verifySafetyNumber(
        workspaceId: String,
        peerId: String?,
        deviceId: String?,
        safetyNumber: String,
    ): Boolean {
        val payload = JSONObject().put("safetyNumber", safetyNumber).apply {
            if (!peerId.isNullOrBlank()) put("peerId", peerId)
            if (!deviceId.isNullOrBlank()) put("deviceId", deviceId)
        }
        val data = executeE2eeAction("verify_safety_number", workspaceId, payload)
        return data.optBoolean("verified", true)
    }

    override suspend fun submitMachineOfferCode(workspaceId: String, offerCode: String): E2eeMachineOffer {
        val data = executeE2eeAction(
            "submit_machine_offer",
            workspaceId,
            JSONObject().put("code", offerCode),
        )
        return E2eeMachineOffer(
            machineId = data.optString("machineId"),
            name = data.optString("name").ifBlank { "Machine" },
            status = data.optString("status").ifBlank { "pending" },
            fingerprint = (data.opt("fingerprint") as? String)?.ifBlank { null },
            createdAtMs = (data.opt("createdAtMs") as? Number)?.toLong(),
        )
    }

    override suspend fun getMachineSharingPolicy(workspaceId: String): E2eeMachineSharingPolicy {
        val data = executeE2eeAction("get_machine_sharing_policy", workspaceId)
        return parseMachineSharingPolicy(workspaceId, data)
    }

    override suspend fun updateMachineSharingPolicy(
        workspaceId: String,
        update: E2eeMachineSharingPolicyUpdate,
    ): E2eeMachineSharingPolicy {
        val rulesJson = JSONArray()
        for (rule in update.machineRules) {
            rulesJson.put(
                JSONObject()
                    .put("machineId", rule.machineId)
                    .put("machineName", rule.machineName)
                    .put("sharedWithWorkspace", rule.sharedWithWorkspace)
                    .put("allowAgentExecution", rule.allowAgentExecution),
            )
        }
        val payload = JSONObject()
            .put("version", E2eeMachineSharingPolicy.POLICY_VERSION_V4)
            .put("defaultAccess", update.defaultAccess.wire)
            .put("autoShareNewMachines", update.autoShareNewMachines)
            .put("allowMemberMachineCreation", update.allowMemberMachineCreation)
            .put("machineRules", rulesJson)
        val data = executeE2eeAction("update_machine_sharing_policy", workspaceId, payload)
        return if (data.has("defaultAccess") || data.has("version")) {
            parseMachineSharingPolicy(workspaceId, data)
        } else {
            E2eeMachineSharingPolicy(
                version = E2eeMachineSharingPolicy.POLICY_VERSION_V4,
                workspaceId = workspaceId,
                defaultAccess = update.defaultAccess,
                autoShareNewMachines = update.autoShareNewMachines,
                allowMemberMachineCreation = update.allowMemberMachineCreation,
                machineRules = update.machineRules,
            )
        }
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
            emptyList()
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

    private suspend fun executeE2eeAction(
        action: String,
        workspaceId: String,
        payload: JSONObject = JSONObject(),
    ): JSONObject {
        val client = nativeClient ?: throw E2eeCommandFailure("e2ee_runtime_unavailable")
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
        val rawReply = withContext(ioDispatcher) {
            try {
                client.executeJson(envelope.toString())
            } catch (error: MobileClientException) {
                throw E2eeCommandFailure(error.code, error.message, error)
            } catch (error: Throwable) {
                throw E2eeCommandFailure("e2ee_command_failed", error.message, error)
            }
        }
        val replyJson = JSONObject(rawReply)
        val reply = replyJson.optJSONObject("reply") ?: return JSONObject()
        return reply.optJSONObject("data") ?: reply
    }

    private inner class HostAuthBridge : MobileAuthBridge {
        override fun currentAuthToken(serverId: String): String? = authTokenProvider()
    }

    private inner class HostKekCustodyBridge : MobileKekCustodyBridge {
        override fun wrapKek(namespace: String, keyId: String, plaintextKek: ByteArray): ByteArray {
            val aad = scopeAad(namespace, keyId)
            return try {
                kekCustody.ensureKek(scope.accountId)
                kekCustody.wrap(scope.accountId, aad, plaintextKek)
            } catch (error: CustodyException) {
                throw MobileClientException(error.error.code, error.message.orEmpty(), error)
            }
        }

        override fun unwrapKek(namespace: String, keyId: String, wrappedKek: ByteArray): ByteArray {
            val aad = scopeAad(namespace, keyId)
            return try {
                kekCustody.unwrap(scope.accountId, aad, wrappedKek)
            } catch (error: CustodyException) {
                throw MobileClientException(error.error.code, error.message.orEmpty(), error)
            }
        }

        override fun deleteKek(namespace: String, keyId: String) {
            try {
                kekCustody.deleteKek(scope.accountId)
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
                        json.put("prfFirstBase64", Base64.encodeToString(it, Base64.NO_WRAP))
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
                        .put("prfFirstBase64", Base64.encodeToString(assertion.prfFirst, Base64.NO_WRAP))
                    assertion.userHandle?.let {
                        json.put("userHandleBase64", Base64.encodeToString(it, Base64.NO_WRAP))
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
        override fun onClientEvent(event: MobileClientEvent) {
            if (eventGeneration != generation) return
            if (event.seq <= lastEventSeq) return
            lastEventSeq = event.seq

            when (val kind = event.kind) {
                is MobileClientEventKind.Status -> {
                    mutableState.value = mapClientStatus(kind.status, eventGeneration)
                }
                is MobileClientEventKind.E2ee -> {
                    val mapped = mapE2eeState(kind.state)
                    e2eeStore.applyState(mapped)
                    if (mapped.kind == E2eeWorkspaceStateKind.REVOKED) {
                        // D3=3A: confirmed revocation triggers immediate E2eeRuntime::lock().
                        runCatching { nativeClient?.lock(mapped.workspaceId, mapped.reason ?: "device_revoked") }
                    }
                }
                is MobileClientEventKind.Catalog -> {
                    when (val cat = kind.event) {
                        is MobileCatalogEvent.WorkspaceAttached -> {
                            when (val mode = cat.securityMode) {
                                is MobileWorkspaceSecurityMode.Plaintext ->
                                    workspaceModePins.observe(cat.workspaceId, WorkspaceContentMode.PLAINTEXT)
                                is MobileWorkspaceSecurityMode.Encrypted ->
                                    workspaceModePins.observe(cat.workspaceId, WorkspaceContentMode.E2EE, mode.genesisHash)
                                MobileWorkspaceSecurityMode.Unknown -> Unit
                            }
                        }
                        is MobileCatalogEvent.WorkspaceDetached -> Unit
                        is MobileCatalogEvent.SessionListUpdated -> Unit
                    }
                }
                is MobileClientEventKind.Session -> Unit
            }
        }

        override fun onExternalDocUpdate(update: MobileExternalDocUpdate) {
            // Today external doc updates stay gated to plaintext workspaces via MobileLodyClient.
        }
    }

    private fun mapClientStatus(status: MobileClientStatus, gen: Long): RuntimeStatus = when (status) {
        MobileClientStatus.Stopped -> RuntimeStatus(phase = RuntimePhase.STOPPED, generation = gen)
        MobileClientStatus.Starting -> RuntimeStatus(phase = RuntimePhase.STARTING, generation = gen)
        is MobileClientStatus.Ready -> RuntimeStatus(phase = RuntimePhase.READY, generation = gen)
        MobileClientStatus.Suspended -> RuntimeStatus(phase = RuntimePhase.SUSPENDED, generation = gen)
        is MobileClientStatus.Degraded -> RuntimeStatus(phase = RuntimePhase.FAILED, generation = gen, failure = status.reason)
    }

    private fun mapE2eeState(state: MobileE2eeState): E2eeWorkspaceState = when (state) {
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
        is MobileE2eeState.PinRejected -> E2eeWorkspaceState(
            workspaceId = state.workspaceId,
            kind = E2eeWorkspaceStateKind.ERROR,
            reason = state.reason,
        )
    }

    private fun encodeRuntimeCommand(command: RuntimeCommand): String {
        val (domain, action, workspaceScoped, payload) = when (command) {
            is RuntimeCommand.SendText -> Quad(
                "session",
                "send_turn",
                true,
                JSONObject()
                    .put("sessionId", command.request.sessionId)
                    .put("turnId", command.request.turnId)
                    .put("text", command.request.text)
                    .put("machineId", command.request.machineId)
                    .put("cliType", command.request.cliType)
                    .put("agentType", command.request.agentType)
                    .put("queue", command.request.queue)
                    .put("guide", command.request.guide),
            )
            is RuntimeCommand.CreateSession -> Quad(
                "session",
                "create",
                true,
                JSONObject()
                    .put("sessionId", command.request.sessionId)
                    .put("turnId", command.request.turnId)
                    .put("machineId", command.request.machineId)
                    .put("projectId", command.request.projectId)
                    .put("agentConfigId", command.request.agentConfigId)
                    .put("text", command.request.text),
            )
            is RuntimeCommand.WatchSession -> Quad(
                "session",
                "watch",
                true,
                JSONObject()
                    .put("sessionId", command.id)
                    .apply {
                        command.historyStart?.let { put("historyStart", it) }
                        command.historyAnchorId?.let { put("historyAnchorId", it) }
                    },
            )
            is RuntimeCommand.CloseSession -> Quad(
                "session",
                "close",
                true,
                JSONObject().put("sessionId", command.id),
            )
            is RuntimeCommand.StopTurn -> Quad(
                "session",
                "control_turn",
                true,
                JSONObject()
                    .put("sessionId", command.sessionId)
                    .put("machineId", command.machineId)
                    .put("turnId", command.turnId)
                    .put("action", "stop"),
            )
            is RuntimeCommand.RespondPermission -> Quad(
                "session",
                "respond_permission",
                true,
                JSONObject()
                    .put("sessionId", command.sessionId)
                    .put("entryId", command.entryId)
                    .put("itemId", command.itemId)
                    .put("requestId", command.requestId)
                    .put("optionId", command.optionId),
            )
            else -> Quad(
                "extended",
                command.javaClass.simpleName,
                true,
                JSONObject().put("commandType", command.javaClass.simpleName),
            )
        }
        val cmdObj = JSONObject()
            .put("domain", domain)
            .put("action", action)
            .put("payload", payload)
        if (workspaceScoped) {
            cmdObj.put("workspace_id", scope.workspaceId)
        }
        return JSONObject()
            .put("schemaVersion", MOBILE_JSON_SCHEMA_VERSION)
            .put("command", cmdObj)
            .toString()
    }

    private fun decodeRuntimeResult(command: RuntimeCommand, rawReply: String): RuntimeResult {
        val envelope = JSONObject(rawReply)
        val reply = envelope.optJSONObject("reply") ?: JSONObject()
        val data = reply.optJSONObject("data") ?: reply
        return when (command) {
            is RuntimeCommand.SendText -> RuntimeResult.Sent(
                state = data.optString("state", "sent"),
                reason = (data.opt("reason") as? String)?.ifBlank { null },
                rpcAccepted = data.opt("rpcAccepted") as? Boolean,
            )
            is RuntimeCommand.StopTurn, is RuntimeCommand.SteerTurn -> RuntimeResult.TurnControlled(
                state = data.optString("state", "accepted"),
                reason = (data.opt("reason") as? String)?.ifBlank { null },
            )
            is RuntimeCommand.RespondPermission -> RuntimeResult.PermissionAnswered(
                state = data.optString("state", "accepted"),
            )
            is RuntimeCommand.WatchSession -> {
                if (data.has("snapshot")) {
                    val event = RuntimeProtocol.event(
                        JSONObject().put("type", "session").put("session", data.getJSONObject("snapshot")),
                    )
                    if (event != null) {
                        mutableEvents.tryEmit(RuntimeEmission(generation, event))
                    }
                }
                RuntimeResult.Accepted
            }
            else -> RuntimeResult.Accepted
        }
    }

    private fun mapRustException(error: Throwable): LodyRuntimeException {
        if (error is LodyRuntimeException) return error
        val code = (error as? MobileClientException)?.code ?: "rust_runtime_error"
        val category = when (code) {
            "unauthorized", "forbidden" -> RuntimeErrorCategory.AUTH
            "capability_unavailable" -> RuntimeErrorCategory.UNSUPPORTED
            "timeout", "upstream_unavailable", "rate_limited" -> RuntimeErrorCategory.NETWORK
            "conflict" -> RuntimeErrorCategory.CANCELLED
            else -> RuntimeErrorCategory.RUNTIME
        }
        return LodyRuntimeException(RuntimeFault(code, category))
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    companion object {
        const val MOBILE_JSON_SCHEMA_VERSION = 1

        fun rustRepoDirectory(context: Context): File =
            File(context.noBackupFilesDir, "rust-repo${BackendEnvironment.storageSuffix}")
    }
}
