package app.lody.android.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import app.lody.android.R
import app.lody.android.auth.WorkspaceRole
import app.lody.android.designsystem.*
import app.lody.android.runtime.CatalogSession
import kotlinx.coroutines.CancellationException

internal val LocalArchiveSelection = compositionLocalOf<ArchiveSelection?> { null }

internal class ArchiveSelection {
    var active by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var selected by mutableStateOf(emptySet<String>())
    var visible by mutableStateOf(emptySet<String>())
    var confirmation by mutableStateOf<Map<String, Set<String>>?>(null)

    fun start(id: String? = null) {
        if (busy) return
        selected = setOfNotNull(id).intersect(visible)
        active = true
    }

    fun cancel() {
        if (busy) return
        active = false
        selected = emptySet()
        confirmation = null
    }

    fun update(rows: Set<String>) {
        visible = rows
        selected = selected.intersect(rows)
        if (confirmation?.keys != selected) confirmation = null
    }

    fun toggle(id: String) {
        if (!busy && id in visible) selected = if (id in selected) selected - id else selected + id
    }
}

internal fun archiveTargets(sessions: List<CatalogSession>, id: String): Set<String>? {
    val targets = sessions.filter { it.id == id || it.parentSessionId == id }
    if (targets.none { it.id == id && it.archived && !ChatListModel.isTab(it) && !ChatListModel.isBot(it) }) return null
    if (targets.any { !it.archived && it.status !in setOf("idle", "pending", "completed", "error") }) return null
    return targets.mapTo(mutableSetOf()) { it.id }
}

/**
 * Web `canPermanentlyDeleteSession`: the conversation's owner or a workspace owner/admin. A Tab or side chat
 * follows the conversation it belongs to; without a recorded owner only a workspace owner/admin may.
 */
internal fun canPermanentlyDelete(sessions: List<CatalogSession>, id: String, userId: String?, role: WorkspaceRole?): Boolean {
    if (role?.canEditWorkspace == true) return true
    val session = sessions.firstOrNull { it.id == id } ?: return false
    val parent = session.parentSessionId?.let { parent -> sessions.firstOrNull { it.id == parent } }
    return !userId.isNullOrEmpty() && (parent ?: session).userId == userId
}

internal suspend fun deleteArchives(
    confirmed: Map<String, Set<String>>,
    current: () -> List<CatalogSession>,
    allowed: (String) -> Boolean,
    delete: suspend (String, List<String>) -> Unit,
): Set<String> {
    val failed = confirmed.keys.toMutableSet()
    for ((id, targets) in confirmed) {
        if (archiveTargets(current(), id) != targets || !allowed(id)) continue
        try {
            delete(id, targets.toList())
            failed.remove(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // An uncertain write is never replayed.
        }
    }
    return failed
}

@Composable
internal fun ArchiveSelectionBar(selection: ArchiveSelection, onDelete: () -> Unit) {
    val all = selection.selected == selection.visible
    Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(LodyLayout.screenPaddingX),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LodyGlassCapsuleButton(
            stringResource(if (all) R.string.home_batch_none else R.string.home_batch_all),
            onClick = { selection.selected = if (all) emptySet() else selection.visible },
            enabled = !selection.busy,
        )
        LodyGlassCapsuleButton(
            stringResource(R.string.home_batch_delete), onClick = onDelete,
            enabled = selection.selected.isNotEmpty() && !selection.busy,
            loading = selection.busy, role = LodyGlassButtonRole.Destructive,
        )
    }
}

@Composable
internal fun ArchiveConfirmation(count: Int, worktree: Boolean, dismiss: () -> Unit, confirm: () -> Unit) {
    Dialog(onDismissRequest = dismiss) {
        Column(
            Modifier.lodyFloatingSurface(shape = RoundedCornerShape(LodyRadius.xl)).padding(LodySpacing.xl),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
        ) {
            Text(stringResource(R.string.home_batch_confirm, count), style = LodyTheme.typography.headline, color = LodyTheme.colors.textPrimary)
            if (worktree) Text(stringResource(R.string.home_batch_worktree), style = LodyTheme.typography.body, color = LodyTheme.colors.textSecondary)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                LodyGlassCapsuleButton(stringResource(android.R.string.cancel), onClick = dismiss)
                LodyGlassCapsuleButton(stringResource(R.string.home_batch_delete), onClick = confirm, role = LodyGlassButtonRole.Destructive)
            }
        }
    }
}
