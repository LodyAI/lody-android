package app.lody.android.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.R
import app.lody.android.designsystem.*
import app.lody.android.navigation.BackGestureContent
import app.lody.android.navigation.pushTransition
import app.lody.android.navigation.rememberBackGesture
import app.lody.android.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

interface RoleSettingsService {
    fun changes(scope: RuntimeScope): Flow<Unit> = emptyFlow()
    suspend fun perform(scope: RuntimeScope, action: RoleSettingsAction): RoleSettingsSnapshot
}

class RuntimeRoleSettingsService(private val owner: RuntimeOwner) : RoleSettingsService {
    override fun changes(scope: RuntimeScope): Flow<Unit> =
        owner.events.filter { it.scope == scope && it.event is RuntimeEvent.RolesChanged }.map { }

    override suspend fun perform(scope: RuntimeScope, action: RoleSettingsAction): RoleSettingsSnapshot = owner.use(scope) {
        (it.execute(RuntimeCommand.AgentRoleSettings(action)) as RuntimeResult.RoleSettings).value
    }
}

/**
 * iOS `AgentRolesController`: the last accepted list restores from memory or disk while a live read
 * replaces it; a cached list never authorizes writes; saves and deletes show immediately and roll
 * back on failure while keeping the editor draft open.
 */
internal class RolesState(
    private val service: RoleSettingsService,
    private val scope: RuntimeScope,
    private val store: SettingsSnapshotStore? = null,
) {
    var snapshot by mutableStateOf(remembered?.takeIf { it.first == scope }?.second); private set
    var live by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var mutating by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var writeError by mutableStateOf<String?>(null); private set
    var uncertain by mutableStateOf(false); private set
    private var version = 0
    private var pendingRefresh = false

    /** Restores the persisted display snapshot when nothing is in memory yet; never marks [live]. */
    suspend fun restore() {
        if (store == null || snapshot != null || live) return
        val cached = try {
            store.readSettings(scope, CACHE_KIND)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return
        try {
            val decoded = RoleSettingsJson.result(cached)
            if (snapshot == null && !live) snapshot = decoded
        } catch (_: Exception) { /* A malformed cache is ignored; the live read follows. */ }
    }

    suspend fun refresh() {
        if (mutating) {
            pendingRefresh = true
            return
        }
        val id = ++version
        busy = true
        try {
            val next = service.perform(scope, RoleSettingsAction.List)
            if (id == version) accept(next)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (id == version) error = "role_load_failed"
        } finally {
            if (id == version) busy = false
        }
        if (pendingRefresh && !mutating) {
            pendingRefresh = false
            refresh()
        }
    }

    fun beginEdit() {
        writeError = null
        uncertain = false
    }

    /** Shows [preview] (or removes [id] when null) at once; restores the list and reconciles on failure. */
    suspend fun perform(action: RoleSettingsAction, id: String, preview: RoleSetting?): Boolean {
        if (!live || mutating || uncertain) return false
        val previous = snapshot
        version++
        snapshot = previous?.let { current ->
            val others = current.roles.filterNot { it.id == id }
            current.copy(roles = (if (preview == null) others else others + preview).sortedBy { it.name.lowercase() })
        }
        mutating = true; busy = true; writeError = null; uncertain = false; pendingRefresh = false
        var succeeded = false
        try {
            accept(service.perform(scope, action))
            succeeded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            snapshot = previous
            val code = (failure as? app.lody.android.runtime.RuntimeException)?.fault?.code ?: "role_write_unknown"
            writeError = code
            uncertain = code !in KNOWN_WRITE_REFUSALS
        } finally {
            mutating = false
            busy = false
        }
        if (!succeeded) {
            pendingRefresh = false
            refresh()
        } else if (pendingRefresh) {
            pendingRefresh = false
            refresh()
        }
        return succeeded
    }

    private suspend fun accept(next: RoleSettingsSnapshot) {
        snapshot = next; live = true; error = null
        remembered = scope to next
        if (store != null) {
            try {
                store.writeSettings(scope, CACHE_KIND, RoleSettingsJson.encode(next))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { /* Only the cache is lost. */ }
        }
    }

    private companion object {
        const val CACHE_KIND = "agent-roles"
        val KNOWN_WRITE_REFUSALS = setOf(
            "role_read_only", "role_conflict", "role_duplicate",
            "role_forbidden", "role_target_unavailable", "role_invalid",
        )
        /** Process memory (one scope), ahead of the disk cache. */
        @Volatile var remembered: Pair<RuntimeScope, RoleSettingsSnapshot>? = null
    }
}

private sealed interface RoleRoute {
    data object List : RoleRoute
    data object Editor : RoleRoute
    data class ModelPicker(val machineId: String) : RoleRoute
    data class AgentPicker(val machineId: String) : RoleRoute
    data object Prompt : RoleRoute
}

@Composable
internal fun RolesScreen(
    home: ChatListUiState,
    service: RoleSettingsService?,
    scope: RuntimeScope?,
    store: SettingsSnapshotStore? = null,
    onBack: () -> Unit,
) {
    val state = remember(service, scope, store) { if (service != null && scope != null) RolesState(service, scope, store) else null }
    val tasks = rememberCoroutineScope()
    var routeStack by remember(scope) { mutableStateOf<List<RoleRoute>>(listOf(RoleRoute.List)) }
    var activeDraft by remember(scope) { mutableStateOf<RoleEditorDraft?>(null) }
    val currentHome by rememberUpdatedState(home)

    LaunchedEffect(state) {
        state ?: return@LaunchedEffect
        launch { state.restore() }
        state.refresh()
    }
    LaunchedEffect(state) {
        state ?: return@LaunchedEffect
        snapshotFlow { currentHome.sync }.drop(1).collect {
            if (!state.busy && !state.mutating && (!state.live || state.error != null)) state.refresh()
        }
    }
    LaunchedEffect(state, service, scope) {
        if (state != null && service != null && scope != null) service.changes(scope).collect { state.refresh() }
    }

    fun push(route: RoleRoute) {
        routeStack = routeStack + route
    }

    fun pop() {
        if (state?.mutating == true && routeStack.lastOrNull() == RoleRoute.Editor) return
        if (routeStack.size <= 1) {
            onBack()
            return
        }
        val leaving = routeStack.last()
        val next = routeStack.dropLast(1)
        if (leaving == RoleRoute.Editor && next.none { it == RoleRoute.Editor }) {
            activeDraft = null
        }
        routeStack = next
    }

    fun popToList() {
        activeDraft = null
        routeStack = listOf(RoleRoute.List)
    }

    fun openEditor(base: RoleSetting?) {
        val snap = state?.snapshot ?: return
        state.beginEdit()
        activeDraft = RoleEditorDraft(base = base, snapshot = snap)
        push(RoleRoute.Editor)
    }

    val currentRoute = routeStack.last()
    val previousRoute = routeStack.dropLast(1).lastOrNull()
    val canPopInternal = routeStack.size > 1
    val back = rememberBackGesture(
        enabled = canPopInternal && !(state?.mutating == true && currentRoute == RoleRoute.Editor),
        pages = { previousRoute?.let { currentRoute to it } },
        onBack = { pop() },
    )
    var lastDepth by remember { mutableIntStateOf(routeStack.size) }
    val popping = routeStack.size < lastDepth
    SideEffect { lastDepth = routeStack.size }

    BackGestureContent(
        route = currentRoute,
        gesture = back,
        isRoot = { it == RoleRoute.List },
        transitionSpec = { pushTransition(popping = popping) },
        label = "roles-settings-stack",
    ) { destination ->
        when (destination) {
            RoleRoute.List -> {
                RolesListPage(
                    home = home,
                    state = state,
                    onBack = onBack,
                    onAdd = { openEditor(null) },
                    onEdit = { openEditor(it) },
                )
            }

            RoleRoute.Editor -> {
                val draft = activeDraft
                if (draft != null && state != null) {
                    val userId = home.userId.orEmpty()
                    RoleEditorPage(
                        draft = draft,
                        userId = userId,
                        live = state.live,
                        busy = state.busy,
                        mutating = state.mutating,
                        uncertain = state.uncertain,
                        error = state.writeError,
                        onBack = { pop() },
                        onSave = {
                            val fields = draft.buildSaveFields()
                            val saveTargets = draft.buildSaveTargets()
                            val preview = draft.provisionalRole(userId)
                            tasks.launch {
                                val ok = state.perform(
                                    RoleSettingsAction.Save(
                                        id = draft.id,
                                        base = draft.base,
                                        fields = fields,
                                        targets = saveTargets,
                                    ),
                                    draft.id,
                                    preview,
                                )
                                if (ok) popToList()
                            }
                        },
                        onDelete = { base ->
                            tasks.launch {
                                if (state.perform(RoleSettingsAction.Delete(base), base.id, null)) {
                                    popToList()
                                }
                            }
                        },
                        onOpenModelPicker = { machineId -> push(RoleRoute.ModelPicker(machineId)) },
                        onOpenAgentPicker = { machineId -> push(RoleRoute.AgentPicker(machineId)) },
                        onOpenPrompt = { push(RoleRoute.Prompt) },
                    )
                }
            }

            is RoleRoute.ModelPicker -> {
                val draft = activeDraft
                if (draft != null) {
                    RoleModelPickerPage(
                        draft = draft,
                        machineId = destination.machineId,
                        onBack = { pop() },
                    )
                }
            }

            is RoleRoute.AgentPicker -> {
                val draft = activeDraft
                if (draft != null) {
                    RoleAgentPickerPage(
                        draft = draft,
                        machineId = destination.machineId,
                        onBack = { pop() },
                    )
                }
            }

            RoleRoute.Prompt -> {
                val draft = activeDraft
                if (draft != null && state != null) {
                    val userId = home.userId.orEmpty()
                    val base = draft.base
                    val readOnly = (base != null && base.ownerUserId != userId) ||
                        (base != null && !state.live) ||
                        (base != null && (base.name.length > 60 || base.description.length > 140 || base.promptPrefix.length > 32000))
                    RolePromptEditorPage(
                        draft = draft,
                        editable = !readOnly && !state.busy && !state.uncertain,
                        onBack = { pop() },
                    )
                }
            }
        }
    }
}

@Composable
private fun RolesListPage(
    home: ChatListUiState,
    state: RolesState?,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (RoleSetting) -> Unit,
) {
    val snapshot = state?.snapshot
    val allRoles = snapshot?.roles.orEmpty()
    var query by remember { mutableStateOf("") }
    val showSearch = allRoles.size > 8
    val filtered = remember(allRoles, query) {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) {
            allRoles
        } else {
            allRoles.filter { role ->
                role.name.lowercase().contains(needle) ||
                    role.description.lowercase().contains(needle) ||
                    role.targets.any {
                        it.agentName.lowercase().contains(needle) ||
                            it.machineName.lowercase().contains(needle) ||
                            it.alias.orEmpty().lowercase().contains(needle)
                    }
            }
        }
    }
    val mine = remember(filtered, home.userId) { filtered.filter { it.ownerUserId == home.userId } }
    val others = remember(filtered, home.userId) { filtered.filter { it.ownerUserId != home.userId } }
    val canAdd = state != null && state.live && snapshot?.agents?.isNotEmpty() == true

    ProviderSubpageScaffold(
        title = stringResource(R.string.settings_roles),
        onBack = onBack,
        actions = {
            LodyRoundGlassButton(
                icon = LodyIcons.Plus,
                contentDescription = stringResource(R.string.roles_add),
                onClick = onAdd,
                enabled = canAdd,
                visualSize = LodySize.controlMd,
                fillAlpha = LodyOpacity.glassControlFill,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + LodySpacing.sm,
                bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
            ),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
        ) {
            if (state?.busy == true) {
                item(key = "loading") {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = LodyLayout.screenPaddingX).clip(RoundedCornerShape(LodyRadius.full)),
                        color = LodyTheme.colors.accentDefault,
                        trackColor = LodyTheme.colors.fillTertiary,
                    )
                }
            }
            if (state?.error != null) {
                item(key = "error") {
                    LodyFormNotice(
                        lines = listOf(roleErrorText(state.error)),
                        tone = LodyNoticeTone.Danger,
                        modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    )
                }
            }
            if (showSearch) {
                item(key = "search") {
                    RoleSearchCapsule(
                        query = query,
                        placeholder = stringResource(R.string.roles_search),
                        onQueryChange = { query = it },
                        modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    )
                }
            }
            if (snapshot != null && allRoles.isEmpty()) {
                item(key = "empty") {
                    RoleEmptyState(
                        canAdd = canAdd,
                        onAdd = onAdd,
                        modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    )
                }
            } else if (filtered.isEmpty() && query.isNotBlank()) {
                item(key = "no-results") {
                    Box(
                        Modifier.fillMaxWidth().padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xl),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.roles_no_results),
                            style = LodyTheme.typography.subhead,
                            color = LodyTheme.colors.textSecondary,
                        )
                    }
                }
            }
            if (mine.isNotEmpty()) {
                item(key = "mine-group") {
                    ProviderCardGroup {
                        mine.forEachIndexed { index, role ->
                            RoleListRow(
                                role = role,
                                snapshot = snapshot,
                                onClick = { onEdit(role) },
                            )
                            if (index < mine.lastIndex) ProviderCardDivider()
                        }
                    }
                }
            }
            if (others.isNotEmpty()) {
                item(key = "others-group") {
                    ProviderCardGroup(header = stringResource(R.string.roles_shared_by_others)) {
                        others.forEachIndexed { index, role ->
                            RoleListRow(
                                role = role,
                                snapshot = snapshot,
                                onClick = { onEdit(role) },
                            )
                            if (index < others.lastIndex) ProviderCardDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoleListRow(
    role: RoleSetting,
    snapshot: RoleSettingsSnapshot?,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val agents = snapshot?.agents.orEmpty()
    val capabilities = snapshot?.capabilities.orEmpty()
    val onlineIds = snapshot?.onlineMachineIds
    val primary = role.targets.firstOrNull()
    val multiTarget = role.targets.size > 1
    val hasUnavailable = role.targets.any { it.state != "configured" }
    val primaryAgent = primary?.let { t -> agents.firstOrNull { it.machineId == t.machineId && it.id == t.agentConfigId } }
    val subtitle = remember(role, agents, capabilities) {
        if (primary == null) {
            role.description.trim()
        } else if (multiTarget) {
            null
        } else {
            val cap = RoleEditorDraft.capabilityFor(primary, agents, capabilities)
            val summary = RoleEditorDraft.runConfigSummary(primary.runConfig.modelId, primary.runConfig.modeId, primary.runConfig.options, cap)
            val parts = buildList {
                add(primary.agentName)
                addAll(summary.take(2))
            }
            parts.joinToString(" · ")
        }
    }
    val secondaryLine = subtitle ?: stringResource(R.string.roles_configured_per_machine)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.fillTertiary),
            contentAlignment = Alignment.Center,
        ) {
            Text(role.emoji, fontSize = 21.sp)
        }
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                Text(
                    role.name,
                    style = LodyTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (role.shared) {
                    Icon(LodyIcons.Users, null, Modifier.size(13.dp), tint = colors.accentFg)
                }
                if (role.promptPrefix.isNotBlank()) {
                    Icon(LodyIcons.FileText, null, Modifier.size(13.dp), tint = colors.iconTertiary)
                }
                if (hasUnavailable) {
                    Icon(LodyIcons.Alert, null, Modifier.size(13.dp), tint = colors.warningDefault)
                }
            }
            if (secondaryLine.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (primary != null && !multiTarget) {
                        AgentMark(
                            cliType = primaryAgent?.cliType,
                            agentType = primaryAgent?.agentType,
                            tint = colors.iconSecondary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    Text(
                        secondaryLine,
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            if (multiTarget) {
                ProviderPill(
                    text = "${role.targets.size}",
                    icon = LodyIcons.Desktop,
                    tone = if (hasUnavailable) ProviderBadgeTone.Warning else ProviderBadgeTone.Neutral,
                )
            } else if (primary != null) {
                val online = onlineIds?.contains(primary.machineId)
                if (online != null) {
                    OnlineStatusDot(online = online)
                }
                Text(
                    primary.machineName,
                    style = LodyTheme.typography.caption,
                    color = if (primary.state == "configured") colors.textTertiary else colors.warningDefault,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 96.dp),
                )
            }
            Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = colors.iconTertiary)
        }
    }
}

@Composable
internal fun OnlineStatusDot(online: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(7.dp)
            .clip(CircleShape)
            .background(if (online) LodyTheme.colors.successDefault else LodyTheme.colors.textDisabled),
    )
}

@Composable
internal fun RoleSearchCapsule(
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill)
            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Icon(LodyIcons.Search, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    placeholder,
                    style = LodyTheme.typography.subhead,
                    color = colors.textPlaceholder,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = LodyTheme.typography.subhead.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accentFg),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                LodyIcons.Close,
                stringResource(R.string.settings_agent_clear),
                Modifier
                    .size(LodyIconSize.sm)
                    .clickable(role = Role.Button) { onQueryChange("") },
                tint = colors.iconTertiary,
            )
        }
    }
}

@Composable
private fun RoleEmptyState(
    canAdd: Boolean,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(LodyRadius.lg))
            .background(colors.bgRaised)
            .padding(horizontal = LodySpacing.xl, vertical = LodySpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Box(
            Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(colors.fillTertiary),
            contentAlignment = Alignment.Center,
        ) {
            Text(RoleEditorDraft.DEFAULT_ROLE_EMOJI, fontSize = 28.sp)
        }
        Text(
            stringResource(R.string.roles_empty),
            style = LodyTheme.typography.subhead,
            color = colors.textSecondary,
        )
        if (canAdd) {
            LodyGlassCapsuleButton(
                text = stringResource(R.string.roles_add),
                onClick = onAdd,
            )
        }
    }
}

internal fun permissionIconFor(modeId: String?): ImageVector {
    val id = modeId?.lowercase().orEmpty()
    return when {
        id in RoleEditorDraft.FULL_ACCESS_MODES -> LodyIcons.PermissionWarning
        id == "plan" -> LodyIcons.PermissionPlan
        id in setOf("read-only", "readonly", "read_only") -> LodyIcons.Eye
        else -> LodyIcons.PermissionDefault
    }
}

@Composable
internal fun permissionTintFor(modeId: String?): Color {
    val id = modeId?.lowercase().orEmpty()
    val colors = LodyTheme.colors
    return when {
        id in RoleEditorDraft.FULL_ACCESS_MODES -> colors.dangerDefault
        id == "plan" -> colors.accentFg
        else -> colors.iconSecondary
    }
}

@Composable
internal fun roleStateText(state: String): String = stringResource(
    when (state) {
        "machineUnavailable" -> R.string.roles_machine_unavailable
        "agentUnavailable" -> R.string.roles_agent_unavailable
        else -> R.string.roles_agent_unavailable
    },
)

@Composable
internal fun roleErrorText(code: String?): String = stringResource(
    when (code) {
        "role_load_failed" -> R.string.roles_load_failed
        "role_read_only" -> R.string.roles_read_only
        "role_conflict" -> R.string.settings_agent_conflict
        "role_duplicate" -> R.string.roles_duplicate
        "role_forbidden" -> R.string.roles_access_denied
        "role_target_unavailable" -> R.string.roles_target_unavailable
        "role_invalid" -> R.string.roles_invalid
        else -> R.string.roles_unknown
    },
)
