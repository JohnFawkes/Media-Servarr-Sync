package io.github.johnfawkes.mediaservarrsync.ui.history

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.johnfawkes.mediaservarrsync.data.HistoryItem
import io.github.johnfawkes.mediaservarrsync.ui.Format
import io.github.johnfawkes.mediaservarrsync.ui.components.MessageState
import io.github.johnfawkes.mediaservarrsync.ui.components.StatusDot
import io.github.johnfawkes.mediaservarrsync.ui.components.Tag
import io.github.johnfawkes.mediaservarrsync.ui.theme.Palette
import io.github.johnfawkes.mediaservarrsync.ui.theme.PathStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryContent(
    state: HistoryState,
    onFilter: (StatusFilter) -> Unit = {},
    onQuery: (String) -> Unit = {},
    onRefresh: () -> Unit = {},
    onLoadMore: () -> Unit = {},
    onRetry: (HistoryItem) -> Unit = {},
) {
    val listState = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 4
        }
    }
    LaunchedEffect(nearEnd, state.canLoadMore) { if (nearEnd && state.canLoadMore) onLoadMore() }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            OutlinedTextField(
                value = state.query, onValueChange = onQuery, singleLine = true,
                placeholder = { Text("Search by path") },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = {
                    if (state.query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Outlined.Clear, "Clear search") }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusFilter.entries.forEach { f ->
                    FilterChip(selected = state.filter == f, onClick = { onFilter(f) }, label = { Text(f.label) })
                }
                Spacer(Modifier.weight(1f))
                if (!state.loading) {
                    Text("${state.total} · ${state.retentionDays}d", color = Palette.Muted, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        HorizontalDivider()
        PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            when {
                state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                state.error != null && state.items.isEmpty() ->
                    MessageState("Couldn't load the history", state.error, action = "Try again", onAction = onRefresh)
                state.items.isEmpty() -> MessageState(
                    title = if (state.query.isNotBlank() || state.filter != StatusFilter.ALL) "Nothing matches" else "No syncs yet",
                    body = if (state.filter == StatusFilter.FAILED && state.query.isBlank()) "No failed syncs in the last ${state.retentionDays} days." else null,
                    icon = if (state.filter == StatusFilter.FAILED) Icons.Outlined.CheckCircle else Icons.Outlined.History,
                )
                else -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    items(state.items, key = { it.id }) { item ->
                        HistoryRow(item, retryRequested = item.id in state.retryRequested, onRetry = { onRetry(item) })
                        HorizontalDivider()
                    }
                    if (state.loadingMore) item {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoryRow(item: HistoryItem, retryRequested: Boolean = false, onRetry: () -> Unit = {}) {
    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
    val hasDetails = item.episodes.size > 1 || item.error.length > 80
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = hasDetails) { expanded = !expanded }
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        StatusDot(item, Modifier.padding(top = 5.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.path, style = PathStyle, maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
            if (item.episodeDisplay.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                if (item.episodes.size > 1) Tag(item.episodeDisplay, Palette.Accent)
                else Text(item.episodeDisplay, color = Palette.Muted, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (item.qualityProfile.isNotBlank() || item.quality.isNotBlank() || item.customFormats.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (item.qualityProfile.isNotBlank()) Tag(item.qualityProfile, Palette.Profile)
                    if (item.quality.isNotBlank()) Tag(item.quality, Palette.Info)
                    item.customFormats.forEach { Tag(it, Palette.Format) }
                }
            }
            Spacer(Modifier.height(6.dp))
            val labelBits = listOfNotNull(item.label, "retry".takeIf { item.isRetry }, Format.seconds(item.durationS))
            Text(labelBits.joinToString("  ·  "), color = Palette.Accent, style = MaterialTheme.typography.labelSmall)
            if (item.error.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(item.error, color = Palette.Error, style = MaterialTheme.typography.bodySmall,
                    maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
            }
            AnimatedVisibility(expanded && item.episodes.size > 1) {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    item.episodes.forEach { ep ->
                        Column {
                            Text(ep.file, style = PathStyle, color = Palette.Text)
                            if (ep.quality.isNotBlank() || ep.formats.isNotEmpty()) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (ep.quality.isNotBlank()) Tag(ep.quality, Palette.Info)
                                    ep.formats.forEach { Tag(it, Palette.Format) }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(Format.relative(item.ts), color = Palette.Muted, style = MaterialTheme.typography.labelSmall)
            if (item.failed) {
                Spacer(Modifier.height(8.dp))
                when {
                    item.retrying || retryRequested -> Text("↻ retrying…", color = Palette.Muted, style = MaterialTheme.typography.labelSmall)
                    item.fixedByRetry -> Text("✓ fixed by retry", color = Palette.Success, style = MaterialTheme.typography.labelSmall)
                    item.retryStatus != null -> Text("✗ retry failed", color = Palette.Error, style = MaterialTheme.typography.labelSmall)
                    else -> OutlinedButton(onClick = onRetry, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier.height(30.dp)) {
                        Icon(Icons.Outlined.Refresh, null, Modifier.size(14.dp), tint = Palette.Error)
                        Spacer(Modifier.width(4.dp))
                        Text("Retry", color = Palette.Error, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (hasDetails) {
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (expanded) "Less" else "More",
                    tint = Palette.Muted, modifier = Modifier.padding(top = 4.dp).size(18.dp))
            }
        }
    }
}
