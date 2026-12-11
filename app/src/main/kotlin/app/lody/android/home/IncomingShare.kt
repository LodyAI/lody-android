package app.lody.android.home

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import java.util.UUID

/**
 * Content shared into Lody from the Android system share sheet (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`).
 * Only `content://` stream URIs are accepted; external `file://` URIs are dropped so third-party apps
 * cannot direct Lody to read its own private files.
 */
data class IncomingShare(
    val prompt: String = "",
    val uris: List<Uri> = emptyList(),
    val mimeType: String? = null,
    val droppedUnsafeUris: Boolean = false,
    val requestId: String = UUID.randomUUID().toString(),
) {
    val isEmpty: Boolean get() = prompt.isEmpty() && uris.isEmpty()
}

object IncomingShares {
    internal const val MAX_TEXT_LENGTH = 32_000

    fun isShareIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return false
        return intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE
    }

    fun parse(intent: Intent?): IncomingShare? {
        if (!isShareIntent(intent) || intent == null) return null
        val subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString().orEmpty()
        val extraText = extractExtraText(intent)
        val clipText = if (extraText.isBlank()) extractClipText(intent) else ""
        val prompt = combineShareText(subject, extraText.ifBlank { clipText })

        val rawUris = extractStreamUris(intent)
        val safeUris = rawUris.filter(::isAllowedShareUri)
        val droppedUnsafe = safeUris.size < rawUris.size

        if (prompt.isEmpty() && safeUris.isEmpty() && !droppedUnsafe) return null
        return IncomingShare(
            prompt = prompt,
            uris = safeUris,
            mimeType = intent.type?.trim()?.takeIf(String::isNotEmpty),
            droppedUnsafeUris = droppedUnsafe,
        )
    }

    /**
     * Clears parsed share fields from the Java [Intent] so Activity recreation cannot replay the
     * same share. Android's ActivityRecord URI permission grants remain active for this Activity.
     */
    fun clear(intent: Intent) {
        intent.action = null
        intent.removeExtra(Intent.EXTRA_TEXT)
        intent.removeExtra(Intent.EXTRA_SUBJECT)
        intent.removeExtra(Intent.EXTRA_HTML_TEXT)
        intent.removeExtra(Intent.EXTRA_STREAM)
        intent.clipData = null
    }

    internal fun isAllowedShareUri(uri: Uri): Boolean =
        uri.scheme.equals(ContentResolver.SCHEME_CONTENT, ignoreCase = true)

    internal fun combineShareText(subject: String, text: String): String {
        val cleanSubject = normalizeLineEndings(subject).trim()
        val cleanText = normalizeLineEndings(text).trim()
        val combined = when {
            cleanSubject.isEmpty() -> cleanText
            cleanText.isEmpty() -> cleanSubject
            cleanText.contains(cleanSubject, ignoreCase = true) -> cleanText
            cleanSubject.contains(cleanText, ignoreCase = true) -> cleanSubject
            else -> "$cleanSubject\n$cleanText"
        }
        return if (combined.length > MAX_TEXT_LENGTH) combined.take(MAX_TEXT_LENGTH) else combined
    }

    private fun normalizeLineEndings(value: String): String =
        value.replace("\r\n", "\n").replace('\r', '\n')

    private fun extractExtraText(intent: Intent): String {
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val parts = runCatching { intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT) }.getOrNull()
                ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                .orEmpty()
            if (parts.isNotEmpty()) return parts.joinToString("\n")
        }
        return runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty() }.getOrDefault("")
    }

    private fun extractClipText(intent: Intent): String {
        val clip = intent.clipData ?: return ""
        val parts = mutableListOf<String>()
        for (i in 0 until clip.itemCount) {
            val item = clip.getItemAt(i) ?: continue
            // Only collect text-only items so URI-only items never turn into prompt text.
            if (item.uri != null) continue
            val value = item.text?.toString()?.trim().orEmpty()
            if (value.isNotEmpty()) parts += value
        }
        return parts.joinToString("\n")
    }

    private fun extractStreamUris(intent: Intent): List<Uri> {
        val uris = LinkedHashSet<Uri>()
        if (intent.action == Intent.ACTION_SEND) {
            readStreamUri(intent)?.let(uris::add)
        } else if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val list = readStreamUriList(intent)
            if (list.isNotEmpty()) {
                uris.addAll(list)
            } else {
                // Some senders mistakenly pack a single EXTRA_STREAM Uri into ACTION_SEND_MULTIPLE.
                readStreamUri(intent)?.let(uris::add)
            }
        }
        val clip = intent.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let(uris::add)
            }
        }
        return uris.toList()
    }

    @Suppress("DEPRECATION")
    private fun readStreamUri(intent: Intent): Uri? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun readStreamUriList(intent: Intent): List<Uri> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }
    }.getOrDefault(emptyList())
}

enum class IncomingShareFailure {
    NO_WORKSPACE,
    ENCRYPTED_WORKSPACE,
    WORKSPACE_UNCONFIRMED,
    READ_ONLY_WORKSPACE,
    UNREADABLE,
}

sealed interface IncomingShareDecision {
    data object Wait : IncomingShareDecision
    data class OpenCreate(val workspace: Workspace) : IncomingShareDecision
    data class Discard(val failure: IncomingShareFailure) : IncomingShareDecision
}

object IncomingShareResolver {
    data class Context(
        val ready: Boolean,
        val workspaces: List<Workspace>,
        val selectedWorkspace: Workspace?,
        val readOnly: Boolean = false,
    )

    fun resolve(share: IncomingShare, context: Context): IncomingShareDecision {
        if (share.isEmpty) return IncomingShareDecision.Discard(IncomingShareFailure.UNREADABLE)
        if (!context.ready) return IncomingShareDecision.Wait
        if (context.workspaces.isEmpty()) return IncomingShareDecision.Discard(IncomingShareFailure.NO_WORKSPACE)

        val selected = context.selectedWorkspace ?: return IncomingShareDecision.Wait
        val workspace = context.workspaces.firstOrNull { it.id == selected.id } ?: selected

        return when (workspace.contentMode) {
            WorkspaceContentMode.E2EE -> IncomingShareDecision.Discard(IncomingShareFailure.ENCRYPTED_WORKSPACE)
            WorkspaceContentMode.UNKNOWN -> IncomingShareDecision.Wait
            WorkspaceContentMode.PLAINTEXT -> {
                if (context.readOnly) {
                    IncomingShareDecision.Discard(IncomingShareFailure.READ_ONLY_WORKSPACE)
                } else {
                    IncomingShareDecision.OpenCreate(workspace)
                }
            }
        }
    }
}
