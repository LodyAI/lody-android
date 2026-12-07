package app.lody.android.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import app.lody.android.BuildConfig
import app.lody.android.R
import app.lody.android.designsystem.*
import kotlinx.coroutines.launch

private const val LODY_WEBSITE_URL = "https://lody.ai"
private const val LODY_DOWNLOAD_URL = "https://lody.ai/download"

/**
 * Settings › About (mirrors iOS `AboutController`, `LicensesController`, and
 * `LicenseDetailController`): app version, links, acknowledgements, and full-text bundled open
 * source licenses.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    var selectedLicenseId by rememberSaveable { mutableStateOf<String?>(null) }
    var catalog by remember { mutableStateOf<List<LicenseEntry>?>(null) }

    LaunchedEffect(showLicenses) {
        if (showLicenses && catalog == null) {
            catalog = AboutLicenses.loadCatalog(context)
        }
    }

    val selectedEntry = selectedLicenseId?.let { id -> catalog?.firstOrNull { it.id == id } }
    when {
        selectedLicenseId != null -> {
            BackHandler { selectedLicenseId = null }
            LicenseDetailPage(
                entry = selectedEntry,
                loadingCatalog = catalog == null,
                onBack = { selectedLicenseId = null },
            )
        }
        showLicenses -> {
            BackHandler { showLicenses = false }
            LicensesListPage(
                entries = catalog,
                onSelect = { selectedLicenseId = it.id },
                onBack = { showLicenses = false },
            )
        }
        else -> {
            AboutRootPage(
                onOpenLicenses = { showLicenses = true },
                onBack = onBack,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutRootPage(
    onOpenLicenses: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    val snackbar = remember { SnackbarHostState() }
    val notices = rememberCoroutineScope()
    val appName = stringResource(R.string.about_app_name)
    val versionLine = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    val versionCopied = stringResource(R.string.about_version_copied)

    Scaffold(
        containerColor = colors.bgBase,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = LodySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(LodyIcons.Back, stringResource(R.string.settings_agent_back))
                }
                Text(
                    stringResource(R.string.settings_about),
                    Modifier.weight(1f),
                    style = LodyTheme.typography.headline,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
            ),
        ) {
            item(key = "app") {
                SettingsGroup {
                    SettingsLine(
                        title = appName,
                        icon = LodyIcons.Info,
                        subtitle = versionLine,
                        onClick = {
                            clipboard.setText(AnnotatedString("$appName $versionLine"))
                            notices.launch { snackbar.showSnackbar(versionCopied) }
                        },
                        trailing = {
                            Icon(
                                LodyIcons.Copy,
                                contentDescription = stringResource(R.string.about_copy_version),
                                modifier = Modifier.size(LodyIconSize.sm),
                                tint = colors.textSecondary,
                            )
                        },
                    )
                    SettingsLine(
                        title = stringResource(R.string.settings_licenses_title),
                        icon = LodyIcons.FileText,
                        onClick = onOpenLicenses,
                    )
                }
            }
            item(key = "links") {
                SettingsGroup(stringResource(R.string.about_links)) {
                    SettingsLine(
                        title = stringResource(R.string.about_website),
                        icon = LodyIcons.Compass,
                        subtitle = "lody.ai",
                        onClick = { runCatching { uriHandler.openUri(LODY_WEBSITE_URL) } },
                        trailing = {
                            Icon(
                                LodyIcons.ExternalLink,
                                contentDescription = null,
                                modifier = Modifier.size(LodyIconSize.sm),
                                tint = colors.textSecondary,
                            )
                        },
                    )
                    SettingsLine(
                        title = stringResource(R.string.about_download_apps),
                        icon = LodyIcons.Download,
                        subtitle = "lody.ai/download",
                        onClick = { runCatching { uriHandler.openUri(LODY_DOWNLOAD_URL) } },
                        trailing = {
                            Icon(
                                LodyIcons.ExternalLink,
                                contentDescription = null,
                                modifier = Modifier.size(LodyIconSize.sm),
                                tint = colors.textSecondary,
                            )
                        },
                    )
                }
            }
            item(key = "acknowledgements") {
                Text(
                    stringResource(R.string.about_acknowledgements),
                    style = LodyTheme.typography.footnote,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(horizontal = LodySpacing.xxl, vertical = LodySpacing.md),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LicensesListPage(
    entries: List<LicenseEntry>?,
    onSelect: (LicenseEntry) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    var query by rememberSaveable { mutableStateOf("") }
    val sections = remember(entries, query) {
        entries?.let { AboutLicenses.filterAndGroup(it, query) }.orEmpty()
    }

    Scaffold(
        containerColor = colors.bgBase,
        topBar = {
            Column(Modifier.fillMaxWidth().statusBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(LodyIcons.Back, stringResource(R.string.settings_agent_back))
                    }
                    Text(
                        stringResource(R.string.settings_licenses_title),
                        Modifier.weight(1f),
                        style = LodyTheme.typography.headline,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!entries.isNullOrEmpty()) {
                    LicenseSearchField(query) { query = it }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + LodySpacing.xs,
                bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
            ),
        ) {
            if (entries == null) {
                item(key = "loading") {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                return@LazyColumn
            }

            if (sections.isEmpty()) {
                item(key = "empty") {
                    Text(
                        stringResource(R.string.settings_licenses_no_match, query.trim()),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(horizontal = LodySpacing.xxl, vertical = LodySpacing.lg),
                    )
                }
                return@LazyColumn
            }

            sections.forEach { section ->
                item(key = "header:${section.key}") {
                    val headerText = if (section.isFirstParty) {
                        stringResource(R.string.settings_about)
                    } else {
                        section.key
                    }
                    Text(
                        headerText,
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(
                            start = LodySpacing.lg + LodySpacing.sm,
                            end = LodySpacing.lg,
                            top = LodySpacing.md,
                            bottom = LodySpacing.xs,
                        ),
                    )
                }
                items(section.entries, key = { it.id }) { entry ->
                    LicenseRow(entry = entry, onClick = { onSelect(entry) })
                }
            }

            if (query.isBlank()) {
                item(key = "footer") {
                    Text(
                        stringResource(R.string.settings_licenses_footer),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(horizontal = LodySpacing.xxl, vertical = LodySpacing.lg),
                    )
                }
            }
        }
    }
}

@Composable
private fun LicenseRow(entry: LicenseEntry, onClick: () -> Unit) {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .clickable(onClick = onClick)
            .padding(horizontal = LodySpacing.xxl, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                style = LodyTheme.typography.body,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.license.isNotEmpty()) {
                Text(
                    entry.license,
                    style = LodyTheme.typography.footnote,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!entry.version.isNullOrEmpty()) {
            Text(
                "v${entry.version}",
                style = LodyTheme.typography.footnote,
                color = colors.textSecondary,
                maxLines = 1,
            )
        }
        Icon(
            LodyIcons.Forward,
            contentDescription = null,
            modifier = Modifier.size(LodyIconSize.sm),
            tint = colors.textSecondary,
        )
    }
}

@Composable
private fun LicenseSearchField(query: String, onChange: (String) -> Unit) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(
        Modifier
            .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs)
            .fillMaxWidth()
            .clip(CircleShape)
            .background(colors.fillSecondary)
            .heightIn(min = LodySize.controlMd)
            .padding(horizontal = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Icon(LodyIcons.Search, null, Modifier.size(LodyIconSize.sm), tint = colors.textSecondary)
        BasicTextField(
            value = query,
            onValueChange = onChange,
            singleLine = true,
            textStyle = type.body.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.accentDefault),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                if (query.isEmpty()) {
                    Text(
                        stringResource(R.string.settings_licenses_search),
                        style = type.body,
                        color = colors.textPlaceholder,
                    )
                }
                inner()
            },
        )
        if (query.isNotEmpty()) {
            IconButton(onClick = { onChange("") }, modifier = Modifier.size(LodySize.controlSm)) {
                Icon(LodyIcons.Close, stringResource(R.string.home_search_clear), Modifier.size(LodyIconSize.sm), tint = colors.textSecondary)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LicenseDetailPage(
    entry: LicenseEntry?,
    loadingCatalog: Boolean,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    var text by remember(entry?.id) { mutableStateOf<String?>(null) }
    var loaded by remember(entry?.id) { mutableStateOf(false) }

    LaunchedEffect(entry?.id) {
        loaded = false
        text = if (entry != null) AboutLicenses.loadText(context, entry) else null
        loaded = true
    }

    Scaffold(
        containerColor = colors.bgBase,
        topBar = {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = LodySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(LodyIcons.Back, stringResource(R.string.settings_agent_back))
                }
                Text(
                    entry?.name ?: stringResource(R.string.settings_licenses_title),
                    Modifier.weight(1f),
                    style = LodyTheme.typography.headline,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding())
                .verticalScroll(rememberScrollState())
                .padding(
                    start = LodyLayout.screenPaddingX,
                    end = LodyLayout.screenPaddingX,
                    top = LodySpacing.md,
                    bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
                ),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            if (loadingCatalog || (entry != null && !loaded)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                return@Column
            }
            if (entry == null || text == null) {
                Text(
                    stringResource(R.string.settings_licenses_missing),
                    style = LodyTheme.typography.body,
                    color = colors.textSecondary,
                )
                return@Column
            }

            Text(
                entry.name,
                style = LodyTheme.typography.title,
                color = colors.textPrimary,
            )

            val meta = listOfNotNull(
                entry.version?.takeIf { it.isNotEmpty() }?.let { "v$it" },
                entry.license.takeIf { it.isNotEmpty() },
            ).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    meta,
                    style = LodyTheme.typography.callout,
                    color = colors.textSecondary,
                )
            }

            entry.url?.takeIf { it.isNotEmpty() }?.let { url ->
                Text(
                    url,
                    style = LodyTheme.typography.callout,
                    color = colors.textLink,
                    modifier = Modifier.clickable { runCatching { uriHandler.openUri(url) } },
                )
            }

            HorizontalDivider(color = colors.borderSubtle)

            SelectionContainer {
                Text(
                    text.orEmpty(),
                    style = LodyTheme.typography.code,
                    color = colors.textPrimary,
                )
            }
        }
    }
}
