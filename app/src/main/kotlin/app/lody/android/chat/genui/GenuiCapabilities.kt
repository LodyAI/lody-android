package app.lody.android.chat.genui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import app.lody.android.home.SessionAppLink
import app.lody.android.home.SessionAppLinks
import app.lody.android.today.TodayDateHelper
import app.lody.android.today.TodayExternalTarget

internal enum class GenuiToastTone {
    Neutral,
    Success,
    Warning,
    Danger,
    ;

    companion object {
        fun parse(raw: String?): GenuiToastTone = when (raw?.trim()?.lowercase()) {
            "success" -> Success
            "warning" -> Warning
            "danger", "error" -> Danger
            else -> Neutral
        }
    }
}

/** Validated host effect emitted by an event-gated `lody.*` call inside a GenUI surface. */
@Immutable
internal sealed interface GenuiHostEffect {
    data class SendPrompt(val prompt: String) : GenuiHostEffect
    data class FillPrompt(val text: String) : GenuiHostEffect
    data class Copy(val text: String) : GenuiHostEffect
    data class OpenFile(val path: String, val line: Int? = null, val endLine: Int? = null) : GenuiHostEffect
    data class OpenSession(val target: String) : GenuiHostEffect
    data class OpenToday(
        val target: String? = null,
        val date: String? = null,
        val focus: String? = null,
        val userId: String? = null,
    ) : GenuiHostEffect
    data class DownloadText(val filename: String, val content: String) : GenuiHostEffect
    data class Toast(val message: String, val tone: GenuiToastTone = GenuiToastTone.Neutral) : GenuiHostEffect
}

/**
 * Host actions exposed to ` ```genui ` and ` ```genui-html ` surfaces in a conversation.
 *
 * Mirrors desktop `GenuiCapabilitiesHost` (`genui-capabilities.ts`). Every callback is optional
 * so standalone probes, previews, and read-only sessions degrade cleanly without crashing.
 */
@Immutable
internal data class GenuiHostActions(
    val workspaceId: String? = null,
    val currentUserId: String? = null,
    val sendPrompt: ((String) -> Unit)? = null,
    val fillPrompt: ((String) -> Unit)? = null,
    val copyText: ((String) -> Boolean)? = null,
    val openFile: ((String) -> Unit)? = null,
    val openSession: ((SessionAppLink) -> Unit)? = null,
    val openToday: ((TodayExternalTarget) -> Unit)? = null,
    val downloadText: ((filename: String, content: String, mimeType: String) -> Unit)? = null,
    val showToast: ((message: String, tone: GenuiToastTone) -> Unit)? = null,
    val copiedLabel: String = "Copied",
    val copyFailedLabel: String = "Unable to copy",
    val downloadTooLargeLabel: String = "Download content exceeds size limit",
    val sessionUnavailableLabel: String = "This conversation is no longer available",
)

internal val LocalGenuiHostActions = staticCompositionLocalOf<GenuiHostActions?> { null }

internal object GenuiCapabilityValidator {
    private val BareSessionIdPattern = Regex("^[A-Za-z0-9_.:-]+$")
    private val LegacySessionSchemePattern = Regex("^session://([A-Za-z0-9_-]+)/?$")
    private val ExistingLineSuffixPattern = Regex("(?::\\d+(?:-\\d+)?|#L\\d+(?:C\\d+)?(?:-L\\d+(?:C\\d+)?)?)$", RegexOption.IGNORE_CASE)
    private val UriSchemePattern = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val FileSchemePrefix = Regex("^file://", RegexOption.IGNORE_CASE)
    private val WindowsDrivePrefix = Regex("^[A-Za-z]:[/\\\\]")
    private val TodayFocusPattern = Regex("^[0-9]{1,10}@[0-9]{1,20}$")
    private val ControlCharsPattern = Regex("[\\u0000-\\u001F\\u007F]")
    private val InvalidFilenameCharsPattern = Regex("[/\\\\:*?\"<>|]")
    private val LeadingDotsPattern = Regex("^\\.+")
    private val TrailingDotsPattern = Regex("\\.+$")

    const val MAX_DOWNLOAD_FILENAME_CHARS = 120
    const val MAX_DOWNLOAD_CONTENT_CHARS = 5 * 1024 * 1024
    const val MAX_TOAST_MESSAGE_CHARS = 240

    private fun hasControlChar(value: String): Boolean =
        value.any { ch -> ch.code < 32 || ch.code == 127 }

    /** Format and validate a path argument for `lody.openFile`. */
    fun resolveOpenFileTarget(rawPath: String?, line: Int? = null, endLine: Int? = null): String? {
        if (rawPath == null) return null
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty() || hasControlChar(trimmed)) return null
        if (
            UriSchemePattern.containsMatchIn(trimmed) &&
            !FileSchemePrefix.containsMatchIn(trimmed) &&
            !WindowsDrivePrefix.containsMatchIn(trimmed)
        ) {
            return null
        }
        val validLine = line?.takeIf { it >= 1 }
        if (validLine != null && !ExistingLineSuffixPattern.containsMatchIn(trimmed)) {
            val validEnd = endLine?.takeIf { it >= validLine }
            return if (validEnd != null) "$trimmed:$validLine-$validEnd" else "$trimmed:$validLine"
        }
        return trimmed
    }

    /** Resolve a session URL, deeplink, or bare session ID for `lody.openSession`. */
    fun resolveOpenSessionTarget(rawTarget: String?, currentWorkspaceId: String?): SessionAppLink? {
        val trimmed = rawTarget?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val scopedWorkspace = currentWorkspaceId?.trim()?.takeIf { it.isNotEmpty() }
        SessionAppLinks.parse(trimmed)?.let { parsed ->
            return if (parsed.workspace == null && scopedWorkspace != null) {
                parsed.copy(workspace = scopedWorkspace)
            } else {
                parsed
            }
        }
        LegacySessionSchemePattern.matchEntire(trimmed)?.let { match ->
            return SessionAppLink(workspace = scopedWorkspace, sessionId = match.groupValues[1])
        }
        if (trimmed.length > 200 || trimmed == "." || trimmed == ".." || !BareSessionIdPattern.matches(trimmed)) {
            return null
        }
        return SessionAppLink(workspace = scopedWorkspace, sessionId = trimmed)
    }

    /** Resolve a Today deeplink, date string, focus token, or options object for `lody.openToday`. */
    fun resolveOpenTodayTarget(
        effect: GenuiHostEffect.OpenToday,
        currentWorkspaceId: String?,
        currentUserId: String?,
        todayDate: () -> String = { TodayDateHelper.localToday() },
    ): TodayExternalTarget? {
        val rawTarget = effect.target?.trim()
        if (!rawTarget.isNullOrEmpty()) {
            TodayDateHelper.parseDeepLink(rawTarget)?.let { link ->
                return TodayExternalTarget(
                    ownerUserId = link.ownerUserId,
                    anchorDate = link.date,
                    focusNodeId = link.focusNodeId,
                    workspaceId = link.workspaceId,
                )
            }
            if (currentWorkspaceId.isNullOrBlank() || currentUserId.isNullOrBlank()) return null
            if (TodayDateHelper.isValidDate(rawTarget)) {
                return TodayExternalTarget(
                    ownerUserId = currentUserId,
                    anchorDate = rawTarget,
                    workspaceId = currentWorkspaceId,
                )
            }
            if (TodayFocusPattern.matches(rawTarget)) {
                return TodayExternalTarget(
                    ownerUserId = currentUserId,
                    anchorDate = todayDate(),
                    focusNodeId = rawTarget,
                    workspaceId = currentWorkspaceId,
                )
            }
            return null
        }
        if (currentWorkspaceId.isNullOrBlank()) return null
        val userId = effect.userId?.trim()?.takeIf { it.isNotEmpty() } ?: currentUserId ?: return null
        val date = effect.date?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            if (TodayDateHelper.isValidDate(raw)) raw else return null
        } ?: todayDate()
        val focus = effect.focus?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            if (TodayFocusPattern.matches(raw)) raw else return null
        }
        return TodayExternalTarget(
            ownerUserId = userId,
            anchorDate = date,
            focusNodeId = focus,
            workspaceId = currentWorkspaceId,
        )
    }

    /** Sanitize a model-supplied filename into a safe single-segment basename. */
    fun sanitizeDownloadFilename(rawName: String?): String {
        val stripped = (rawName ?: "")
            .replace(ControlCharsPattern, "")
            .replace(InvalidFilenameCharsPattern, "-")
            .trim()
            .replace(LeadingDotsPattern, "")
            .replace(TrailingDotsPattern, "")
        if (stripped.isEmpty()) return "download.txt"
        if (stripped.length <= MAX_DOWNLOAD_FILENAME_CHARS) return stripped
        val dot = stripped.lastIndexOf('.')
        if (dot > 0 && stripped.length - dot <= 12) {
            val ext = stripped.substring(dot)
            return stripped.substring(0, MAX_DOWNLOAD_FILENAME_CHARS - ext.length) + ext
        }
        return stripped.substring(0, MAX_DOWNLOAD_FILENAME_CHARS)
    }

    /** Plain-text MIME type by extension; never emits active HTML/SVG MIME types. */
    fun resolveDownloadMimeType(filename: String): String {
        val lower = filename.lowercase()
        return when {
            lower.endsWith(".json") -> "application/json"
            lower.endsWith(".csv") -> "text/csv"
            lower.endsWith(".md") || lower.endsWith(".markdown") -> "text/markdown"
            lower.endsWith(".yaml") || lower.endsWith(".yml") -> "text/yaml"
            else -> "text/plain"
        }
    }

    /** Clips and trims toast messages to [MAX_TOAST_MESSAGE_CHARS]. */
    fun normalizeToastMessage(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.length <= MAX_TOAST_MESSAGE_CHARS) return trimmed
        return trimmed.substring(0, MAX_TOAST_MESSAGE_CHARS - 1).trimEnd() + "…"
    }
}

/** Dispatches collected `lody.*` event effects against the active host actions. */
internal fun dispatchGenuiHostEffects(
    effects: List<GenuiHostEffect>,
    host: GenuiHostActions?,
    fallbackSendPrompt: ((String) -> Unit)? = null,
    fallbackCopyText: ((String) -> Boolean)? = null,
    todayDate: () -> String = { TodayDateHelper.localToday() },
) {
    val sendPrompt = host?.sendPrompt ?: fallbackSendPrompt
    val copyText = host?.copyText ?: fallbackCopyText
    val showToast = host?.showToast
    val copiedLabel = host?.copiedLabel ?: "Copied"
    val copyFailedLabel = host?.copyFailedLabel ?: "Unable to copy"
    val downloadTooLargeLabel = host?.downloadTooLargeLabel ?: "Download content exceeds size limit"
    val sessionUnavailableLabel = host?.sessionUnavailableLabel ?: "This conversation is no longer available"
    for (effect in effects) {
        when (effect) {
            is GenuiHostEffect.SendPrompt -> {
                val trimmed = effect.prompt.trim()
                if (trimmed.isNotEmpty()) sendPrompt?.invoke(trimmed)
            }
            is GenuiHostEffect.FillPrompt -> {
                host?.fillPrompt?.invoke(effect.text)
            }
            is GenuiHostEffect.Copy -> {
                if (effect.text.isNotEmpty() && copyText != null) {
                    val ok = copyText.invoke(effect.text)
                    if (ok) {
                        showToast?.invoke(copiedLabel, GenuiToastTone.Success)
                    } else {
                        showToast?.invoke(copyFailedLabel, GenuiToastTone.Danger)
                    }
                }
            }
            is GenuiHostEffect.OpenFile -> {
                val target = GenuiCapabilityValidator.resolveOpenFileTarget(
                    rawPath = effect.path,
                    line = effect.line,
                    endLine = effect.endLine,
                )
                if (target != null) host?.openFile?.invoke(target)
            }
            is GenuiHostEffect.OpenSession -> {
                val link = GenuiCapabilityValidator.resolveOpenSessionTarget(
                    rawTarget = effect.target,
                    currentWorkspaceId = host?.workspaceId,
                )
                val openSession = host?.openSession
                if (link != null && openSession != null) {
                    openSession.invoke(link)
                } else {
                    showToast?.invoke(sessionUnavailableLabel, GenuiToastTone.Danger)
                }
            }
            is GenuiHostEffect.OpenToday -> {
                val target = GenuiCapabilityValidator.resolveOpenTodayTarget(
                    effect = effect,
                    currentWorkspaceId = host?.workspaceId,
                    currentUserId = host?.currentUserId,
                    todayDate = todayDate,
                )
                if (target != null) host?.openToday?.invoke(target)
            }
            is GenuiHostEffect.DownloadText -> {
                if (effect.content.length > GenuiCapabilityValidator.MAX_DOWNLOAD_CONTENT_CHARS) {
                    showToast?.invoke(downloadTooLargeLabel, GenuiToastTone.Danger)
                } else {
                    val safeName = GenuiCapabilityValidator.sanitizeDownloadFilename(effect.filename)
                    val mime = GenuiCapabilityValidator.resolveDownloadMimeType(safeName)
                    host?.downloadText?.invoke(safeName, effect.content, mime)
                }
            }
            is GenuiHostEffect.Toast -> {
                val message = GenuiCapabilityValidator.normalizeToastMessage(effect.message)
                if (message != null) showToast?.invoke(message, effect.tone)
            }
        }
    }
}
