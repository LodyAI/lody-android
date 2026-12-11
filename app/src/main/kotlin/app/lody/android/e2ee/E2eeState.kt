package app.lody.android.e2ee

import org.json.JSONObject

/** The runtime's per-workspace security state (`E2eeWorkspaceStateKind`); unknown values fail closed to [Error]. */
enum class E2eeStateKind(val wire: String) {
    Plaintext("plaintext"), Unlocked("unlocked"), Locked("locked"), AwaitingApproval("awaiting_approval"),
    AwaitingKeys("awaiting_keys"), Revoked("revoked"), UpgradeRequired("upgrade_required"), Error("error");

    companion object { fun parse(value: String?) = entries.firstOrNull { it.wire == value } ?: Error }
}

/** Only the unlocked state may show or send workspace content. */
data class E2eeWorkspaceState(
    val workspaceId: String,
    val kind: E2eeStateKind,
    val genesisHash: String? = null,
    val epoch: Long? = null,
    val deviceId: String? = null,
    val safetyNumber: String? = null,
    /** A machine-readable code, never shown verbatim. */
    val reason: String? = null,
    val requiresRecovery: Boolean = false,
) {
    val opensContent: Boolean get() = kind == E2eeStateKind.Unlocked

    companion object {
        fun parse(value: JSONObject): E2eeWorkspaceState {
            fun text(key: String) = value.optString(key).takeIf { value.has(key) && !value.isNull(key) && it.isNotBlank() }
            return E2eeWorkspaceState(
                workspaceId = value.getString("workspaceId"),
                kind = E2eeStateKind.parse(value.optString("state")),
                genesisHash = text("genesisHash"),
                epoch = if (value.has("epoch") && !value.isNull("epoch")) value.optLong("epoch").takeIf { it >= 0 } else null,
                deviceId = text("deviceId"),
                safetyNumber = text("safetyNumber"),
                reason = text("reason")?.takeIf { it.length <= 80 },
                requiresRecovery = value.optBoolean("requiresRecovery"),
            )
        }
    }
}
