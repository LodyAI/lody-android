package app.lody.android.home

import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.R
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

enum class BrowseBusy { Idle, CreatingFolder, AddingProject }

sealed interface BrowsePanel {
    data object None : BrowsePanel
    data class EditPath(val draft: String) : BrowsePanel
    data class NewFolder(val name: String = "", @StringRes val errorRes: Int? = null) : BrowsePanel
    data object ConfirmHome : BrowsePanel
}

sealed interface LocalFolderStep {
    data class PickMachine(
        val machines: List<AddMachine>? = null,
        val loading: Boolean = true,
        @StringRes val errorRes: Int? = null,
        val ownerBlocked: Boolean = false,
    ) : LocalFolderStep

    data class Browse(
        val machine: AddMachine,
        val canSwitchMachine: Boolean,
        val roots: FolderRoots? = null,
        val listing: FolderListing? = null,
        val loading: Boolean = true,
        val loadingMore: Boolean = false,
        @StringRes val errorRes: Int? = null,
        val panel: BrowsePanel = BrowsePanel.None,
        val busy: BrowseBusy = BrowseBusy.Idle,
    ) : LocalFolderStep {
        val isHomeFolder: Boolean
            get() = listing != null && roots != null &&
                ProjectAdding.isSameBrowsePath(listing.path, roots.homeDir, roots.pathSeparator)
    }
}

/**
 * State machine for [LocalFolderSheet].
 *
 * Invariants:
 * - Mutually exclusive panels (`EditPath`, `NewFolder`, `ConfirmHome`) and steps (`PickMachine`, `Browse`)
 *   are encoded by sealed types so navigating or switching machines resets transient prompts automatically.
 * - `browse` and `loadMore` jobs are fenced by cancelling previous jobs on navigation or back.
 * - [dispose] sends `cancel` at most once and never after a completed project registration.
 */
@Stable
class LocalFolderBrowserState(
    private val service: ProjectAdding,
    private val runtimeScope: RuntimeScope,
    private val coroutines: CoroutineScope,
    private val initialMachineId: String? = null,
    private val browserId: String = ProjectAdding.browserId(),
) {
    var step by mutableStateOf<LocalFolderStep>(LocalFolderStep.PickMachine())
        private set

    val isBusy: Boolean
        get() = (step as? LocalFolderStep.Browse)?.let { it.busy != BrowseBusy.Idle } == true

    private var cachedMachines: List<AddMachine> = emptyList()
    private val rootsByMachine = mutableMapOf<String, FolderRoots>()
    private var loadJob: Job? = null
    private var loadMoreJob: Job? = null
    private var completed = false
    private var cancelled = false

    fun start() {
        loadMachines()
    }

    fun loadMachines() {
        loadJob?.cancel()
        loadMoreJob?.cancel()
        step = LocalFolderStep.PickMachine(loading = true)
        loadJob = coroutines.launch {
            try {
                val list = service.machines(runtimeScope, browserId)
                cachedMachines = list
                val preferred = initialMachineId?.let { id ->
                    list.firstOrNull { it.id == id && it.selectable && (it.online == true || !it.readyCloud) }
                }
                val auto = preferred ?: list.singleOrNull()?.takeIf { it.selectable && (it.online == true || !it.readyCloud) }
                if (auto != null) {
                    openFolder(auto, null)
                } else {
                    step = LocalFolderStep.PickMachine(machines = list, loading = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                step = LocalFolderStep.PickMachine(machines = null, loading = false, errorRes = R.string.projects_local_machines_failed)
            }
        }
    }

    fun pickMachine(machine: AddMachine) {
        if (!machine.canAdd) {
            val current = step as? LocalFolderStep.PickMachine ?: return
            step = current.copy(ownerBlocked = true)
            return
        }
        if (!machine.selectable) return
        openFolder(machine, null)
    }

    fun backToMachines() {
        if (isBusy) return
        loadJob?.cancel()
        loadMoreJob?.cancel()
        step = LocalFolderStep.PickMachine(machines = cachedMachines, loading = false)
    }

    fun openFolder(target: AddMachine, path: String?) {
        if (isBusy) return
        loadJob?.cancel()
        loadMoreJob?.cancel()
        val previous = (step as? LocalFolderStep.Browse)?.takeIf { it.machine.id == target.id }
        val canSwitch = cachedMachines.size > 1
        step = LocalFolderStep.Browse(
            machine = target,
            canSwitchMachine = canSwitch,
            roots = rootsByMachine[target.id],
            listing = previous?.listing,
            loading = true,
            panel = BrowsePanel.None,
            busy = BrowseBusy.Idle,
        )
        loadJob = coroutines.launch {
            try {
                val (fetchedRoots, nextListing) = coroutineScope {
                    val rootsDeferred = if (target.id in rootsByMachine) {
                        null
                    } else {
                        async {
                            try {
                                service.roots(runtimeScope, browserId, target.id)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                    val listing = service.browse(runtimeScope, browserId, target.id, path)
                    val roots = rootsDeferred?.await()
                    roots to listing
                }
                if (fetchedRoots != null) rootsByMachine[target.id] = fetchedRoots
                val current = step as? LocalFolderStep.Browse ?: return@launch
                if (current.machine.id != target.id) return@launch
                step = current.copy(
                    roots = rootsByMachine[target.id],
                    listing = nextListing,
                    loading = false,
                    errorRes = null,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val current = step as? LocalFolderStep.Browse ?: return@launch
                if (current.machine.id != target.id) return@launch
                step = current.copy(loading = false, errorRes = browseErrorRes(error))
            }
        }
    }

    fun retryCurrentFolder() {
        val current = step as? LocalFolderStep.Browse ?: return
        openFolder(current.machine, current.listing?.path)
    }

    fun navigateUp() {
        val current = step as? LocalFolderStep.Browse ?: return
        val parent = current.listing?.parent ?: return
        if (current.loading || isBusy) return
        openFolder(current.machine, parent)
    }

    fun loadMore() {
        val current = step as? LocalFolderStep.Browse ?: return
        val folder = current.listing ?: return
        val cursor = folder.next ?: return
        if (current.loading || current.loadingMore || isBusy) return
        loadMoreJob?.cancel()
        val machineId = current.machine.id
        val expectedPath = folder.path
        step = current.copy(loadingMore = true, errorRes = null)
        loadMoreJob = coroutines.launch {
            try {
                val more = service.browse(runtimeScope, browserId, machineId, expectedPath, cursor)
                val latest = step as? LocalFolderStep.Browse ?: return@launch
                if (latest.machine.id != machineId || latest.listing?.path != expectedPath) return@launch
                val existing = latest.listing.entries
                val known = existing.mapTo(HashSet()) { it.path }
                step = latest.copy(
                    listing = more.copy(entries = existing + more.entries.filter { it.path !in known }),
                    loadingMore = false,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val latest = step as? LocalFolderStep.Browse ?: return@launch
                if (latest.machine.id != machineId || latest.listing?.path != expectedPath) return@launch
                step = latest.copy(loadingMore = false, errorRes = browseErrorRes(error))
            }
        }
    }

    fun startEditingPath() {
        val current = step as? LocalFolderStep.Browse ?: return
        val folder = current.listing ?: return
        if (current.loading || isBusy) return
        step = current.copy(panel = BrowsePanel.EditPath(draft = folder.path))
    }

    fun updatePathDraft(draft: String) {
        val current = step as? LocalFolderStep.Browse ?: return
        if (current.panel !is BrowsePanel.EditPath) return
        step = current.copy(panel = BrowsePanel.EditPath(draft = draft))
    }

    fun commitEditedPath() {
        val current = step as? LocalFolderStep.Browse ?: return
        val panel = current.panel as? BrowsePanel.EditPath ?: return
        val nextPath = panel.draft.trim()
        step = current.copy(panel = BrowsePanel.None)
        if (nextPath.isNotEmpty()) openFolder(current.machine, nextPath)
    }

    fun toggleNewFolder() {
        val current = step as? LocalFolderStep.Browse ?: return
        if (current.listing == null || current.loading || isBusy) return
        val nextPanel = if (current.panel is BrowsePanel.NewFolder) BrowsePanel.None else BrowsePanel.NewFolder()
        step = current.copy(panel = nextPanel)
    }

    fun closePanel() {
        val current = step as? LocalFolderStep.Browse ?: return
        if (isBusy) return
        step = current.copy(panel = BrowsePanel.None)
    }

    fun updateNewFolderName(name: String) {
        val current = step as? LocalFolderStep.Browse ?: return
        if (current.panel !is BrowsePanel.NewFolder || isBusy) return
        step = current.copy(panel = BrowsePanel.NewFolder(name = name, errorRes = null))
    }

    fun submitNewFolder() {
        val current = step as? LocalFolderStep.Browse ?: return
        val folder = current.listing ?: return
        val panel = current.panel as? BrowsePanel.NewFolder ?: return
        if (isBusy) return
        if (!ProjectAdding.isValidFolderName(panel.name)) {
            step = current.copy(panel = panel.copy(errorRes = R.string.projects_local_new_folder_invalid_name))
            return
        }
        val machine = current.machine
        val parentPath = folder.path
        val name = panel.name
        step = current.copy(busy = BrowseBusy.CreatingFolder, panel = panel.copy(errorRes = null))
        coroutines.launch {
            try {
                val createdPath = service.createDirectory(runtimeScope, browserId, machine.id, parentPath, name)
                val latest = step as? LocalFolderStep.Browse ?: return@launch
                if (latest.machine.id != machine.id) return@launch
                step = latest.copy(busy = BrowseBusy.Idle, panel = BrowsePanel.None)
                openFolder(machine, createdPath)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val latest = step as? LocalFolderStep.Browse ?: return@launch
                if (latest.machine.id != machine.id) return@launch
                step = latest.copy(
                    busy = BrowseBusy.Idle,
                    panel = BrowsePanel.NewFolder(name = name, errorRes = createFolderErrorRes(error)),
                )
            }
        }
    }

    fun submitAdd(onSuccess: (AddedLocalProject) -> Unit, onFailure: () -> Unit = {}) {
        val current = step as? LocalFolderStep.Browse ?: return
        val folder = current.listing ?: return
        if (current.loading || isBusy || current.panel is BrowsePanel.EditPath || current.panel is BrowsePanel.NewFolder) return
        if (current.isHomeFolder && current.panel != BrowsePanel.ConfirmHome) {
            step = current.copy(panel = BrowsePanel.ConfirmHome)
            return
        }
        val machine = current.machine
        val targetPath = folder.path
        step = current.copy(panel = BrowsePanel.None, busy = BrowseBusy.AddingProject, errorRes = null)
        coroutines.launch {
            try {
                val added = service.add(runtimeScope, browserId, machine.id, targetPath)
                completed = true
                val latest = step as? LocalFolderStep.Browse
                if (latest != null && latest.machine.id == machine.id) {
                    step = latest.copy(busy = BrowseBusy.Idle)
                }
                onSuccess(added)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val latest = step as? LocalFolderStep.Browse
                if (latest != null && latest.machine.id == machine.id) {
                    step = latest.copy(busy = BrowseBusy.Idle, errorRes = registerErrorRes(error))
                }
                onFailure()
            }
        }
    }

    fun dispose() {
        loadJob?.cancel()
        loadMoreJob?.cancel()
        if (!completed && !cancelled) {
            cancelled = true
            service.cancel(runtimeScope, browserId)
        }
    }

    companion object {
        @StringRes
        fun browseErrorRes(error: Throwable): Int = when ((error as? ProjectAddFailure)?.code) {
            "access_denied" -> R.string.projects_local_owner_only_notice
            "timeout", "command_timeout", "daemon_unavailable", "machine_unavailable" -> R.string.projects_local_offline
            else -> R.string.projects_local_read_failed
        }

        @StringRes
        fun registerErrorRes(error: Throwable): Int = when ((error as? ProjectAddFailure)?.code) {
            "project_write_unknown" -> R.string.projects_local_add_unknown
            "access_denied", "workspace_read_only" -> R.string.projects_local_owner_only_notice
            else -> R.string.projects_local_add_failed
        }

        @StringRes
        fun createFolderErrorRes(error: Throwable): Int = when ((error as? ProjectAddFailure)?.code) {
            "already_exists" -> R.string.projects_local_new_folder_exists
            "access_denied", "workspace_read_only" -> R.string.projects_local_new_folder_permission
            "invalid_request" -> R.string.projects_local_new_folder_invalid_name
            "path_invalid" -> R.string.projects_local_new_folder_invalid_path
            "timeout", "command_timeout", "daemon_unavailable", "execution_failed" -> R.string.projects_local_new_folder_offline
            else -> R.string.projects_local_new_folder_failed
        }
    }
}
