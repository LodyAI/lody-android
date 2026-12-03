package app.lody.android.home

import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import java.net.URI
import java.net.URLDecoder
import java.util.UUID

/**
 * A parsed conversation link from an Android App Link (`https://lody.ai/<workspaceSlug>/sessions/<id>`),
 * a canonical resource deeplink (`lody://session/<id>?workspace=<workspaceId>`), or a legacy
 * `lody://<workspaceSlug>/sessions/<id>` link. Mirrors iOS `LodyCore.AppLink`.
 */
data class SessionAppLink(
    val workspace: String?,
    val sessionId: String,
    val fallbackUrl: String? = null,
    val requestId: String = UUID.randomUUID().toString(),
)

object SessionAppLinks {
    private const val MAX_LENGTH = 8192

    /** Top-level `lody.ai` paths that are never workspace slugs (mirrors `@lody/shared` `RESERVED_WORKSPACE_SLUGS`). */
    private val reservedWorkspaceSlugs = setOf(
        "blog", "changelog", "docs", "es", "fr", "ja", "ko", "ru", "zh", "zh-hant",
        "account-deletion", "download", "home", "price", "privacy", "support", "terms",
        "app", "complete-email", "desktop", "device", "invite", "login", "workspace",
        "agent", "agents", "archive", "archives", "chat", "diff", "flock", "machine", "machines",
        "notification", "notifications", "project", "projects", "repositories", "repository",
        "repo", "repos", "session", "sessions", "setting", "settings", "task", "tasks",
        "thread", "threads", "workflow", "workflows",
        "account", "accounts", "admin", "auth", "billing", "callback", "callbacks", "console",
        "create", "dashboard", "delete", "edit", "email", "forgot-password", "inbox", "join",
        "logout", "magic-link", "me", "member", "members", "new", "oauth", "org", "orgs",
        "owner", "organization", "organizations", "password", "profile", "profiles", "recovery",
        "register", "reset-password", "root", "saml", "search", "sign-in", "sign-up", "signin",
        "signup", "sso", "team", "teams", "user", "users", "verify", "workspaces",
        "about", "affiliates", "article", "articles", "brand", "careers", "case-studies",
        "community", "contact", "customer", "customers", "demo", "doc", "documentation",
        "downloads", "enterprise", "faq", "features", "guide", "guides", "help", "jobs",
        "learn", "legal", "lody", "mobile", "news", "newsletter", "partner", "partners",
        "plans", "post", "posts", "press", "pricing", "privacy-policy", "product", "releases",
        "resources", "roadmap", "sales", "security", "solutions", "status", "terms-of-service",
        "tos", "update", "updates",
        "apple", "bitbucket", "cli", "discord", "git", "github", "gitlab", "google",
        "integrations", "linear", "notion", "slack",
        "api", "assets", "build", "cdn", "css", "debug", "dist", "events", "feed", "files",
        "fonts", "graphql", "health", "healthz", "hooks", "img", "images", "internal", "js",
        "mail", "media", "metrics", "ping", "private", "public", "rpc", "smtp", "sse",
        "static", "storage", "system", "trpc", "upload", "uploads", "version", "webhook",
        "webhooks", "websocket", "www", "ws",
        "401", "403", "404", "500", "502", "503", "ads", "app-ads",
        "apple-app-site-association", "favicon", "humans", "og-image", "robots",
        "security-txt", "sitemap", "well-known", ".well-known",
        "cn", "de", "en", "en-us", "id", "it", "nl", "pt", "pt-br", "vi", "zh-cn", "zh-hans",
    )

    fun parse(raw: String?): SessionAppLink? {
        if (raw.isNullOrEmpty() || raw.length > MAX_LENGTH) return null
        if (raw.any { it.code < 32 || it.code == 127 || it == '\\' || it.isWhitespace() }) return null
        val lower = raw.lowercase()
        return when {
            lower.startsWith("https://") -> parseWebSessionUrl(raw)
            lower.startsWith("lody://") -> parseLodySessionLink(raw)
            else -> null
        }
    }

    /**
     * True when an incoming `ACTION_VIEW` URI points to `https://lody.ai` without credentials or
     * explicit port, so an unroutable/reserved path that matched the manifest filter can be handed
     * straight back to an external browser.
     */
    fun isWebFallbackCandidate(raw: String?): Boolean {
        if (raw.isNullOrEmpty() || raw.length > MAX_LENGTH) return false
        if (raw.any { it.code < 32 || it.code == 127 || it == '\\' || it.isWhitespace() }) return false
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("lody.ai", ignoreCase = true) &&
            uri.rawUserInfo == null &&
            uri.port == -1
    }

    private fun parseWebSessionUrl(raw: String): SessionAppLink? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) ||
            !uri.host.equals("lody.ai", ignoreCase = true) ||
            uri.rawUserInfo != null ||
            uri.port != -1
        ) return null

        val rawPath = uri.rawPath ?: return null
        if (!rawPath.startsWith("/")) return null
        val trimmed = rawPath.removePrefix("/").let { if (it.endsWith("/")) it.dropLast(1) else it }
        val segments = trimmed.split('/')
        if (segments.size != 3 || segments[1] != "sessions") return null

        val workspace = decodeSegment(segments[0]) ?: return null
        if (workspace.lowercase() in reservedWorkspaceSlugs) return null
        val routeSessionId = segments[2]
        if (!isSafeId(routeSessionId)) return null

        var targetSessionId = routeSessionId
        val rawQuery = uri.rawQuery
        if (!rawQuery.isNullOrEmpty()) {
            for (pair in rawQuery.split('&')) {
                val eq = pair.indexOf('=')
                val key = if (eq >= 0) pair.substring(0, eq) else pair
                if (key != "tab" || eq < 0) continue
                val rawValue = pair.substring(eq + 1)
                val decoded = runCatching { URLDecoder.decode(rawValue, "UTF-8") }.getOrNull()?.trim() ?: continue
                if (decoded.startsWith("session:")) {
                    val candidate = decoded.removePrefix("session:")
                    if (isSafeId(candidate)) {
                        targetSessionId = candidate
                    }
                }
                break
            }
        }
        return SessionAppLink(workspace = workspace, sessionId = targetSessionId, fallbackUrl = raw)
    }

    private fun parseLodySessionLink(raw: String): SessionAppLink? {
        val tail = raw.substring(7)
        val path = tail.takeWhile { it != '?' && it != '#' }
        val pieces = path.split('/')
        val segments = if (pieces.firstOrNull()?.isEmpty() == true) pieces.drop(1) else pieces

        if (segments.size == 2 && segments[0] == "session") {
            return parseCanonicalSessionLink(raw, segments[1])
        }
        if (segments.size == 3 && segments[1] == "sessions") {
            val workspace = decodeSegment(segments[0]) ?: return null
            val session = decodeSegment(segments[2]) ?: return null
            return SessionAppLink(workspace = workspace, sessionId = session, fallbackUrl = null)
        }
        return null
    }

    private fun parseCanonicalSessionLink(raw: String, rawSession: String): SessionAppLink? {
        if ('%' in raw || '#' in raw || !isSafeId(rawSession)) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.scheme.equals("lody", ignoreCase = true) ||
            !uri.host.equals("session", ignoreCase = true) ||
            uri.rawUserInfo != null ||
            uri.port != -1 ||
            uri.rawFragment != null
        ) return null

        var workspaceId: String? = null
        var tabSessionId: String? = null
        val rawQuery = uri.rawQuery
        if (!rawQuery.isNullOrEmpty()) {
            for (pair in rawQuery.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) return null
                val key = pair.substring(0, eq)
                val value = pair.substring(eq + 1)
                if (!isSafeId(value)) return null
                when (key) {
                    "workspace" -> {
                        if (workspaceId != null) return null
                        workspaceId = value
                    }
                    "tab" -> {
                        if (tabSessionId != null) return null
                        tabSessionId = value
                    }
                    else -> return null
                }
            }
        }
        return SessionAppLink(workspace = workspaceId, sessionId = tabSessionId ?: rawSession, fallbackUrl = null)
    }

    private fun decodeSegment(raw: String): String? {
        if (raw.isEmpty() || '+' in raw) return null
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull() ?: return null
        if (decoded.isEmpty() || decoded == "." || decoded == "..") return null
        if (decoded.any { it.code < 32 || it.code == 127 || it == '/' || it == '\\' }) return null
        return decoded
    }

    private fun isSafeId(raw: String): Boolean =
        raw.isNotEmpty() && raw.length <= 200 &&
            raw.all { it.code < 0x80 && (it.isLetterOrDigit() || it == '_' || it == '-') }
}

enum class SessionRouteFailure {
    NO_WORKSPACE,
    ENCRYPTED_WORKSPACE,
    SESSION_MISSING,
}

sealed interface SessionRouteDecision {
    data object Wait : SessionRouteDecision
    data class SwitchWorkspace(val workspace: Workspace) : SessionRouteDecision
    data class OpenSession(val sessionId: String) : SessionRouteDecision
    data class Discard(val failure: SessionRouteFailure) : SessionRouteDecision
}

object SessionRouteResolver {
    data class Context(
        val ready: Boolean,
        val workspaces: List<Workspace>,
        val selectedWorkspaceId: String?,
        val loading: Boolean,
        val connected: Boolean,
        val sessionIds: Set<String>,
    )

    fun resolve(link: SessionAppLink, context: Context): SessionRouteDecision {
        if (!context.ready) return SessionRouteDecision.Wait
        val targetWorkspace = if (link.workspace != null) {
            context.workspaces.firstOrNull {
                it.id == link.workspace || it.slug?.equals(link.workspace, ignoreCase = true) == true
            } ?: return SessionRouteDecision.Discard(SessionRouteFailure.NO_WORKSPACE)
        } else {
            val currentId = context.selectedWorkspaceId ?: return SessionRouteDecision.Wait
            context.workspaces.firstOrNull { it.id == currentId }
                ?: return SessionRouteDecision.Discard(SessionRouteFailure.NO_WORKSPACE)
        }

        if (targetWorkspace.contentMode == WorkspaceContentMode.E2EE) {
            return SessionRouteDecision.Discard(SessionRouteFailure.ENCRYPTED_WORKSPACE)
        }
        if (targetWorkspace.id != context.selectedWorkspaceId) {
            return SessionRouteDecision.SwitchWorkspace(targetWorkspace)
        }
        if (link.sessionId in context.sessionIds) {
            return SessionRouteDecision.OpenSession(link.sessionId)
        }
        if (targetWorkspace.contentMode == WorkspaceContentMode.UNKNOWN || context.loading || !context.connected) {
            return SessionRouteDecision.Wait
        }
        return SessionRouteDecision.Discard(SessionRouteFailure.SESSION_MISSING)
    }
}
