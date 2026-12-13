package app.lody.android.home

import app.lody.android.designsystem.LodyIconButton as IconButton
import app.lody.android.designsystem.LodyTextButton as TextButton

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import app.lody.android.R
import app.lody.android.LodyApplication
import app.lody.android.cloud.CloudMachineDisplayInfo
import app.lody.android.cloud.CloudMachineDisplayState
import app.lody.android.cloud.CloudMachineFormatting
import app.lody.android.create.CreateSessionModel
import app.lody.android.create.machineIcon
import app.lody.android.designsystem.*
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The Projects tab's "+", opened (iOS `ProjectAddMenu`): two capsules spring up from the
 * bottom-end button over a soft scrim — Add GitHub repository above Add local folder. A tap on
 * the scrim, the button again, or Back folds them.
 */
@Composable
fun ProjectAddMenu(open: Boolean, bottomInset: Dp, onDismiss: () -> Unit, onLocal: () -> Unit, onGitHub: () -> Unit) {
    BackHandler(enabled = open, onBack = onDismiss)
    AnimatedVisibility(open, enter = fadeIn(tween(LodyMotion.fastMillis)), exit = fadeOut(tween(LodyMotion.fastMillis))) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.18f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        )
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
        Column(
            Modifier.navigationBarsPadding().padding(end = LodyLayout.screenPaddingX, bottom = bottomInset),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            listOf(
                Triple(R.string.projects_add_github, LodyIcons.Github, onGitHub),
                Triple(R.string.projects_add_local, LodyIcons.Folder, onLocal),
            ).forEachIndexed { index, (label, icon, action) ->
                // The capsule nearest the button opens first.
                val delay = (1 - index) * 45
                AnimatedVisibility(
                    open,
                    enter = fadeIn(tween(160, delayMillis = delay)) +
                        scaleIn(spring(dampingRatio = 0.72f, stiffness = 520f), initialScale = 0.6f, transformOrigin = TransformOrigin(1f, 1f)) +
                        slideInVertically(spring(dampingRatio = 0.8f, stiffness = 520f)) { it / 2 },
                    exit = fadeOut(tween(120)) + scaleOut(tween(140), targetScale = 0.7f, transformOrigin = TransformOrigin(1f, 1f)) +
                        slideOutVertically(tween(140)) { it / 3 },
                ) {
                    AddCapsule(stringResource(label), icon) { action() }
                }
            }
        }
    }
}

@Composable
private fun AddCapsule(label: String, icon: ImageVector, onClick: () -> Unit) {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .lodyFloatingCapsule(elevation = LodyElevations.md, outline = false)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = LodySize.controlLg)
            .padding(horizontal = LodySpacing.lg),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Icon(icon, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.md))
        Text(label, style = LodyTheme.typography.bodyEmphasis, color = colors.textPrimary)
    }
}

/**
 * Add a local folder (web's add-local-project flow, mobile-shaped, glass form chrome):
 * pick the computer (pre-selected when [initialMachineId] is selectable or only one exists),
 * browse from home — path bar goes up a level, accepts a typed path, or creates a new folder
 * when the computer supports it — and add the folder that is open. A folder that is already a
 * project comes back as it is.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalFolderSheet(
    service: ProjectAdding,
    scope: RuntimeScope,
    onDismiss: () -> Unit,
    onAdded: (AddedLocalProject) -> Unit,
    initialMachineId: String? = null,
) {
    val colors = LodyTheme.colors
    val page = colors.bgGrouped
    val coroutines = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val cloudRepo = remember(appContext) { runCatching { (appContext as? LodyApplication)?.cloudMachines }.getOrNull() }
    val cloudInfoMap by remember(cloudRepo, scope.workspaceId) {
        cloudRepo?.observeDisplayInfo(scope.workspaceId) ?: kotlinx.coroutines.flow.emptyFlow()
    }.collectAsState(initial = emptyMap())
    val browserState = remember(service, scope, initialMachineId) {
        LocalFolderBrowserState(
            service = service,
            runtimeScope = scope,
            coroutines = coroutines,
            initialMachineId = initialMachineId,
        )
    }

    LaunchedEffect(browserState) { browserState.start() }
    DisposableEffect(browserState) { onDispose { browserState.dispose() } }

    val canDismiss by rememberUpdatedState(!browserState.isBusy)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || canDismiss },
    )

    ModalBottomSheet(
        onDismissRequest = { if (canDismiss) onDismiss() },
        sheetState = sheetState,
        containerColor = page,
    ) {
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides page) {
            val step = browserState.step
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).navigationBarsPadding().imePadding()) {
                LocalFolderHeader(
                    step = step,
                    busy = browserState.isBusy,
                    onBack = browserState::backToMachines,
                    onClose = { if (canDismiss) onDismiss() },
                    onToggleNewFolder = browserState::toggleNewFolder,
                )
                Spacer(Modifier.height(LodySpacing.md))

                when (step) {
                    is LocalFolderStep.PickMachine -> MachinePickerContent(
                        step = step,
                        cloudInfoMap = cloudInfoMap,
                        onRetry = browserState::loadMachines,
                        onPickMachine = browserState::pickMachine,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                    is LocalFolderStep.Browse -> {
                        PathBar(
                            step = step,
                            onNavigateUp = browserState::navigateUp,
                            onStartEdit = browserState::startEditingPath,
                            onDraftChange = browserState::updatePathDraft,
                            onCommitEdit = browserState::commitEditedPath,
                            onPickDrive = { drive -> browserState.openFolder(step.machine, drive) },
                        )
                        Spacer(Modifier.height(LodySpacing.sm))
                        FolderEntriesList(
                            step = step,
                            onRetry = browserState::retryCurrentFolder,
                            onOpenEntry = { path -> browserState.openFolder(step.machine, path) },
                            onLoadMore = browserState::loadMore,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                        LocalFolderFooter(
                            step = step,
                            onNewFolderNameChange = browserState::updateNewFolderName,
                            onCancelNewFolder = browserState::closePanel,
                            onSubmitNewFolder = browserState::submitNewFolder,
                            onSubmitAdd = {
                                browserState.submitAdd(
                                    onSuccess = { added ->
                                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                        onAdded(added)
                                    },
                                    onFailure = {
                                        haptics.performHapticFeedback(HapticFeedbackType.Reject)
                                    },
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalFolderHeader(
    step: LocalFolderStep,
    busy: Boolean,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onToggleNewFolder: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val browse = step as? LocalFolderStep.Browse
    val canSwitchMachine = browse?.canSwitchMachine == true
    Box(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.sm)) {
        if (canSwitchMachine) {
            LodyRoundGlassButton(
                LodyIcons.Back,
                stringResource(R.string.chat_back),
                onClick = onBack,
                modifier = Modifier.align(Alignment.CenterStart),
                fillAlpha = LodyOpacity.glassControlFill,
                enabled = !busy,
            )
        } else {
            LodyRoundGlassButton(
                LodyIcons.Close,
                stringResource(R.string.settings_agent_cancel),
                onClick = onClose,
                modifier = Modifier.align(Alignment.CenterStart),
                fillAlpha = LodyOpacity.glassControlFill,
                enabled = !busy,
            )
        }
        Text(
            browse?.machine?.name ?: stringResource(R.string.projects_add_local),
            Modifier.align(Alignment.Center).padding(horizontal = LodySize.controlLg + LodySpacing.md),
            style = type.headline,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            Modifier.align(Alignment.CenterEnd),
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (browse != null && browse.machine.supportsCreateDirectory && browse.machine.selectable) {
                LodyRoundGlassButton(
                    LodyIcons.FolderPlus,
                    stringResource(R.string.projects_local_new_folder),
                    onClick = onToggleNewFolder,
                    fillAlpha = LodyOpacity.glassControlFill,
                    enabled = browse.listing != null && !browse.loading && !busy,
                )
            }
            if (canSwitchMachine) {
                LodyRoundGlassButton(
                    LodyIcons.Close,
                    stringResource(R.string.settings_agent_cancel),
                    onClick = onClose,
                    fillAlpha = LodyOpacity.glassControlFill,
                    enabled = !busy,
                )
            }
        }
    }
}

@Composable
private fun MachinePickerContent(
    step: LocalFolderStep.PickMachine,
    cloudInfoMap: Map<String, CloudMachineDisplayInfo>,
    onRetry: () -> Unit,
    onPickMachine: (AddMachine) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Box(modifier) {
        val list = step.machines
        when {
            step.loading && list == null -> LodyLoadingIndicator(Modifier.align(Alignment.Center).size(LodySize.controlLg))
            list.isNullOrEmpty() -> Message(
                text = step.errorRes?.let { stringResource(it) } ?: stringResource(R.string.projects_local_no_machines),
            ) {
                if (step.errorRes != null) {
                    LodyGlassCapsuleButton(stringResource(R.string.chat_retry), onClick = onRetry)
                }
            }
            else -> LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                if (step.ownerBlocked) {
                    item(key = "owner_notice") {
                        LodyFormNotice(listOf(stringResource(R.string.projects_local_owner_only_notice)), LodyNoticeTone.Warning)
                    }
                }
                item(key = "machines_card") {
                    LodyFormSection(header = stringResource(R.string.projects_local_pick_machine)) {
                        list.forEachIndexed { index, item ->
                            if (index > 0) HorizontalDivider(color = colors.borderSubtle, thickness = Dp.Hairline)
                            val cloudInfo = cloudInfoMap[item.id]
                            val cloudSubtitle = cloudInfo?.let {
                                "${stringResource(CloudMachineFormatting.shapeCompactLabelRes(it.shape))} · ${stringResource(CloudMachineFormatting.displayStateShortLabelRes(it.displayState))}"
                            }
                            val subtitle = when {
                                !item.canAdd -> stringResource(R.string.projects_local_owner_only)
                                cloudSubtitle != null -> cloudSubtitle
                                item.online == false -> stringResource(R.string.home_offline)
                                item.online == true -> stringResource(R.string.projects_local_online)
                                else -> null
                            }
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = LodySize.listRowTwoLine)
                                    .clickable(enabled = item.selectable || !item.canAdd, role = Role.Button) { onPickMachine(item) }
                                    .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                            ) {
                                Icon(
                                    if (cloudInfo != null || item.readyCloud) LodyIcons.Cloud else machineIcon(CreateSessionModel.machineKind(item.os, item.name)),
                                    contentDescription = null,
                                    tint = if (item.selectable) colors.iconSecondary else colors.iconTertiary,
                                    modifier = Modifier.size(LodyIconSize.md),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        item.name,
                                        style = type.body,
                                        color = if (item.selectable) colors.textPrimary else colors.textTertiary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (!subtitle.isNullOrEmpty()) {
                                        Text(
                                            subtitle,
                                            style = type.footnote,
                                            color = if (item.online == true && item.canAdd) colors.successDefault else colors.textTertiary,
                                        )
                                    }
                                }
                                if (!item.canAdd) {
                                    Icon(LodyIcons.Lock, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.sm))
                                } else if (item.selectable) {
                                    Icon(LodyIcons.Forward, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.sm))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PathBar(
    step: LocalFolderStep.Browse,
    onNavigateUp: () -> Unit,
    onStartEdit: () -> Unit,
    onDraftChange: (String) -> Unit,
    onCommitEdit: () -> Unit,
    onPickDrive: (String) -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val busy = step.busy != BrowseBusy.Idle
    val folder = step.listing
    val editPanel = step.panel as? BrowsePanel.EditPath

    Column(
        Modifier.fillMaxWidth().padding(horizontal = LodyLayout.screenPaddingX),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(LodyRadius.lg))
                .background(colors.bgRaised)
                .heightIn(min = LodySize.controlLg)
                .padding(horizontal = LodySpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            val upLabel = stringResource(R.string.projects_local_up)
            IconButton(
                onClick = onNavigateUp,
                enabled = folder?.parent != null && !step.loading && !busy,
                modifier = Modifier.semantics { contentDescription = upLabel },
            ) {
                Icon(
                    LodyIcons.ArrowUp,
                    contentDescription = null,
                    tint = if (folder?.parent != null && !step.loading && !busy) colors.iconPrimary else colors.iconTertiary,
                    modifier = Modifier.size(LodyIconSize.md),
                )
            }
            if (editPanel != null) {
                val doneLabel = stringResource(R.string.settings_agent_operation_complete)
                BasicTextField(
                    value = editPanel.draft,
                    onValueChange = onDraftChange,
                    singleLine = true,
                    textStyle = type.subhead.copy(color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.accentDefault),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onCommitEdit() }),
                    modifier = Modifier.weight(1f).padding(vertical = LodySpacing.sm),
                    decorationBox = { inner ->
                        Box {
                            if (editPanel.draft.isEmpty()) {
                                Text(stringResource(R.string.projects_local_path_placeholder), style = type.subhead, color = colors.textPlaceholder)
                            }
                            inner()
                        }
                    },
                )
                IconButton(
                    onClick = onCommitEdit,
                    enabled = editPanel.draft.isNotBlank() && !busy,
                    modifier = Modifier.semantics { contentDescription = doneLabel },
                ) {
                    Icon(LodyIcons.Check, contentDescription = null, tint = colors.accentFg, modifier = Modifier.size(LodyIconSize.md))
                }
            } else {
                val editLabel = stringResource(R.string.settings_agent_edit)
                Text(
                    folder?.path ?: step.machine.name,
                    style = type.subhead,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                    modifier = Modifier.weight(1f)
                        .clip(RoundedCornerShape(LodyRadius.md))
                        .clickable(enabled = folder != null && !step.loading && !busy, onClick = onStartEdit)
                        .padding(horizontal = LodySpacing.xs, vertical = LodySpacing.sm),
                )
                IconButton(
                    onClick = onStartEdit,
                    enabled = folder != null && !step.loading && !busy,
                    modifier = Modifier.semantics { contentDescription = editLabel },
                ) {
                    Icon(LodyIcons.Edit, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                }
            }
        }

        // Windows drives selector when multiple drives are available.
        val drives = step.roots?.drives.orEmpty()
        if (drives.size > 1) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                drives.forEach { drive ->
                    Box(
                        Modifier.clip(RoundedCornerShape(LodyRadius.md))
                            .background(colors.bgRaised)
                            .clickable(enabled = !step.loading && !busy, role = Role.Button) { onPickDrive(drive) }
                            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
                    ) {
                        Text(drive, style = type.footnote, color = colors.textPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderEntriesList(
    step: LocalFolderStep.Browse,
    onRetry: () -> Unit,
    onOpenEntry: (String) -> Unit,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val busy = step.busy != BrowseBusy.Idle
    val folder = step.listing

    Box(modifier) {
        when {
            step.loading && folder == null -> LodyLoadingIndicator(Modifier.align(Alignment.Center).size(LodySize.controlLg))
            step.errorRes != null && folder == null -> Message(stringResource(step.errorRes)) {
                LodyGlassCapsuleButton(stringResource(R.string.chat_retry), onClick = onRetry)
            }
            folder != null -> LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                if (folder.entries.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            stringResource(R.string.projects_local_empty),
                            style = type.subhead,
                            color = colors.textTertiary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(LodySpacing.xl),
                        )
                    }
                } else {
                    item(key = "entries_card") {
                        LodyFormSection {
                            folder.entries.forEachIndexed { index, entry ->
                                if (index > 0) HorizontalDivider(color = colors.borderSubtle, thickness = Dp.Hairline)
                                val entryIcon = when {
                                    entry.unreadable -> LodyIcons.Lock
                                    entry.isGit -> LodyIcons.FolderGit
                                    else -> LodyIcons.Folder
                                }
                                val dimmed = entry.unreadable || entry.hidden
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = LodySize.listRow)
                                        .clickable(enabled = !entry.unreadable && !step.loading && !busy, role = Role.Button) {
                                            onOpenEntry(entry.path)
                                        }
                                        .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                                ) {
                                    Icon(
                                        entryIcon,
                                        contentDescription = null,
                                        tint = if (dimmed) colors.iconTertiary else colors.iconSecondary,
                                        modifier = Modifier.size(LodyIconSize.md),
                                    )
                                    Text(
                                        entry.name,
                                        style = type.body,
                                        color = if (dimmed) colors.textTertiary else colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    when {
                                        entry.registeredProjectId != null -> Text(
                                            stringResource(R.string.projects_github_added),
                                            style = type.footnote,
                                            color = colors.successDefault,
                                        )
                                        entry.unreadable -> Icon(
                                            LodyIcons.Lock,
                                            contentDescription = null,
                                            tint = colors.iconTertiary,
                                            modifier = Modifier.size(LodyIconSize.sm),
                                        )
                                        else -> Icon(
                                            LodyIcons.Forward,
                                            contentDescription = null,
                                            tint = colors.iconTertiary,
                                            modifier = Modifier.size(LodyIconSize.sm),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (folder.next != null) {
                    item(key = "load_more") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            LodyGlassCapsuleButton(
                                text = stringResource(R.string.projects_local_more),
                                onClick = onLoadMore,
                                enabled = !step.loading && !step.loadingMore && !busy,
                                loading = step.loadingMore,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalFolderFooter(
    step: LocalFolderStep.Browse,
    onNewFolderNameChange: (String) -> Unit,
    onCancelNewFolder: () -> Unit,
    onSubmitNewFolder: () -> Unit,
    onSubmitAdd: () -> Unit,
) {
    val folder = step.listing
    val creating = step.busy == BrowseBusy.CreatingFolder
    val adding = step.busy == BrowseBusy.AddingProject
    val busy = step.busy != BrowseBusy.Idle
    val newFolderPanel = step.panel as? BrowsePanel.NewFolder

    Column(
        Modifier.fillMaxWidth().padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.md),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        if (newFolderPanel != null && folder != null) {
            LodyFormSection(header = stringResource(R.string.projects_local_new_folder)) {
                LodyFormTextField(
                    value = newFolderPanel.name,
                    onValueChange = onNewFolderNameChange,
                    placeholder = stringResource(R.string.projects_local_new_folder_placeholder),
                    enabled = !creating,
                    autoFocus = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onSubmitNewFolder() }),
                )
            }
            newFolderPanel.errorRes?.let { LodyFormNotice(listOf(stringResource(it)), LodyNoticeTone.Danger) }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.settings_agent_cancel),
                    onClick = onCancelNewFolder,
                    modifier = Modifier.weight(1f),
                    enabled = !creating,
                )
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.projects_local_new_folder_create),
                    onClick = onSubmitNewFolder,
                    modifier = Modifier.weight(1f),
                    enabled = newFolderPanel.name.isNotBlank() && !creating,
                    loading = creating,
                )
            }
        }

        if (step.panel == BrowsePanel.ConfirmHome) {
            LodyFormNotice(listOf(stringResource(R.string.projects_local_home_warning)), LodyNoticeTone.Warning)
        }

        step.errorRes?.takeIf { folder != null }?.let {
            LodyFormNotice(listOf(stringResource(it)), LodyNoticeTone.Danger)
        }

        if (newFolderPanel == null) {
            val folderDisplayName = folder?.path?.trimEnd('/', '\\')?.substringAfterLast('/')?.substringAfterLast('\\')
                ?.ifEmpty { folder.path } ?: ""
            LodyGlassCapsuleButton(
                text = if (step.panel == BrowsePanel.ConfirmHome) {
                    stringResource(R.string.projects_local_home_confirm)
                } else {
                    stringResource(R.string.projects_local_add, folderDisplayName)
                },
                onClick = onSubmitAdd,
                modifier = Modifier.fillMaxWidth(),
                enabled = folder != null && !step.loading && !busy && step.panel !is BrowsePanel.EditPath,
                loading = adding,
            )
        }
    }
}

/**
 * Add a GitHub repository (iOS `GitHubRepositoryPicker`): the repositories the workspace's Lody
 * GitHub App can reach, searchable, the ones not added yet first. Adding enables it for the
 * workspace (admins and owners); a missing repository is granted on GitHub.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitHubRepoSheet(service: ProjectAdding, scope: RuntimeScope, onDismiss: () -> Unit, onAdded: (String) -> Unit, onOpenUrl: (String) -> Unit) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val coroutines = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    var list by remember { mutableStateOf<GitHubRepoList?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var authorizationRequired by remember(scope) { mutableStateOf(false) }
    val addFailed = stringResource(R.string.projects_github_add_failed)
    val installFailed = stringResource(R.string.projects_github_install_failed)
    LaunchedEffect(attempt) {
        failed = false
        try { list = service.repositories(scope) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    val install = {
        coroutines.launch {
            try { onOpenUrl(service.installUrl(scope)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: GitHubSettingsFailure) {
                if (failure.code == "authorization_required") authorizationRequired = true
                else error = installFailed
            }
            catch (_: Exception) { error = installFailed }
        }
        Unit
    }
    if (authorizationRequired) {
        AlertDialog(
            onDismissRequest = { authorizationRequired = false },
            title = { Text(stringResource(R.string.github_settings_authorization_required)) },
            text = { Text(stringResource(R.string.github_settings_authorization_hint)) },
            confirmButton = { TextButton(onClick = {
                authorizationRequired = false
                onOpenUrl(GitHubSettingsCloud.authorizationUrl())
            }) { Text(stringResource(R.string.github_settings_authorize_in_web)) } },
            dismissButton = { TextButton(onClick = { authorizationRequired = false }) { Text(stringResource(R.string.settings_agent_cancel)) } },
        )
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = colors.bgBase) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Text(
                stringResource(R.string.projects_add_github), style = type.headline, color = colors.textPrimary,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = LodySpacing.sm),
            )
            Row(
                Modifier.padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs).fillMaxWidth()
                    .clip(CircleShape).background(colors.fillSecondary).heightIn(min = LodySize.controlMd).padding(horizontal = LodySpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                Icon(LodyIcons.Search, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.sm))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text(stringResource(R.string.projects_github_search), style = type.body, color = colors.textPlaceholder)
                    BasicTextField(query, { query = it }, singleLine = true, textStyle = type.body.copy(color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.accentDefault), modifier = Modifier.fillMaxWidth())
                }
            }
            val current = list
            Box(Modifier.weight(1f)) {
                when {
                    failed -> Message(stringResource(R.string.projects_github_load_failed)) { TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.chat_retry)) } }
                    current == null -> LodyLoadingIndicator(Modifier.align(Alignment.Center).size(LodySize.controlLg))
                    current.repositories.isNullOrEmpty() -> Message(stringResource(if (current.canManage) R.string.projects_github_none else R.string.projects_github_none_member)) {
                        if (current.canManage) TextButton(onClick = install) { Text(stringResource(R.string.projects_github_install)) }
                    }
                    else -> {
                        val term = query.trim()
                        val rows = current.repositories.orEmpty().filter { term.isEmpty() || it.fullName.contains(term, ignoreCase = true) }
                            .sortedWith(compareBy<GitHubRepo> { it.enabled }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.fullName })
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(rows, key = { it.fullName }) { repo ->
                                val trailing = when {
                                    adding == repo.fullName -> "…"
                                    repo.enabled -> stringResource(R.string.projects_github_added)
                                    else -> null
                                }
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = LodySize.listRowTwoLine)
                                        .clickable(enabled = current.canManage && !repo.enabled && adding == null, role = Role.Button) {
                                            adding = repo.fullName
                                            error = null
                                            coroutines.launch {
                                                try {
                                                    service.enable(scope, repo.fullName)
                                                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                                    onAdded(repo.fullName)
                                                } catch (cancelled: CancellationException) { throw cancelled }
                                                catch (_: Exception) { error = addFailed; haptics.performHapticFeedback(HapticFeedbackType.Reject) }
                                                finally { adding = null }
                                            }
                                        }
                                        .padding(horizontal = LodyLayout.screenPaddingX),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                                ) {
                                    RepositoryIcon(repo.fullName, LodySize.avatarMd, opacity = 0.8f)
                                    Column(Modifier.weight(1f)) {
                                        Text(repo.fullName, style = type.body, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            color = if (repo.enabled || !current.canManage) colors.textSecondary else colors.textPrimary)
                                        if (repo.private) Text(stringResource(R.string.projects_github_private), style = type.footnote, color = colors.textTertiary)
                                    }
                                    when {
                                        trailing != null -> Text(trailing, style = type.footnote, color = colors.textTertiary)
                                        current.canManage -> Icon(LodyIcons.Plus, contentDescription = null, tint = colors.accentFg, modifier = Modifier.size(LodyIconSize.sm))
                                    }
                                }
                            }
                            item {
                                Column(Modifier.padding(LodyLayout.screenPaddingX), verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                                    error?.let { Text(it, style = type.footnote, color = colors.dangerDefault) }
                                    if (current.canManage) {
                                        Text(stringResource(R.string.projects_github_missing), style = type.footnote, color = colors.textTertiary)
                                        TextButton(onClick = install) { Text(stringResource(R.string.projects_github_install)) }
                                    } else {
                                        Text(stringResource(R.string.projects_github_member_note), style = type.footnote, color = colors.textTertiary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.Message(text: String, action: @Composable () -> Unit) {
    Column(Modifier.align(Alignment.Center).padding(LodySpacing.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
        Text(text, style = LodyTheme.typography.body, color = LodyTheme.colors.textSecondary, textAlign = TextAlign.Center)
        action()
    }
}
