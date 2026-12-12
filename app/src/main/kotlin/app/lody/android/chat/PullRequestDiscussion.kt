package app.lody.android.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import app.lody.android.R
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

@Composable
internal fun <T> rememberPullRequestRead(scope: RuntimeScope, link: PullRequestLink, load: suspend () -> T) =
    rememberAutoRefresh(
        scope, link,
        onError = { error ->
            AutoRefreshOutcome.Failed(Unit, retryable = error is java.io.IOException ||
                (error is GitHubWriteFailure && error.readRetryable))
        },
    ) { AutoRefreshOutcome.Ready(load()) }.state

@Composable
internal fun PullRequestDiscussion(
    modifier: Modifier,
    link: PullRequestLink,
    details: AutoRefreshState<PullRequestDetails, Unit>,
    comments: AutoRefreshState<List<PullRequestComment>, Unit>,
    header: @Composable () -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val browser = LocalUriHandler.current
    val links = remember(link, browser) {
        object : UriHandler {
            override fun openUri(uri: String) {
                runCatching {
                    val target = URI(link.url).resolve(uri).toString()
                    if (SafeExternalUrlRegex.containsMatchIn(target)) browser.openUri(target)
                }
            }
        }
    }
    val pr = (details as? AutoRefreshState.Ready)?.value
    val inset = Modifier.padding(horizontal = LodySpacing.lg)
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
        item { header() }
        item {
            Column(inset, verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                Text(pr?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.pr_description),
                    style = type.headline, color = colors.textPrimary)
                when (details) {
                    AutoRefreshState.Loading -> DiscussionNotice(R.string.pr_loading)
                    is AutoRefreshState.Failed -> DiscussionNotice(R.string.pr_load_failed)
                    is AutoRefreshState.Ready -> if (details.value.body.isBlank()) DiscussionNotice(R.string.pr_no_description)
                        else DiscussionMarkdown(details.value.body, links)
                }
            }
        }
        item { Text(stringResource(R.string.pr_comments), inset, style = type.headline, color = colors.textPrimary) }
        when (comments) {
            AutoRefreshState.Loading -> item { DiscussionNotice(R.string.pr_comments_loading, inset) }
            is AutoRefreshState.Failed -> item { DiscussionNotice(R.string.pr_comments_failed, inset) }
            is AutoRefreshState.Ready -> {
                if (comments.value.isEmpty()) item { DiscussionNotice(R.string.pr_no_comments, inset) }
                items(comments.value) { comment ->
                    Column(inset.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                        HorizontalDivider()
                        if (comment.author.isNotBlank()) Text(comment.author, style = type.headline, color = colors.textPrimary)
                        DiscussionMarkdown(comment.body.ifBlank { "—" }, links)
                    }
                }
                item {
                    val more = (pr?.commentCount ?: 0) > comments.value.size
                    DiscussionNotice(if (more) R.string.pr_more_comments else R.string.pr_comments_scope, inset)
                }
            }
        }
        item { NavigationBarSpacer() }
    }
}

@Composable
private fun DiscussionNotice(message: Int, modifier: Modifier = Modifier) {
    Text(stringResource(message), modifier, style = LodyTheme.typography.footnote, color = LodyTheme.colors.textSecondary)
}

@Composable
private fun DiscussionMarkdown(source: String, links: UriHandler) {
    val blocks by produceState<List<ParsedMarkdownBlock>>(emptyList(), source) {
        value = withContext(Dispatchers.Default) {
            MarkdownBlockSplitter.split(source).map { ChatMarkdownStore.getOrParse(it) }
        }
    }
    CompositionLocalProvider(LocalUriHandler provides links) {
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                blocks.forEach { MarkdownBlock(it) }
            }
        }
    }
}
