package app.lody.android.runtime

import org.json.JSONArray
import org.json.JSONObject

/** Required wire fields are strict. Optional fields also enrich older, partial Outbox records. */
object CatalogJson {
    fun snapshot(revision: Long, json: JSONObject, projects: List<CatalogProject>, sessions: List<CatalogSession>): CatalogSnapshot {
        val machines = json.getJSONArray("machineIds")
        return CatalogSnapshot(revision, projects, sessions, List(machines.length()) { machines.get(it) as String },
            stringMap(json, "machineNames"), stringMap(json, "machineOs"), ProviderUsageJson.parse(json),
            machineSimulators(json), machineEmulators(json), machineCapabilities(json),
            StatusViewJson.statusView(json.optJSONObject("statusView")), StatusViewJson.pinSections(json.optJSONArray("pinSections")),
            stringMap(json, "machineOwners"), bots(json.optJSONArray("bots")), stringMap(json, "botAvatars"))
    }

    fun project(json: JSONObject) = CatalogProject(
        json.get("id") as String, json.get("machineId") as String, json.get("name") as String, json.get("rootPath") as String,
        repoFullName = json.optText("repoFullName"),
        repositories = json.optJSONArray("repositories")?.let { array ->
            (0 until array.length()).mapNotNull { (array.opt(it) as? String)?.takeIf(String::isNotBlank) }.distinct()
        }.orEmpty(),
        remoteRepo = json.optJSONObject("remoteRepo")?.let(::remoteRepo),
    )

    private fun remoteRepo(json: JSONObject): CatalogRemoteRepo? {
        val provider = json.optText("provider")?.takeIf { it == "github" || it == "gitlab" } ?: return null
        val baseUrl = json.optText("baseUrl")?.takeIf(::isSafeHttpUrl) ?: return null
        val repoPath = json.optText("repoPath") ?: return null
        return CatalogRemoteRepo(provider, baseUrl.trimEnd('/'), repoPath.trim('/'))
    }

    fun session(json: JSONObject) = session(
        CatalogSession(json.get("id") as String, json.get("machineId") as String, json.get("projectId") as String,
            json.get("title") as String, json.get("status") as String, json.get("archived") as Boolean,
            json.get("pinned") as Boolean, json.get("createdAt") as String), json,
    )

    fun session(base: CatalogSession, json: JSONObject) = base.copy(
        isTabClosed = json.opt("isTabClosed") == true,
        branchName = json.optText("branchName"),
        baseBranch = json.optText("baseBranch"),
        userId = json.optText("userId"),
        openedBySessionId = json.optText("openedBySessionId"),
        parentConversationId = json.optText("parentConversationId"),
        detached = json.has("parentConversationId") && json.isNull("parentConversationId"),
        unreadMessageAt = json.optMillis("unreadMessageAt"),
        unreadQuiet = json.has("unreadMessageAt") && json.isNull("unreadMessageAt"),
        openedByBotId = json.optText("openedByBotId"),
        openedByRootSessionId = json.optText("openedByRootSessionId"),
        parentSessionId = json.optText("parentSessionId"),
        childSessionPlacement = json.optText("childSessionPlacement"),
        bot = json.optJSONObject("bot")?.let(::sessionBotMarker),
        cliType = json.optText("cliType"),
        agentType = json.optText("agentType"),
        resume = json.optText("resume"),
        agentConfigId = json.optText("agentConfigId"),
        agentRoleId = json.optText("agentRoleId"),
        modelName = json.optJSONObject("lastModel")?.let { it.optText("name") ?: it.optText("modelId") },
        lastMessageAt = json.optMillis("lastMessageAt"),
        lastReadAt = json.optMillis("lastReadAt"),
        awaitingUserSince = json.optMillis("awaitingUserSince"),
        orderKey = json.optText("orderKey"),
        pinSectionId = json.optText("pinSectionId"),
        snoozedUntil = json.optMillis("snoozedUntil"),
        settledAt = json.optMillis("settledAt"),
        focusRestoredAt = json.optMillis("focusRestoredAt"),
        lastHandledUserMsgId = json.optText("lastHandledUserMsgId"),
        lastFailedUserMsgId = json.optText("lastFailedUserMsgId"),
        lastSeenFailedUserMsgId = json.optText("lastSeenFailedUserMsgId"),
        pullRequests = json.optJSONArray("pullRequests")?.let { array ->
            (0 until array.length()).mapNotNull { index -> array.optJSONObject(index)?.let(::pullRequest) }
        }.orEmpty(),
        pullRequestLinks = json.optJSONArray("pullRequestLinks")?.let { array ->
            (0 until array.length()).mapNotNull { index -> array.optJSONObject(index)?.let(::pullRequestLink) }
        }.orEmpty(),
        diffAdded = json.optJSONObject("diff")?.optCount("add") ?: 0,
        diffRemoved = json.optJSONObject("diff")?.optCount("del") ?: 0,
        diffFiles = json.optJSONObject("diff")?.optCount("files"),
        workspaceDirty = json.opt("workspaceDirty") == true,
        workspaceUnpushed = json.opt("workspaceUnpushed") == true,
        autoDelivery = json.optJSONObject("autoDelivery")?.let(::autoDelivery),
        projectRun = json.optJSONObject("projectRun")?.let(::projectRun),
        iosSimulatorPreviewRequestId = json.optText("iosSimulatorPreviewRequestId"),
        androidEmulatorPreviewRequestId = json.optText("androidEmulatorPreviewRequestId"),
        lastRunningSeen = json.optMillis("lastRunningSeen"),
    )

    /**
     * The session a `createSession` answer carries (iOS `result.session`): the server's title,
     * project and agent for the optimistic Home row. Null when the runtime sent none or it is
     * malformed, so a creation still settles on its draft snapshot.
     */
    fun createdSession(json: JSONObject): CatalogSession? {
        val id = json.optText("id") ?: return null
        val base = CatalogSession(
            id,
            json.optText("machineId").orEmpty(),
            json.optText("projectId").orEmpty(),
            json.optText("title").orEmpty(),
            json.optText("status") ?: "idle",
            json.opt("archived") == true,
            json.opt("pinned") == true,
            json.optText("createdAt").orEmpty(),
        )
        return session(base, json)
    }

    /** A Project group snapshot; a member without an id or path is skipped, never the session. */
    private fun projectRun(json: JSONObject): CatalogProjectRun? {
        val id = json.optText("id") ?: return null
        val members = json.optJSONArray("members") ?: JSONArray()
        return CatalogProjectRun(id, json.optText("name").orEmpty(), (0 until members.length()).mapNotNull { index ->
            val member = members.optJSONObject(index) ?: return@mapNotNull null
            val memberId = member.optText("id") ?: return@mapNotNull null
            val path = member.optText("path") ?: return@mapNotNull null
            val diff = member.optJSONObject("diff")
            CatalogProjectMember(
                memberId, path, member.optText("kind") ?: "github", member.optCount("depth") ?: 0, member.opt("submodule") == true,
                member.optText("access"), member.optText("repoFullName"), member.optText("branch"),
                diff?.optCount("add"), diff?.optCount("del"),
                member.opt("dirty") == true, member.opt("unpushed") == true,
                member.optJSONObject("pullRequest")?.let(::pullRequest),
                diffFiles = diff?.optCount("files"),
            )
        })
    }

    private fun putProjectRun(run: CatalogProjectRun): JSONObject = JSONObject().put("id", run.id).put("name", run.name)
        .put("members", JSONArray(run.members.map { member ->
            JSONObject().put("id", member.id).put("path", member.path).put("kind", member.kind)
                .put("depth", member.depth).put("submodule", member.submodule).apply {
                    member.access?.let { put("access", it) }
                    member.repoFullName?.let { put("repoFullName", it) }
                    member.branch?.let { put("branch", it) }
                    if (member.diffAdded != null && member.diffRemoved != null) {
                        put("diff", JSONObject().put("add", member.diffAdded).put("del", member.diffRemoved).apply {
                            member.diffFiles?.let { put("files", it) }
                        })
                    }
                    if (member.dirty) put("dirty", true)
                    if (member.unpushed) put("unpushed", true)
                    member.pullRequest?.let { put("pullRequest", putPullRequest(it)) }
                }
        }))

    /** Optional `machineSimulators` object (computer id to `available` / `upgrade-required`). */
    private fun machineSimulators(json: JSONObject): Map<String, String> =
        stringMap(json, "machineSimulators").filterValues { it == "available" || it == "upgrade-required" }

    /** Optional `machineEmulators` object (computer id to `available`). */
    private fun machineEmulators(json: JSONObject): Map<String, String> = stringMap(json, "machineEmulators").filterValues { it == "available" }

    /** Optional `machineCapabilities` object (computer id to capability name -> version). */
    private fun machineCapabilities(json: JSONObject): Map<String, Map<String, Int>> {
        val raw = json.optJSONObject("machineCapabilities") ?: return emptyMap()
        return raw.keys().asSequence().mapNotNull { machineId ->
            val capsObj = raw.optJSONObject(machineId) ?: return@mapNotNull null
            val caps = capsObj.keys().asSequence().mapNotNull { key ->
                (capsObj.opt(key) as? Number)?.toInt()?.let { key to it }
            }.toMap()
            if (caps.isEmpty()) null else machineId to caps
        }.toMap()
    }

    private fun putMachineCapabilities(map: Map<String, Map<String, Int>>): JSONObject = JSONObject().apply {
        map.forEach { (machineId, caps) ->
            if (caps.isNotEmpty()) put(machineId, JSONObject(caps))
        }
    }

    private fun stringMap(json: JSONObject, key: String): Map<String, String> {
        val names = json.optJSONObject(key) ?: return emptyMap()
        return names.keys().asSequence().mapNotNull { id -> names.optText(id)?.let { id to it } }.toMap()
    }

    fun putMetadata(snapshot: CatalogSnapshot) =
        JSONObject().put("machineIds", JSONArray(snapshot.machineIds))
            .put("machineNames", JSONObject(snapshot.machineNames))
            .put("machineOs", JSONObject(snapshot.machineOs))
            .put("machineOwners", JSONObject(snapshot.machineOwners))
            .put("machineSimulators", JSONObject(snapshot.machineSimulators))
            .put("machineEmulators", JSONObject(snapshot.machineEmulators))
            .put("machineCapabilities", putMachineCapabilities(snapshot.machineCapabilities))
            .put("pinSections", StatusViewJson.putPinSections(snapshot.pinSections))
            .apply {
                snapshot.statusView?.let { put("statusView", StatusViewJson.putStatusView(it)) }
                if (snapshot.bots.isNotEmpty()) put("bots", JSONArray(snapshot.bots.map(::putWorkspaceBot)))
                if (snapshot.botAvatars.isNotEmpty()) put("botAvatars", JSONObject(snapshot.botAvatars))
            }

    fun putProject(project: CatalogProject) = JSONObject().apply {
        put("id", project.id)
        put("machineId", project.machineId)
        put("name", project.name)
        put("rootPath", project.rootPath)
        project.repoFullName?.let { put("repoFullName", it) }
        if (project.repositories.isNotEmpty()) put("repositories", JSONArray(project.repositories))
        project.remoteRepo?.let {
            put(
                "remoteRepo",
                JSONObject()
                    .put("provider", it.provider)
                    .put("baseUrl", it.baseUrl)
                    .put("repoPath", it.repoPath),
            )
        }
    }

    fun putSession(session: CatalogSession) = JSONObject().apply {
        put("id", session.id)
        put("machineId", session.machineId)
        put("projectId", session.projectId)
        put("title", session.title)
        put("status", session.status)
        put("archived", session.archived)
        put("pinned", session.pinned)
        put("createdAt", session.createdAt)
        put("isTabClosed", session.isTabClosed)
        session.branchName?.let { put("branchName", it) }
        session.baseBranch?.let { put("baseBranch", it) }
        session.userId?.let { put("userId", it) }
        session.openedBySessionId?.let { put("openedBySessionId", it) }
        if (session.detached) put("parentConversationId", JSONObject.NULL)
        else session.parentConversationId?.let { put("parentConversationId", it) }
        if (session.unreadQuiet) put("unreadMessageAt", JSONObject.NULL)
        else session.unreadMessageAt?.let { put("unreadMessageAt", it) }
        session.openedByBotId?.let { put("openedByBotId", it) }
        session.openedByRootSessionId?.let { put("openedByRootSessionId", it) }
        session.parentSessionId?.let { put("parentSessionId", it) }
        session.childSessionPlacement?.let { put("childSessionPlacement", it) }
        session.bot?.let { put("bot", putSessionBotMarker(it)) }
        session.cliType?.let { put("cliType", it) }
        session.agentType?.let { put("agentType", it) }
        session.resume?.let { put("resume", it) }
        session.agentConfigId?.let { put("agentConfigId", it) }
        session.agentRoleId?.let { put("agentRoleId", it) }
        session.modelName?.let { put("lastModel", JSONObject().put("name", it)) }
        session.lastMessageAt?.let { put("lastMessageAt", it) }
        session.lastReadAt?.let { put("lastReadAt", it) }
        session.awaitingUserSince?.let { put("awaitingUserSince", it) }
        session.orderKey?.let { put("orderKey", it) }
        session.pinSectionId?.let { put("pinSectionId", it) }
        session.snoozedUntil?.let { put("snoozedUntil", it) }
        session.settledAt?.let { put("settledAt", it) }
        session.focusRestoredAt?.let { put("focusRestoredAt", it) }
        session.lastHandledUserMsgId?.let { put("lastHandledUserMsgId", it) }
        session.lastFailedUserMsgId?.let { put("lastFailedUserMsgId", it) }
        session.lastSeenFailedUserMsgId?.let { put("lastSeenFailedUserMsgId", it) }
        if (session.pullRequests.isNotEmpty()) {
            put("pullRequests", JSONArray(session.pullRequests.map(::putPullRequest)))
        }
        if (session.pullRequestLinks.isNotEmpty()) {
            put("pullRequestLinks", JSONArray(session.pullRequestLinks.map(::putPullRequestLink)))
        }
        session.projectRun?.let { put("projectRun", putProjectRun(it)) }
        if (session.diffFiles != null || session.diffAdded > 0 || session.diffRemoved > 0) {
            put("diff", JSONObject().put("add", session.diffAdded).put("del", session.diffRemoved).apply {
                session.diffFiles?.let { put("files", it) }
            })
        }
        if (session.workspaceDirty) put("workspaceDirty", true)
        if (session.workspaceUnpushed) put("workspaceUnpushed", true)
        session.autoDelivery?.let { put("autoDelivery", putAutoDelivery(it)) }
        session.lastRunningSeen?.let { put("lastRunningSeen", it) }
    }

    private fun sessionBotMarker(json: JSONObject): SessionBotMarker? {
        val version = (json.opt("version") as? Number)?.toInt() ?: return null
        if (version != 1) return null
        val contextKind = json.optText("contextKind")?.takeIf {
            it == "chat" || it == "trigger" || it == "collab_request" || it == "channel"
        }?.takeUnless { it == "chat" }
        val pendingAt = json.optMillis("pendingDecisionAt")?.takeIf { it > 0L }
        return SessionBotMarker(
            version = 1,
            botId = json.optText("botId"),
            contextKind = contextKind,
            contextKey = json.optText("contextKey"),
            pendingDecisionAt = pendingAt,
            pendingDecisionTitle = if (pendingAt != null) json.optText("pendingDecisionTitle") else null,
        )
    }

    private fun putSessionBotMarker(marker: SessionBotMarker): JSONObject =
        JSONObject().put("version", marker.version).apply {
            marker.botId?.let { put("botId", it) }
            marker.contextKind?.let { put("contextKind", it) }
            marker.contextKey?.let { put("contextKey", it) }
            marker.pendingDecisionAt?.let { put("pendingDecisionAt", it) }
            marker.pendingDecisionTitle?.let { put("pendingDecisionTitle", it) }
        }

    private fun bots(array: JSONArray?): List<WorkspaceBot> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let(::workspaceBot)
        }
    }

    private fun workspaceBot(json: JSONObject): WorkspaceBot? {
        val id = json.optText("id") ?: return null
        val kind = json.optText("kind")?.takeIf { it == "primary" || it == "specialist" } ?: return null
        val ownerUserId = json.optText("ownerUserId") ?: return null
        val activeSessionId = json.optText("activeSessionId") ?: return null
        val machineId = json.optText("machineId") ?: return null
        val visibility = json.optText("visibility")?.takeIf { it == "private" || it == "workspace" } ?: "private"
        val isArchived = json.opt("isArchived") == true
        return WorkspaceBot(
            id = id,
            kind = kind,
            ownerUserId = ownerUserId,
            visibility = visibility,
            name = json.optText("name") ?: "Lody",
            description = json.optText("description"),
            avatarRev = if (isArchived) null else json.optText("avatarRev"),
            activeSessionId = activeSessionId,
            machineId = machineId,
            agentConfigId = json.optText("agentConfigId"),
            isArchived = isArchived,
            createdAt = json.optMillis("createdAt") ?: 0L,
            updatedAt = json.optMillis("updatedAt") ?: 0L,
            revision = json.optCount("revision")?.takeIf { it > 0 } ?: 1,
        )
    }

    private fun putWorkspaceBot(bot: WorkspaceBot): JSONObject = JSONObject().apply {
        put("id", bot.id)
        put("kind", bot.kind)
        put("ownerUserId", bot.ownerUserId)
        put("visibility", bot.visibility)
        put("name", bot.name)
        bot.description?.let { put("description", it) }
        if (!bot.isArchived) bot.avatarRev?.let { put("avatarRev", it) }
        put("activeSessionId", bot.activeSessionId)
        put("machineId", bot.machineId)
        bot.agentConfigId?.let { put("agentConfigId", it) }
        if (bot.isArchived) put("isArchived", true)
        put("createdAt", bot.createdAt)
        put("updatedAt", bot.updatedAt)
        put("revision", bot.revision)
    }

    private fun autoDelivery(json: JSONObject): CatalogAutoDelivery? {
        val state = AutoDeliveryState.fromWire(json.optText("state")) ?: return null
        return CatalogAutoDelivery(
            state = state,
            attempt = json.optCount("attempt")?.takeIf { it > 0 },
            reason = json.optText("reason"),
            blockReason = json.optText("blockReason"),
            prUrl = json.optText("prUrl"),
            prIndex = json.optCount("prIndex")?.takeIf { it > 0 },
            prTotal = json.optCount("prTotal")?.takeIf { it > 0 },
            updatedAt = json.optMillis("updatedAt") ?: 0L,
        )
    }

    private fun putAutoDelivery(delivery: CatalogAutoDelivery): JSONObject =
        JSONObject().put("state", delivery.state.wire).put("updatedAt", delivery.updatedAt).apply {
            delivery.attempt?.let { put("attempt", it) }
            delivery.reason?.let { put("reason", it) }
            delivery.blockReason?.let { put("blockReason", it) }
            delivery.prUrl?.let { put("prUrl", it) }
            delivery.prIndex?.let { put("prIndex", it) }
            delivery.prTotal?.let { put("prTotal", it) }
        }

    private fun putPullRequest(pr: CatalogPullRequest): JSONObject =
        JSONObject().put("repository", pr.repository).put("number", pr.number).put("status", pr.status).apply {
            pr.ci?.let { put("ci", it) }
            pr.url?.let { put("url", it) }
            pr.merge?.let { put("merge", it) }
            pr.provider?.let { put("provider", it) }
            pr.baseUrl?.let { put("baseUrl", it) }
        }

    private fun putPullRequestLink(link: CatalogPullRequestLink): JSONObject =
        JSONObject().put("url", link.url).put("reason", link.reason).apply {
            link.repository?.let { put("repository", it) }
            link.number?.let { put("number", it) }
        }

    private fun pullRequestLink(json: JSONObject): CatalogPullRequestLink? {
        val url = json.optText("url") ?: return null
        val reason = json.optText("reason")?.takeIf { it in setOf("checking", "unreadable", "unsupported") } ?: return null
        return CatalogPullRequestLink(url, json.optText("repository"), (json.opt("number") as? Number)?.toInt(), reason)
    }

    private fun pullRequest(json: JSONObject): CatalogPullRequest? {
        val repository = json.optText("repository") ?: return null
        val status = json.optText("status") ?: return null
        val number = (json.opt("number") as? Number)?.toInt() ?: return null
        val url = json.optText("url")?.takeIf(::isSafeHttpUrl)
        val provider = json.optText("provider")?.takeIf { it == "github" || it == "gitlab" }
        val baseUrl = json.optText("baseUrl")?.takeIf(::isSafeHttpUrl)?.trimEnd('/')
        return CatalogPullRequest(repository, number, status, json.optText("ci"), url, json.optText("merge"), provider, baseUrl)
    }

    private fun isSafeHttpUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.length > 1024) return false
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return false
        if (uri.host.isNullOrBlank()) return false
        if (!uri.rawUserInfo.isNullOrEmpty()) return false
        return true
    }

    private fun JSONObject.optText(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotEmpty() }

    private fun JSONObject.optCount(key: String): Int? =
        (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 && it <= Int.MAX_VALUE }?.toInt()

    private fun JSONObject.optMillis(key: String): Long? =
        (opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 }?.toLong()
}
