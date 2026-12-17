package app.lody.android.today

import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class TodayFocusEvent(
    val date: String,
    val target: TodayFocusTarget,
)

data class TodayStoreState(
    val scope: RuntimeScope,
    val ownerUserId: String,
    val anchorDate: String,
    val localToday: String,
    val registeredDates: Set<String> = emptySet(),
    val streamDates: List<String> = listOf(anchorDate),
    val pages: Map<String, TodayPageModel> = emptyMap(),
    val isPlaintext: Boolean = true,
) {
    val isViewingOtherMember: Boolean get() = ownerUserId != scope.accountId
    val isAnchoredAtToday: Boolean get() = anchorDate == localToday
}

/**
 * Manages Today pages, lazy loading/eviction, local snapshot caching, member switching,
 * midnight rollover, and live runtime events for one account/workspace scope.
 * Mirrors iOS `TodayStore`.
 */
class TodayStore(
    val scope: RuntimeScope,
    initialOwnerUserId: String = scope.accountId,
    initialAnchorDate: String = TodayDateHelper.localToday(),
    private val service: TodayService,
    private val coroutineScope: CoroutineScope,
    private val todayClock: () -> String = { TodayDateHelper.localToday() },
) {
    private val storeGeneration: Long = service.snapshotGeneration
    private val pinnedDates = LinkedHashSet<String>()
    private var linkedDates = emptySet<String>()
    private var movingDates = emptySet<String>()
    private val openDates = LinkedHashSet<String>()
    private val loadingDates = LinkedHashSet<String>()
    private var eventJob: Job? = null
    private var refreshJob: Job? = null

    private val _state = MutableStateFlow(
        TodayStoreState(
            scope = scope,
            ownerUserId = initialOwnerUserId,
            anchorDate = initialAnchorDate,
            localToday = todayClock(),
            streamDates = listOf(initialAnchorDate),
            isPlaintext = service.isPlaintextWorkspace(scope.workspaceId),
        ),
    )
    val state: StateFlow<TodayStoreState> = _state.asStateFlow()

    private val _focusEvents = MutableSharedFlow<TodayFocusEvent>(extraBufferCapacity = 16)
    val focusEvents: SharedFlow<TodayFocusEvent> = _focusEvents.asSharedFlow()

    fun start() {
        val plaintext = service.isPlaintextWorkspace(scope.workspaceId)
        _state.value = _state.value.copy(isPlaintext = plaintext)
        if (!plaintext) return
        if (eventJob == null) {
            eventJob = coroutineScope.launch {
                service.events.collect { emission ->
                    if (emission.scope != scope) return@collect
                    when (val event = emission.event) {
                        is RuntimeEvent.TodayPageUpdated ->
                            applyPageUpdate(event.page, notifyFocus = event.page.focusIntent != null)
                        is RuntimeEvent.TodayDatesChanged -> {
                            val current = _state.value
                            if (event.workspaceId == scope.workspaceId && event.userId == current.ownerUserId) {
                                val nextRegistered = current.registeredDates + event.dates
                                _state.value = current.copy(
                                    registeredDates = nextRegistered,
                                    streamDates = TodayRichTextCodec.buildStreamDates(current.anchorDate, nextRegistered, current.pages),
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
        refreshDatesAndOpenInitial()
    }

    fun dispose() {
        eventJob?.cancel()
        eventJob = null
        refreshJob?.cancel()
        refreshJob = null
        val owner = _state.value.ownerUserId
        val toClose = openDates.toList()
        linkedDates = emptySet()
        movingDates = emptySet()
        openDates.clear()
        loadingDates.clear()
        if (toClose.isNotEmpty()) {
            coroutineScope.launch {
                for (date in toClose) service.closePage(scope, owner, date)
            }
        }
    }

    fun pinDate(date: String, pinned: Boolean) {
        if (pinned) pinnedDates.add(date) else pinnedDates.remove(date)
    }

    fun switchOwner(nextOwnerUserId: String, anchorDate: String? = null) {
        val current = _state.value
        val nextToday = todayClock()
        val nextAnchor = anchorDate?.takeIf { TodayDateHelper.isValidDate(it) } ?: nextToday
        if (nextOwnerUserId == current.ownerUserId) {
            if (nextAnchor != current.anchorDate) jumpToDate(nextAnchor)
            return
        }
        val prevOwner = current.ownerUserId
        val toClose = openDates.toList()
        linkedDates = emptySet()
        movingDates = emptySet()
        openDates.clear()
        loadingDates.clear()
        if (toClose.isNotEmpty()) {
            coroutineScope.launch {
                for (date in toClose) service.closePage(scope, prevOwner, date)
            }
        }
        _state.value = current.copy(
            ownerUserId = nextOwnerUserId,
            anchorDate = nextAnchor,
            localToday = nextToday,
            registeredDates = emptySet(),
            pages = emptyMap(),
            streamDates = listOf(nextAnchor),
        )
        refreshDatesAndOpenInitial()
    }

    fun jumpToDate(date: String) {
        if (!TodayDateHelper.isValidDate(date)) return
        val current = _state.value
        val nextStream = TodayRichTextCodec.buildStreamDates(date, current.registeredDates, current.pages)
        _state.value = current.copy(anchorDate = date, streamDates = nextStream)
        coroutineScope.launch { ensureLoaded(nextStream.take(3)) }
    }

    fun backToToday() {
        val nextToday = todayClock()
        _state.value = _state.value.copy(localToday = nextToday)
        jumpToDate(nextToday)
    }

    /** Called on system date/timezone change or foreground resume; prepends new today without losing scroll. */
    fun checkDayRollover() {
        val nextToday = todayClock()
        val current = _state.value
        if (nextToday == current.localToday) return
        val wasAtToday = current.anchorDate == current.localToday
        val nextAnchor = if (wasAtToday) nextToday else current.anchorDate
        val nextStream = TodayRichTextCodec.buildStreamDates(nextAnchor, current.registeredDates, current.pages)
        _state.value = current.copy(localToday = nextToday, anchorDate = nextAnchor, streamDates = nextStream)
        if (wasAtToday) ensureDateLoaded(nextToday)
    }

    fun refreshPlaintextMode() {
        val plaintext = service.isPlaintextWorkspace(scope.workspaceId)
        val current = _state.value
        if (plaintext == current.isPlaintext) return
        if (!plaintext) {
            dispose()
            _state.value = current.copy(isPlaintext = false)
        } else {
            _state.value = current.copy(isPlaintext = true)
            start()
        }
    }

    fun ensureDateLoaded(date: String) {
        if (!_state.value.isPlaintext || date in openDates || date in loadingDates) return
        coroutineScope.launch { ensureLoaded(listOf(date)) }
    }

    /** Lazily loads nearby dates around visible viewport and evicts distant dates (never pinned or anchorDate). */
    fun updateVisibleWindow(visibleDates: Set<String>) {
        val current = _state.value
        if (!current.isPlaintext || visibleDates.isEmpty()) return
        val stream = current.streamDates
        val indices = visibleDates.mapNotNull { d -> stream.indexOf(d).takeIf { it >= 0 } }
        val minIdx = indices.minOrNull() ?: return
        val maxIdx = indices.maxOrNull() ?: return
        val loadStart = (minIdx - 1).coerceAtLeast(0)
        val loadEnd = (maxIdx + 3).coerceAtMost(stream.lastIndex)
        if (loadStart <= loadEnd) {
            val toLoad = (loadStart..loadEnd).map { stream[it] }.filter { it !in openDates && it !in loadingDates }
            if (toLoad.isNotEmpty()) {
                coroutineScope.launch { ensureLoaded(toLoad) }
            }
        }
        if (openDates.size > MAX_RETAINED_PAGES) {
            val keepStart = (minIdx - 4).coerceAtLeast(0)
            val keepEnd = (maxIdx + 6).coerceAtMost(stream.lastIndex)
            val keepSet = (keepStart..keepEnd).map { stream[it] }.toSet()
            val owner = current.ownerUserId
            val evict = openDates.filter { it != current.anchorDate && it !in keepSet && it !in pinnedDates && it !in linkedDates && it !in movingDates }
            for (date in evict) {
                openDates.remove(date)
                coroutineScope.launch { service.closePage(scope, owner, date) }
            }
        }
    }

    suspend fun runCommand(date: String, command: TodayCommandInput): TodayPageModel? =
        commandOutcome(date, command)?.page

    private suspend fun commandOutcome(date: String, command: TodayCommandInput, notifyFocus: Boolean = true): TodayCommandOutcome? {
        val current = _state.value
        if (!current.isPlaintext) return null
        if (date !in openDates) ensureLoaded(listOf(date))
        return try {
            if (_state.value.ownerUserId != current.ownerUserId || date !in openDates) return null
            val result = service.runCommand(scope, current.ownerUserId, date, command)
            if (_state.value.ownerUserId != current.ownerUserId || date !in openDates) return null
            val other = result.otherPage
            if (other == null) {
                applyPageUpdate(result.page, notifyFocus = notifyFocus)
            } else {
                linkedDates = setOf(date, other.date)
                applyPageUpdate(result.page, notifyFocus = false)
                applyPageUpdate(other, notifyFocus = false)
                val focused = if (other.focusIntent != null) other else result.page
                if (notifyFocus) focused.focusIntent?.let { _focusEvents.tryEmit(TodayFocusEvent(focused.date, it)) }
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    suspend fun moveAcross(
        date: String,
        targetDate: String,
        ids: List<String>,
        parentId: String? = null,
        index: Int? = null,
        within: String? = null,
        sourceRows: List<TodayNodeRow> = _state.value.pages[date]?.visible.orEmpty(),
        retainSelection: Boolean = false,
    ): Boolean {
        val owner = _state.value.ownerUserId
        if (date == targetDate || movingDates.isNotEmpty()) return false
        val selected = ids.toSet()
        val byId = sourceRows.associateBy { it.id }
        val roots = sourceRows.filter { row ->
            row.id in selected && row.id != within &&
                generateSequence(row.parentId) { byId[it]?.parentId }.none { it in selected && it != within }
        }.map { it.id }
        if (roots.isEmpty()) return false
        movingDates = setOf(date, targetDate)
        return try {
            ensureLoaded(listOf(targetDate))
            if (owner != _state.value.ownerUserId || date !in openDates || targetDate !in openDates) return false
            val result = commandOutcome(date, TodayCommandInput.MoveAcross(roots, targetDate, parentId, index, within), notifyFocus = retainSelection)
            result?.otherPage != null
        } finally {
            if (owner == _state.value.ownerUserId) movingDates = emptySet()
        }
    }

    suspend fun getSubtree(date: String, rootId: String): TodaySubtreeModel? {
        if (!_state.value.isPlaintext) return null
        if (date !in openDates) ensureLoaded(listOf(date))
        return try {
            service.getSubtree(scope, _state.value.ownerUserId, date, rootId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** The node's image file on [date]'s open page, or `null` when it cannot be loaded now. */
    suspend fun resolveImage(date: String, nodeId: String): String? {
        if (!_state.value.isPlaintext) return null
        if (date !in openDates) ensureLoaded(listOf(date))
        return try {
            service.resolveImage(scope, _state.value.ownerUserId, date, nodeId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    suspend fun extract(date: String, ids: List<String>, includeAncestors: Boolean = false): TodayExtractOutput? {
        if (!_state.value.isPlaintext) return null
        if (date !in openDates) ensureLoaded(listOf(date))
        return try {
            service.extract(scope, _state.value.ownerUserId, date, ids, includeAncestors)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun refreshDatesAndOpenInitial() {
        refreshJob?.cancel()
        val targetOwner = _state.value.ownerUserId
        refreshJob = coroutineScope.launch {
            val localDates = runCatching { service.listLocalDates(scope, targetOwner) }.getOrDefault(emptyList())
            val remoteDates = try {
                service.listDates(scope, targetOwner)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            val current = _state.value
            if (current.ownerUserId != targetOwner) return@launch
            val nextRegistered = current.registeredDates + localDates + remoteDates
            val nextStream = TodayRichTextCodec.buildStreamDates(current.anchorDate, nextRegistered, current.pages)
            _state.value = current.copy(registeredDates = nextRegistered, streamDates = nextStream)
            ensureLoaded(nextStream.take(INITIAL_LOAD_COUNT))
        }
    }

    private suspend fun ensureLoaded(dates: List<String>) {
        val targetOwner = _state.value.ownerUserId
        for (date in dates) {
            if (_state.value.ownerUserId != targetOwner) return
            if (date in openDates || date in loadingDates) continue
            loadingDates.add(date)
            try {
                val cached = service.readLocalSnapshot(scope, targetOwner, date)
                val model = service.openPage(scope, targetOwner, date, cached)
                loadingDates.remove(date)
                if (_state.value.ownerUserId != targetOwner) {
                    service.closePage(scope, targetOwner, date)
                    return
                }
                openDates.add(date)
                applyPageUpdate(model, notifyFocus = false)
            } catch (cancelled: CancellationException) {
                loadingDates.remove(date)
                throw cancelled
            } catch (_: Exception) {
                loadingDates.remove(date)
            }
        }
    }

    private fun applyPageUpdate(page: TodayPageModel, notifyFocus: Boolean) {
        val current = _state.value
        if (page.workspaceId != scope.workspaceId || page.userId != current.ownerUserId) return
        val nextPages = current.pages + (page.date to page)
        val nextRegistered = if (!page.isEmpty) current.registeredDates + page.date else current.registeredDates
        val nextStream = TodayRichTextCodec.buildStreamDates(current.anchorDate, nextRegistered, nextPages)
        _state.value = current.copy(
            pages = nextPages,
            registeredDates = nextRegistered,
            streamDates = nextStream,
        )
        page.snapshotBase64?.takeIf { it.isNotEmpty() }?.let { snapshot ->
            val owner = current.ownerUserId
            coroutineScope.launch {
                service.writeLocalSnapshot(scope, owner, page.date, snapshot, storeGeneration)
            }
        }
        if (notifyFocus && page.focusIntent != null) {
            _focusEvents.tryEmit(TodayFocusEvent(page.date, page.focusIntent))
        }
    }

    companion object {
        private const val INITIAL_LOAD_COUNT = 5
        private const val MAX_RETAINED_PAGES = 12
    }
}
