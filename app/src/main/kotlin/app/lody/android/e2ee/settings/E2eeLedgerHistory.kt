package app.lody.android.e2ee.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.lody.android.R
import org.json.JSONArray
import org.json.JSONObject

internal data class E2eeLedgerHistoryField(
    val key: String,
    val value: String,
)

internal data class E2eeLedgerHistoryRecord(
    val index: Int,
    val hash: String,
    val operationType: String,
    val actorLabel: String? = null,
    val targetLabel: String? = null,
    val deviceId: String? = null,
    val deviceLabel: String? = null,
    val deviceLabelFromNote: Boolean = false,
    val role: String? = null,
    val deviceKind: String? = null,
    val epoch: Int? = null,
    val baseEpoch: Int? = null,
    val parentPosition: Int? = null,
    val machineId: String? = null,
    val rekey: Boolean = false,
    val capabilities: String? = null,
    val approvedAtMs: Long? = null,
    val fields: List<E2eeLedgerHistoryField> = emptyList(),
    val rawHex: String? = null,
)

internal data class E2eeLedgerHistorySnapshot(
    val workspaceId: String,
    val genesisHash: String,
    val headHash: String,
    val totalLength: Int,
    val records: List<E2eeLedgerHistoryRecord>,
    val auditedFullHistory: Boolean = false,
    val stateDigest: String? = null,
)

internal sealed interface E2eeLedgerHistoryRow {
    val key: String

    data class Record(val record: E2eeLedgerHistoryRecord) : E2eeLedgerHistoryRow {
        override val key: String = "record-${record.index}-${record.hash}"
    }

    data class Omitted(val fromIndex: Int, val toIndex: Int) : E2eeLedgerHistoryRow {
        override val key: String = "omitted-$fromIndex-$toIndex"
        val count: Int get() = toIndex - fromIndex + 1
        val rangeLabel: String get() = E2eeLedgerHistory.omittedRangeLabel(fromIndex, toIndex)
    }
}

internal sealed interface E2eeLedgerAuditState {
    data object Idle : E2eeLedgerAuditState
    data object Running : E2eeLedgerAuditState
    data class Verified(val total: Int) : E2eeLedgerAuditState
    data object NetworkFailed : E2eeLedgerAuditState
    data class Mismatch(val code: String) : E2eeLedgerAuditState
    data class Failed(val code: String) : E2eeLedgerAuditState
}

internal sealed interface E2eeLedgerHistoryMergeResult {
    data class Merged(val snapshot: E2eeLedgerHistorySnapshot) : E2eeLedgerHistoryMergeResult
    data class Advanced(val snapshot: E2eeLedgerHistorySnapshot) : E2eeLedgerHistoryMergeResult
    data object Conflict : E2eeLedgerHistoryMergeResult
}

internal object E2eeLedgerHistory {
    private val KNOWN_AUDIT_ERROR_CODES = listOf(
        "e2ee_audit_endpoint_conflict",
        "e2ee_audit_cursor_conflict",
        "e2ee_audit_state_conflict",
        "e2ee_audit_upgrade_required",
        "e2ee_audit_empty_page",
        "e2ee_audit_verify_failed",
        "e2ee_audit_fetch_failed",
    )

    /**
     * Preserves allowlisted `e2ee_audit_*` domain codes carried in UniFFI error messages
     * (where `MobileClientException.code` is `"forbidden"` or `"internal"`), without leaking
     * arbitrary raw exception text.
     */
    fun extractAuditErrorCode(code: String, message: String?): String {
        val lowerCode = code.trim().lowercase()
        if (KNOWN_AUDIT_ERROR_CODES.any { lowerCode.contains(it) }) {
            return code.trim()
        }
        val lowerMsg = message?.lowercase().orEmpty()
        KNOWN_AUDIT_ERROR_CODES.firstOrNull { lowerMsg.contains(it) }?.let { return it }
        return code.trim().ifEmpty { "e2ee_ledger_audit_failed" }
    }

    fun classifyAuditFailure(code: String): E2eeLedgerAuditState {
        val trimmed = code.trim()
        val lower = trimmed.lowercase()
        return when {
            lower.contains("e2ee_audit_endpoint_conflict") ||
                lower.contains("e2ee_audit_cursor_conflict") ||
                lower.contains("e2ee_audit_state_conflict") ||
                lower.contains("e2ee_audit_upgrade_required") ||
                lower.contains("e2ee_audit_empty_page") ||
                lower.contains("e2ee_audit_verify_failed") ||
                lower.contains("e2ee_history_") ->
                E2eeLedgerAuditState.Mismatch(trimmed.ifEmpty { "e2ee_audit_verify_failed" })
            lower.contains("network") ||
                lower.contains("offline") ||
                lower.contains("timeout") ||
                lower.contains("unavailable") ||
                lower.contains("e2ee_audit_fetch_failed") ->
                E2eeLedgerAuditState.NetworkFailed
            else -> E2eeLedgerAuditState.Failed(trimmed.ifEmpty { "unknown" })
        }
    }

    fun toggleCountText(snapshot: E2eeLedgerHistorySnapshot): String {
        val shown = snapshot.records.size
        val total = snapshot.totalLength
        return if (shown < total) "$shown / $total" else "$total"
    }

    fun hasOmittedRecords(snapshot: E2eeLedgerHistorySnapshot): Boolean =
        snapshot.records.size < snapshot.totalLength

    fun omittedRangeLabel(fromIndex: Int, toIndex: Int): String {
        val from = fromIndex + 1
        val to = toIndex + 1
        return if (from == to) "$from" else "$from–$to"
    }

    fun rows(snapshot: E2eeLedgerHistorySnapshot): List<E2eeLedgerHistoryRow> {
        val sorted = snapshot.records.sortedBy { it.index }
        val result = ArrayList<E2eeLedgerHistoryRow>(sorted.size + 2)
        var expectedIndex = 0
        for (record in sorted) {
            if (record.index > expectedIndex) {
                result += E2eeLedgerHistoryRow.Omitted(expectedIndex, record.index - 1)
            }
            result += E2eeLedgerHistoryRow.Record(record)
            expectedIndex = maxOf(expectedIndex, record.index + 1)
        }
        if (expectedIndex < snapshot.totalLength) {
            result += E2eeLedgerHistoryRow.Omitted(expectedIndex, snapshot.totalLength - 1)
        }
        return result
    }

    /**
     * Merges an in-memory [audited] full replay with [current], returning an explicit
     * [E2eeLedgerHistoryMergeResult.Merged], [E2eeLedgerHistoryMergeResult.Advanced], or
     * [E2eeLedgerHistoryMergeResult.Conflict]. Audited records always take precedence over
     * local records for `index < audited.totalLength`. Never mutates persisted pins, caches,
     * or runtime state.
     */
    fun mergeAudited(
        current: E2eeLedgerHistorySnapshot,
        audited: E2eeLedgerHistorySnapshot,
    ): E2eeLedgerHistoryMergeResult {
        if (audited.workspaceId != current.workspaceId) return E2eeLedgerHistoryMergeResult.Conflict
        if (!audited.genesisHash.equals(current.genesisHash, ignoreCase = true)) {
            return E2eeLedgerHistoryMergeResult.Conflict
        }
        if (audited.totalLength <= 0) return E2eeLedgerHistoryMergeResult.Conflict

        if (audited.totalLength > current.totalLength) {
            if (current.totalLength <= 0) return E2eeLedgerHistoryMergeResult.Conflict
            val ancestorConfirmed = audited.records.any {
                it.index == current.totalLength - 1 && it.hash.equals(current.headHash, ignoreCase = true)
            }
            return if (ancestorConfirmed) {
                E2eeLedgerHistoryMergeResult.Advanced(audited)
            } else {
                E2eeLedgerHistoryMergeResult.Conflict
            }
        }

        val confirmed = if (audited.totalLength == current.totalLength) {
            val headMatches = audited.headHash.equals(current.headHash, ignoreCase = true)
            val digestMatches = if (!current.stateDigest.isNullOrBlank() && !audited.stateDigest.isNullOrBlank()) {
                current.stateDigest.equals(audited.stateDigest, ignoreCase = true)
            } else {
                true
            }
            headMatches && digestMatches
        } else {
            current.records.any {
                it.index == audited.totalLength - 1 && it.hash.equals(audited.headHash, ignoreCase = true)
            }
        }
        if (!confirmed) return E2eeLedgerHistoryMergeResult.Conflict

        val byIndex = LinkedHashMap<Int, E2eeLedgerHistoryRecord>()
        for (record in current.records) {
            byIndex[record.index] = record
        }
        for (record in audited.records) {
            if (record.index in 0 until audited.totalLength) {
                byIndex[record.index] = record
            }
        }
        val merged = byIndex.values.sortedBy { it.index }
        return E2eeLedgerHistoryMergeResult.Merged(
            current.copy(
                records = merged,
                auditedFullHistory = merged.size >= current.totalLength,
            ),
        )
    }

    fun parseJson(json: JSONObject, fallbackWorkspaceId: String): E2eeLedgerHistorySnapshot? {
        val genesisHash = json.optString("genesisHash").ifBlank { return null }
        val headHash = json.optString("headHash").ifBlank { return null }
        val totalLength = json.optInt("totalLength", -1)
        if (totalLength < 0) return null
        val workspaceId = json.optString("workspaceId", fallbackWorkspaceId).ifBlank { fallbackWorkspaceId }
        val recordsArr = json.optJSONArray("records") ?: JSONArray()
        val records = ArrayList<E2eeLedgerHistoryRecord>(recordsArr.length())
        for (i in 0 until recordsArr.length()) {
            val obj = recordsArr.optJSONObject(i) ?: continue
            val index = obj.optInt("index", -1)
            val hash = obj.optString("hash").ifBlank { continue }
            val operationType = obj.optString("operationType").ifBlank { continue }
            if (index < 0) continue
            val fieldsArr = obj.optJSONArray("fields") ?: JSONArray()
            val fields = ArrayList<E2eeLedgerHistoryField>(fieldsArr.length())
            for (j in 0 until fieldsArr.length()) {
                val f = fieldsArr.optJSONObject(j) ?: continue
                val key = f.optString("key").ifBlank { continue }
                fields += E2eeLedgerHistoryField(key = key, value = f.optString("value"))
            }
            records += E2eeLedgerHistoryRecord(
                index = index,
                hash = hash,
                operationType = operationType,
                actorLabel = (obj.opt("actorLabel") as? String)?.ifBlank { null },
                targetLabel = (obj.opt("targetLabel") as? String)?.ifBlank { null },
                deviceId = (obj.opt("deviceId") as? String)?.ifBlank { null },
                deviceLabel = (obj.opt("deviceLabel") as? String)?.ifBlank { null },
                deviceLabelFromNote = obj.optBoolean("deviceLabelFromNote", false),
                role = (obj.opt("role") as? String)?.ifBlank { null },
                deviceKind = (obj.opt("deviceKind") as? String)?.ifBlank { null },
                epoch = (obj.opt("epoch") as? Number)?.toInt(),
                baseEpoch = (obj.opt("baseEpoch") as? Number)?.toInt(),
                parentPosition = (obj.opt("parentPosition") as? Number)?.toInt(),
                machineId = (obj.opt("machineId") as? String)?.ifBlank { null },
                rekey = obj.optBoolean("rekey", false),
                capabilities = (obj.opt("capabilities") as? String)?.ifBlank { null },
                approvedAtMs = (obj.opt("approvedAt") as? Number)?.toLong()
                    ?: (obj.opt("approvedAtMs") as? Number)?.toLong(),
                fields = fields,
                rawHex = (obj.opt("rawHex") as? String)?.ifBlank { null },
            )
        }
        return E2eeLedgerHistorySnapshot(
            workspaceId = workspaceId,
            genesisHash = genesisHash,
            headHash = headHash,
            totalLength = totalLength,
            records = records,
            auditedFullHistory = objBoolean(json, "auditedFullHistory"),
            stateDigest = (json.opt("stateDigest") as? String)?.ifBlank { null },
        )
    }

    private fun objBoolean(json: JSONObject, key: String): Boolean =
        if (json.has(key) && !json.isNull(key)) json.optBoolean(key, false) else false
}

@Composable
internal fun E2eeLedgerHistoryRecord.localizedSummary(): String {
    val actor = actorLabel ?: stringResource(R.string.e2ee_history_unknown_signer)
    val target = targetLabel ?: stringResource(R.string.e2ee_history_unknown_member)
    val deviceText = deviceId?.let { id ->
        val short = id.take(8)
        if (!deviceLabel.isNullOrBlank()) "$deviceLabel · $short" else short
    }.orEmpty()

    return when (operationType) {
        "genesis" -> stringResource(R.string.e2ee_history_summary_genesis, actor)
        "admitMember" -> stringResource(R.string.e2ee_history_summary_admit_member, actor, target)
        "setRole" -> stringResource(R.string.e2ee_history_summary_set_role, actor, target, localizedRoleName(role))
        "admitDevice" -> stringResource(R.string.e2ee_history_summary_admit_device, actor, deviceText)
        "revokeDevice" -> stringResource(R.string.e2ee_history_summary_revoke_device, actor, deviceText)
        "revokeDeviceAndPublishEpoch" ->
            stringResource(R.string.e2ee_history_summary_revoke_device_and_publish_epoch, actor, deviceText)
        "transferOwner" -> stringResource(R.string.e2ee_history_summary_transfer_owner, actor, target)
        "publishEpoch" -> stringResource(R.string.e2ee_history_summary_publish_epoch, actor, epoch ?: 0)
        "abandonEpoch" -> stringResource(R.string.e2ee_history_summary_abandon_epoch, actor, epoch ?: 0)
        "removeMember" -> stringResource(R.string.e2ee_history_summary_remove_member, actor, target)
        "removeMemberAndPublishEpoch" ->
            stringResource(R.string.e2ee_history_summary_remove_member_and_publish_epoch, actor, target, epoch ?: 0)
        "checkpoint" -> stringResource(R.string.e2ee_history_summary_checkpoint, actor, parentPosition ?: 0)
        "admitCloudMachine" -> {
            val machine = machineId ?: deviceText
            if (rekey) {
                stringResource(R.string.e2ee_history_summary_rekey_cloud_machine, actor, machine)
            } else {
                stringResource(R.string.e2ee_history_summary_admit_cloud_machine, actor, machine)
            }
        }
        "revokeCloudMachine" -> stringResource(R.string.e2ee_history_summary_revoke_cloud_machine, actor, deviceText)
        "revokeCloudMachineAndPublishEpoch" ->
            stringResource(R.string.e2ee_history_summary_revoke_cloud_machine_and_publish_epoch, actor, deviceText)
        "declareCapabilities" ->
            stringResource(R.string.e2ee_history_summary_declare_capabilities, actor, capabilities.orEmpty())
        else -> "$actor · $operationType"
    }
}

@Composable
internal fun localizedOperationName(operationType: String): String = when (operationType) {
    "genesis" -> stringResource(R.string.e2ee_history_op_genesis)
    "admitMember" -> stringResource(R.string.e2ee_history_op_admit_member)
    "setRole" -> stringResource(R.string.e2ee_history_op_set_role)
    "admitDevice" -> stringResource(R.string.e2ee_history_op_admit_device)
    "revokeDevice" -> stringResource(R.string.e2ee_history_op_revoke_device)
    "revokeDeviceAndPublishEpoch" -> stringResource(R.string.e2ee_history_op_revoke_device_and_publish_epoch)
    "transferOwner" -> stringResource(R.string.e2ee_history_op_transfer_owner)
    "publishEpoch" -> stringResource(R.string.e2ee_history_op_publish_epoch)
    "abandonEpoch" -> stringResource(R.string.e2ee_history_op_abandon_epoch)
    "removeMember" -> stringResource(R.string.e2ee_history_op_remove_member)
    "removeMemberAndPublishEpoch" -> stringResource(R.string.e2ee_history_op_remove_member_and_publish_epoch)
    "checkpoint" -> stringResource(R.string.e2ee_history_op_checkpoint)
    "admitCloudMachine" -> stringResource(R.string.e2ee_history_op_admit_cloud_machine)
    "revokeCloudMachine" -> stringResource(R.string.e2ee_history_op_revoke_cloud_machine)
    "revokeCloudMachineAndPublishEpoch" -> stringResource(R.string.e2ee_history_op_revoke_cloud_machine_and_publish_epoch)
    "declareCapabilities" -> stringResource(R.string.e2ee_history_op_declare_capabilities)
    else -> operationType
}

@Composable
internal fun localizedLedgerFieldName(key: String): String = when (key) {
    "signer" -> stringResource(R.string.e2ee_history_field_signer)
    "previousHash" -> stringResource(R.string.e2ee_history_field_previous_hash)
    "userId" -> stringResource(R.string.e2ee_history_field_user_id)
    "membershipId" -> stringResource(R.string.e2ee_history_field_membership_id)
    "deviceId" -> stringResource(R.string.e2ee_history_field_device_id)
    "target" -> stringResource(R.string.e2ee_history_field_target)
    "epoch" -> stringResource(R.string.e2ee_history_field_epoch)
    "commitment" -> stringResource(R.string.e2ee_history_field_commitment)
    "epochCommitment" -> stringResource(R.string.e2ee_history_field_epoch_commitment)
    "role" -> stringResource(R.string.e2ee_history_field_role)
    "kind" -> stringResource(R.string.e2ee_history_field_kind)
    "parentPosition" -> stringResource(R.string.e2ee_history_field_parent_position)
    "stateDigest" -> stringResource(R.string.e2ee_history_field_state_digest)
    "machineId" -> stringResource(R.string.e2ee_history_field_machine_id)
    else -> key
}

@Composable
private fun localizedRoleName(role: String?): String = when (role?.lowercase()) {
    "owner" -> stringResource(R.string.workspace_members_role_owner)
    "admin" -> stringResource(R.string.workspace_members_role_admin)
    "guest" -> stringResource(R.string.e2ee_history_role_guest)
    else -> stringResource(R.string.workspace_members_role_member)
}
