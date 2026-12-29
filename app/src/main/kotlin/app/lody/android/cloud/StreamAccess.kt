package app.lody.android.cloud

import java.net.URI
import java.net.URLDecoder

/** Only a successful official grant response may construct this permission. */
/** [routes]: alternative routes the grant offers (`routeCandidates`: `tokyo`, `gcp`). */
internal class StreamAccess(val workspaceId: String, gateway: String, rawShardHostSuffix: String? = null, routes: Collection<String> = emptyList()) {
    val origin: String
    val shardHostSuffix: String?
    private val shardOrigins: Set<String>
    private val allowedOrigins: Set<String>
    init {
        require(workspaceId.matches(Regex("[a-zA-Z0-9_-]{1,128}")))
        val uri = URI(gateway)
        require(uri.scheme == "https" && uri.userInfo == null && uri.port == -1 && uri.query == null && uri.fragment == null && uri.path in setOf("", "/"))
        val host = uri.host ?: throw IllegalArgumentException()
        require(host.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9.-]*\\.[a-zA-Z]{2,}")) && !host.endsWith(".local") && !host.endsWith(".internal"))
        origin = "https://${host.lowercase()}"
        val candidate = rawShardHostSuffix?.trim()?.lowercase()?.takeIf {
            it.isNotEmpty() &&
                it.matches(Regex("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+")) &&
                !it.endsWith(".local") &&
                !it.endsWith(".internal")
        }
        shardHostSuffix = candidate
        shardOrigins = if (candidate != null) {
            buildSet {
                for (id in listOf("a", "b", "c")) add("https://control-$id.$candidate")
                for (id in listOf("a", "b", "c", "d")) add("https://write-$id.$candidate")
                for (id in listOf("a", "b")) add("https://api-$id.$candidate")
                add("https://presence.$candidate")
            }
        } else {
            emptySet()
        }
        allowedOrigins = setOf(origin) + shardOrigins
    }
    /** Offered routes that apply: only the official gateway can route. A change needs a fresh runtime. */
    val offeredRoutes: Set<String> =
        if (origin == "https://api.streams-api-x.loro.dev") ROUTE_ORIGINS.keys.filterTo(sortedSetOf()) { it in routes } else emptySet()
    private val pilotOrigins: Set<String> = offeredRoutes.mapTo(mutableSetOf()) { ROUTE_ORIGINS.getValue(it) }

    fun allowsHealth(url: String, method: String, headers: Map<String, String>): Boolean =
        method == "GET" && pilotOrigins.isNotEmpty() &&
            (pilotOrigins + origin).any { url == "$it/readyz" } &&
            headers.keys.none { it.equals("Authorization", true) || it.equals("Cookie", true) }

    /** CSP sources from the validated HTTPS grant, including its WebSocket counterpart and shard origins. */
    val connectSources: String
        get() = buildList {
            add(origin)
            add("wss://${URI(origin).rawAuthority}")
            addAll(shardOrigins)
            for (base in pilotOrigins) {
                add(base)
                add(base.replace("https:", "wss:"))
            }
        }.joinToString(" ")
    fun allows(url: String, method: String): Boolean = try {
        val uri = URI(url)
        val parts = uri.rawPath.split('/')
        val stream = if (parts.size >= 4) URLDecoder.decode(parts[3], "UTF-8") else ""
        val read = method in setOf("GET", "HEAD", "OPTIONS")
        val requestOrigin = if (uri.scheme == "https" && uri.host != null) "https://${uri.host.lowercase()}" else ""
        val baseValid = uri.scheme == "https" &&
            uri.port == -1 && uri.userInfo == null && uri.fragment == null && parts.getOrNull(1) == "ds"
        val id = "[a-zA-Z0-9_-]{1,128}"
        val workspace = Regex.escape(workspaceId)
        val isRoostHistory = stream.matches(Regex("$workspace:sh:$id"))
        val permitted = when {
            stream == "$workspaceId:meta" -> read || method == "POST"
            stream.matches(Regex("$workspace:mf:$id")) -> read || method == "POST"
            // Agent Roles: the workspace Flock is read, created when missing and appended by Role edits.
            stream == "$workspaceId:wf:workspace" -> read || method in setOf("PUT", "POST")
            // Bot custom avatars: lazy read-only Flock (`{workspace}:ba`).
            stream == "$workspaceId:ba" -> read
            // Prompt shortcuts: workspace-scoped index Flock and body docs.
            stream == "$workspaceId:shortcut-index" -> read || method in setOf("PUT", "POST")
            stream.matches(Regex("$workspace:shortcut:[^:/]{1,600}")) -> read || method in setOf("PUT", "POST")
            // Schedules: the Flock registry and one schedule's Loro doc are each created, read and appended.
            stream == "$workspaceId:sr" -> read || method in setOf("PUT", "POST")
            stream.matches(Regex("$workspace:schedule:$id")) -> read || method in setOf("PUT", "POST")
            // Today daily notes: one Loro doc per member per day (`{workspace}:td:{encodedUserId}:{YYYY-MM-DD}`).
            stream.matches(Regex("$workspace:td:[^:/]{1,512}:\\d{4}-\\d{2}-\\d{2}")) -> read || method in setOf("PUT", "POST")
            stream.matches(Regex("$workspace:s:$id")) -> read || method in setOf("PUT", "POST")
            // Roost 0.5.0 bidirectional session history stream (`{workspaceId}:sh:{sessionId}`, no /bootstrap).
            isRoostHistory -> read || method in setOf("PUT", "POST")
            stream.matches(Regex("$workspace:rpc:req:$id")) -> method in setOf("POST", "OPTIONS")
            stream.matches(Regex("$workspace:rpc:res:$id:$id")) -> read || method == "PUT"
            else -> false
        }
        baseValid && when (parts.getOrNull(2)) {
            "lody" -> (requestOrigin in allowedOrigins || requestOrigin in pilotOrigins) && permitted &&
                (parts.size == 4 || (parts.size == 5 && parts[4] == "bootstrap" && read && !isRoostHistory))
            else -> false
        }

    } catch (_: Exception) { false }

    /** The credential-free `loro-ds-v1` capability probe: exactly `GET /ds/ws` on a trusted origin. */
    fun allowsWebSocketProbe(url: String, method: String, headers: Map<String, String>): Boolean =
        method == "GET" && (pilotOrigins + origin).any { url == "$it/ds/ws" } &&
            headers.keys.none { it.equals("Authorization", true) || it.equals("Cookie", true) }
}

/** Route names a grant may offer, and the origin each one routes through. */
internal val ROUTE_ORIGINS = mapOf(
    "tokyo" to "https://tokyo-streams.lody.ai",
    "gcp" to "https://streams-api.loro.dev",
)

/**
 * The one request the network runtime makes outside its stream gateway: the server time
 * (`GET <worker>/api/time`, no query) that calibrates the Status view clock. Exact match only.
 */
internal object ServerTimeAccess {
    fun url(worker: String): String = worker.trimEnd('/') + "/api/time"
    fun allows(url: String, method: String, worker: String): Boolean = method == "GET" && url == url(worker) && worker.startsWith("https://")
}
