package io.github.first_uninteresting_username.purple.feature.history

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** One past conversation in the list. */
data class HistoryItem(val id: Long, val title: String, val whenLabel: String)

data class HistoryLine(val fromUser: Boolean, val text: String)

data class HistorySource(val url: String, val title: String)

/** A conversation opened in the detail pane. */
data class HistoryDetail(
    val id: Long,
    val title: String,
    val whenLabel: String,
    val lines: List<HistoryLine>,
    val sources: List<HistorySource>,
    /** "Gemini $0.012 · Exa $0.004", null when nothing was billed. */
    val cost: String?,
    /** "3 tool calls", null when none. */
    val tools: String?,
)

data class HistoryUiState(
    val query: String = "",
    val items: List<HistoryItem> = emptyList(),
    val selected: HistoryDetail? = null,
    val loading: Boolean = false,
)

data class HistoryActions(
    val onQuery: (String) -> Unit = {},
    val onSelect: (Long) -> Unit = {},
    val onCloseDetail: () -> Unit = {},
    val onDelete: (Long) -> Unit = {},
    /** Start a new voice session that picks this conversation up (seeded with its transcript). */
    val onContinue: (Long) -> Unit = {},
    val onOpenSource: (String) -> Unit = {},
    val onBack: () -> Unit = {},
)

/**
 * Past conversations (PLAN.md "History"): searchable list + detail with both sides of the
 * transcript, sources and cost. List and detail side by side on expanded widths (≥ 840 dp),
 * one at a time otherwise.
 */
@Composable
fun HistoryScreen(state: HistoryUiState, actions: HistoryActions, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val twoPane = maxWidth >= 840.dp
        if (twoPane) {
            Row(Modifier.fillMaxSize()) {
                HistoryList(state, actions, Modifier.width(360.dp).fillMaxHeight())
                VerticalDivider()
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    state.selected?.let { DetailPane(it, actions, showBack = false) }
                        ?: Text(
                            if (state.items.isEmpty()) "" else "Pick a conversation",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.Center),
                        )
                }
            }
        } else {
            val detail = state.selected
            if (detail != null) {
                BackHandler(onBack = actions.onCloseDetail)
                DetailPane(detail, actions, showBack = true)
            } else {
                HistoryList(state, actions, Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun HistoryList(state: HistoryUiState, actions: HistoryActions, modifier: Modifier) {
    Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("History", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = actions.onBack) { Text("Done") }
        }
        OutlinedTextField(
            value = state.query,
            onValueChange = actions.onQuery,
            label = { Text("Search conversations") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        when {
            state.items.isEmpty() && state.query.isNotBlank() && !state.loading ->
                Text("Nothing matches “${state.query}”.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            state.items.isEmpty() && !state.loading ->
                Text("No conversations yet. They appear here after you talk to Purple.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            items(state.items, key = { it.id }) { item ->
                ListItem(
                    headlineContent = { Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(item.whenLabel) },
                    modifier = Modifier.clickable { actions.onSelect(item.id) },
                )
            }
        }
    }
}

@Composable
private fun DetailPane(d: HistoryDetail, actions: HistoryActions, showBack: Boolean) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showBack) TextButton(onClick = actions.onCloseDetail) { Text("Back") }
                Column(Modifier.weight(1f)) {
                    Text(d.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(d.whenLabel, d.cost, d.tools).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { actions.onDelete(d.id) }) { Text("Delete") }
            }
        }
        item {
            androidx.compose.material3.Button(onClick = { actions.onContinue(d.id) }, modifier = Modifier.fillMaxWidth()) { Text("Continue") }
        }
        items(d.lines) { line ->
            Text(
                line.text,
                style = MaterialTheme.typography.bodyLarge,
                color = if (line.fromUser) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                textAlign = if (line.fromUser) TextAlign.End else TextAlign.Start,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (d.sources.isNotEmpty()) {
            item { HorizontalDivider(); Text("Sources", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
            items(d.sources) { s ->
                ListItem(
                    headlineContent = { Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(s.url, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.clickable { actions.onOpenSource(s.url) },
                )
            }
        }
    }
}
