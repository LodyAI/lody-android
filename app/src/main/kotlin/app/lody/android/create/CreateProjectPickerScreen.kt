package app.lody.android.create

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyBackdropSource
import app.lody.android.designsystem.lodyFloatingSelection
import app.lody.android.designsystem.rememberLodyBackdrop
import app.lody.android.home.RepositoryIcon
import app.lody.android.runtime.CatalogProject
import kotlinx.coroutines.CancellationException

internal enum class ProjectPickerTab { Local, GitHub }

/** Pure filtering and presentation logic for the full project picker (iOS `CreateProjectPicker`). */
internal object CreateProjectPickerModel {
    private val homePrefix = Regex("^/(Users|home)/[^/]+")

    fun initialTab(selectedProjectId: String?): ProjectPickerTab =
        if (CreateSessionModel.isGithub(selectedProjectId)) ProjectPickerTab.GitHub else ProjectPickerTab.Local

    fun localProjects(projects: List<CatalogProject>): List<CatalogProject> =
        projects.filterNot { CreateSessionModel.isGithub(it.id) }

    fun githubProjects(projects: List<CatalogProject>, repositories: List<CatalogProject>?): List<CatalogProject> =
        repositories ?: projects.filter { CreateSessionModel.isGithub(it.id) }

    fun filter(projects: List<CatalogProject>, query: String): List<CatalogProject> {
        val term = query.trim()
        if (term.isEmpty()) return projects
        return projects.filter { project ->
            listOf(project.name, project.rootPath, project.id, project.repoFullName.orEmpty())
                .any { it.contains(term, ignoreCase = true) }
        }
    }

    fun subtitle(project: CatalogProject, machineNames: Map<String, String>): String {
        val machine = if (project.machineId.isNotEmpty()) machineNames[project.machineId] ?: project.machineId else ""
        val path = project.rootPath.replace(homePrefix, "~")
        return listOf(machine, path).filter { it.isNotEmpty() }.joinToString(" · ")
    }
}

/**
 * Full-screen project picker opened from "More projects…" on the creation page (iOS
 * `CreateProjectPickerController`): Local / GitHub segmented list, per-tab search, live workspace
 * GitHub repository loading with retry, and a trailing glass action to browse folders on a computer.
 */
@Composable
internal fun CreateProjectPickerScreen(
    projects: List<CatalogProject>,
    machineNames: Map<String, String>,
    selectedProjectId: String?,
    machineName: String?,
    loadRepositories: (suspend () -> List<CatalogProject>?)?,
    onBrowse: (() -> Unit)?,
    onPick: (CatalogProject) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val pageColor = colors.bgGrouped
    val backdrop = rememberLodyBackdrop(pageColor)
    val dismissKeyboard = rememberKeyboardDismissal()

    var tab by remember(selectedProjectId) { mutableStateOf(CreateProjectPickerModel.initialTab(selectedProjectId)) }
    var localQuery by remember { mutableStateOf("") }
    var githubQuery by remember { mutableStateOf("") }
    var repositories by remember { mutableStateOf<List<CatalogProject>?>(null) }
    var repositoriesLoaded by remember { mutableStateOf(loadRepositories == null) }
    var repositoriesFailed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }

    val latestLoadRepositories by rememberUpdatedState(loadRepositories)
    val hasRepositoryLoader = loadRepositories != null
    LaunchedEffect(hasRepositoryLoader, attempt) {
        val loader = latestLoadRepositories
        if (loader == null) {
            repositoriesLoaded = true
            repositoriesFailed = false
            return@LaunchedEffect
        }
        repositoriesFailed = false
        repositoriesLoaded = false
        try {
            val loaded = loader()
            if (loaded != null) {
                repositories = loaded
            }
            repositoriesLoaded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            repositoriesFailed = true
        }
    }

    BackHandler(onBack = { dismissKeyboard(); onBack() })

    val localAll = remember(projects) { CreateProjectPickerModel.localProjects(projects) }
    val githubAll = remember(projects, repositories) { CreateProjectPickerModel.githubProjects(projects, repositories) }
    val activeQuery = if (tab == ProjectPickerTab.GitHub) githubQuery else localQuery
    val trimmedQuery = activeQuery.trim()
    val shown = remember(tab, localAll, githubAll, activeQuery) {
        CreateProjectPickerModel.filter(
            if (tab == ProjectPickerTab.GitHub) githubAll else localAll,
            activeQuery,
        )
    }

    CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
        Column(
            Modifier
                .fillMaxSize()
                .background(pageColor)
                .imePadding(),
        ) {
            CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides pageColor) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(pageColor)
                        .statusBarsPadding()
                        .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    LodyRoundGlassButton(
                        icon = LodyIcons.Back,
                        contentDescription = stringResource(R.string.chat_back),
                        onClick = { dismissKeyboard(); onBack() },
                        fillAlpha = LodyOpacity.glassControlFill,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.create_pick_project),
                            style = type.headline,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!machineName.isNullOrBlank()) {
                            Text(
                                machineName,
                                style = type.footnote,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (onBrowse != null) {
                        LodyRoundGlassButton(
                            icon = LodyIcons.FolderPlus,
                            contentDescription = stringResource(R.string.create_project_picker_browse),
                            onClick = { dismissKeyboard(); onBrowse() },
                            fillAlpha = LodyOpacity.glassControlFill,
                        )
                    }
                }
            }

            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .lodyBackdropSource(backdrop),
            ) {
                ProjectPickerSegmentedBar(
                    selected = tab,
                    onSelect = { tab = it },
                    modifier = Modifier
                        .padding(horizontal = LodyLayout.screenPaddingX)
                        .padding(top = LodySpacing.xs, bottom = LodySpacing.sm),
                )

                ProjectPickerSearchBar(
                    query = activeQuery,
                    onQueryChange = { next ->
                        if (tab == ProjectPickerTab.GitHub) githubQuery = next else localQuery = next
                    },
                    placeholder = stringResource(
                        if (tab == ProjectPickerTab.GitHub) R.string.create_project_picker_search_github
                        else R.string.create_project_picker_search_local,
                    ),
                    modifier = Modifier
                        .padding(horizontal = LodyLayout.screenPaddingX)
                        .padding(bottom = LodySpacing.md),
                )

                val showGithubStatus = tab == ProjectPickerTab.GitHub && trimmedQuery.isEmpty()
                val showGithubLoading = showGithubStatus && !repositoriesLoaded && !repositoriesFailed
                val showGithubFailed = showGithubStatus && !repositoriesLoaded && repositoriesFailed
                val showGithubEmpty = showGithubStatus && repositoriesLoaded && githubAll.isEmpty()
                val showEmptyCard = shown.isEmpty() && !showGithubLoading && !showGithubFailed && !showGithubEmpty

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                    contentPadding = PaddingValues(
                        start = LodyLayout.screenPaddingX,
                        end = LodyLayout.screenPaddingX,
                        bottom = LodySpacing.xxl,
                    ),
                ) {
                    if (shown.isNotEmpty() || showGithubLoading || showGithubFailed || showGithubEmpty) {
                        item(key = "card-top") { Spacer(Modifier.height(0.dp)) }
                        itemsIndexed(shown, key = { _, item -> "${tab.name}:${item.id}" }) { index, project ->
                            val isFirst = index == 0
                            val hasFooterRow = showGithubLoading || showGithubFailed || showGithubEmpty
                            val isLast = index == shown.lastIndex && !hasFooterRow
                            val shape = cardRowShape(isFirst, isLast)
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(shape)
                                    .background(colors.bgRaised),
                            ) {
                                ProjectPickerRow(
                                    project = project,
                                    subtitle = CreateProjectPickerModel.subtitle(project, machineNames),
                                    selected = project.id == selectedProjectId,
                                    onClick = { dismissKeyboard(); onPick(project) },
                                )
                                if (!isLast) {
                                    HorizontalDivider(
                                        color = colors.borderSubtle,
                                        thickness = Dp.Hairline,
                                        modifier = Modifier.padding(start = LodySpacing.lg + LodyIconSize.md + LodySpacing.md),
                                    )
                                }
                            }
                        }

                        if (showGithubLoading || showGithubFailed || showGithubEmpty) {
                            item(key = "github-status") {
                                val shape = cardRowShape(isFirst = shown.isEmpty(), isLast = true)
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(shape)
                                        .background(colors.bgRaised),
                                ) {
                                    when {
                                        showGithubFailed -> Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = LodySize.controlLg)
                                                .clickable(role = Role.Button) { attempt++ }
                                                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                                        ) {
                                            Icon(
                                                LodyIcons.Refresh,
                                                contentDescription = null,
                                                tint = colors.accentFg,
                                                modifier = Modifier.size(LodyIconSize.md),
                                            )
                                            Text(
                                                stringResource(R.string.create_project_picker_github_failed),
                                                style = type.body,
                                                color = colors.accentFg,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                        showGithubLoading -> Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = LodySize.controlLg)
                                                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                                        ) {
                                            LodyLoadingIndicator(Modifier.size(LodyIconSize.md))
                                            Text(
                                                stringResource(R.string.mention_loading),
                                                style = type.body,
                                                color = colors.textSecondary,
                                            )
                                        }
                                        showGithubEmpty -> Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = LodySize.controlLg)
                                                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                stringResource(R.string.create_project_picker_github_empty),
                                                style = type.body,
                                                color = colors.textSecondary,
                                            )
                                        }
                                    }
                                }
                            }
                            if (showGithubEmpty) {
                                item(key = "github-hint") {
                                    Text(
                                        stringResource(R.string.create_project_picker_github_hint),
                                        style = type.footnote,
                                        color = colors.textSecondary,
                                        modifier = Modifier.padding(
                                            start = LodySpacing.lg,
                                            end = LodySpacing.lg,
                                            top = LodySpacing.sm,
                                        ),
                                    )
                                }
                            }
                        }
                    }

                    if (showEmptyCard) {
                        item(key = "empty") {
                            Text(
                                stringResource(
                                    if (trimmedQuery.isNotEmpty()) R.string.create_project_picker_no_match
                                    else R.string.create_project_picker_empty,
                                ),
                                style = type.subhead,
                                color = colors.textTertiary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.xxl),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun cardRowShape(isFirst: Boolean, isLast: Boolean): RoundedCornerShape = RoundedCornerShape(
    topStart = if (isFirst) LodyRadius.lg else 0.dp,
    topEnd = if (isFirst) LodyRadius.lg else 0.dp,
    bottomStart = if (isLast) LodyRadius.lg else 0.dp,
    bottomEnd = if (isLast) LodyRadius.lg else 0.dp,
)

@Composable
private fun ProjectPickerSegmentedBar(
    selected: ProjectPickerTab,
    onSelect: (ProjectPickerTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val tabs = listOf(
        ProjectPickerTab.Local to stringResource(R.string.create_project_picker_local),
        ProjectPickerTab.GitHub to stringResource(R.string.create_project_picker_github),
    )
    Row(
        modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(colors.fillTertiary)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        tabs.forEach { (item, label) ->
            val active = item == selected
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 36.dp)
                    .clip(CircleShape)
                    .then(if (active) Modifier.lodyFloatingSelection(CircleShape) else Modifier)
                    .clickable(role = Role.Tab) { onSelect(item) }
                    .semantics { this.selected = active }
                    .padding(horizontal = LodySpacing.md, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = LodyTheme.typography.footnote.copy(
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (active) colors.textPrimary else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ProjectPickerSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlMd)
            .clip(CircleShape)
            .background(colors.bgRaised)
            .padding(horizontal = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Icon(
            LodyIcons.Search,
            contentDescription = null,
            tint = colors.iconTertiary,
            modifier = Modifier.size(LodyIconSize.sm),
        )
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) {
                Text(
                    placeholder,
                    style = type.body,
                    color = colors.textPlaceholder,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = type.body.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accentDefault),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = placeholder },
            )
        }
        if (query.isNotEmpty()) {
            val clearSearch = stringResource(R.string.home_search_clear)
            Box(
                Modifier
                    .size(LodySize.controlSm)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onQueryChange("") }
                    .semantics { contentDescription = clearSearch },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    LodyIcons.Close,
                    contentDescription = null,
                    tint = colors.iconTertiary,
                    modifier = Modifier.size(LodyIconSize.sm),
                )
            }
        }
    }
}

@Composable
private fun ProjectPickerRow(
    project: CatalogProject,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val isGithub = CreateSessionModel.isGithub(project.id)
    val isGroup = CreateSessionModel.isGroup(project.id)
    val repo = project.repoFullName ?: project.id.removePrefix("github:").takeIf { isGithub }

    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        when {
            repo != null -> RepositoryIcon(repo, LodyIconSize.md, opacity = 0.8f)
            isGroup -> Icon(
                LodyIcons.ProjectGroup,
                contentDescription = null,
                tint = colors.iconSecondary,
                modifier = Modifier.size(LodyIconSize.md),
            )
            else -> Icon(
                LodyIcons.Folder,
                contentDescription = null,
                tint = colors.iconSecondary,
                modifier = Modifier.size(LodyIconSize.md),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                project.name,
                style = type.body,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    style = if (project.rootPath.isNotEmpty() && !isGroup) {
                        type.footnote.copy(fontFamily = FontFamily.Monospace)
                    } else {
                        type.footnote
                    },
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
            }
        }
        if (selected) {
            Icon(
                LodyIcons.Check,
                contentDescription = null,
                tint = colors.accentFg,
                modifier = Modifier.size(LodyIconSize.sm),
            )
        }
    }
}
