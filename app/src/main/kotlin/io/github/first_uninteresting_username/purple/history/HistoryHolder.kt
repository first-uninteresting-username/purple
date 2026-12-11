package io.github.first_uninteresting_username.purple.history

import io.github.first_uninteresting_username.purple.core.data.cost.CostTracker
import io.github.first_uninteresting_username.purple.core.data.db.ConversationDao
import io.github.first_uninteresting_username.purple.core.data.db.ConversationEntity
import io.github.first_uninteresting_username.purple.core.data.db.Speaker
import io.github.first_uninteresting_username.purple.feature.history.HistoryActions
import io.github.first_uninteresting_username.purple.feature.history.HistoryDetail
import io.github.first_uninteresting_username.purple.feature.history.HistoryItem
import io.github.first_uninteresting_username.purple.feature.history.HistoryLine
import io.github.first_uninteresting_username.purple.feature.history.HistorySource
import io.github.first_uninteresting_username.purple.feature.history.HistoryUiState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Backs the history screen: live list, FTS search (debounced), detail with cost. */
class HistoryHolder(
    private val scope: CoroutineScope,
    private val dao: ConversationDao,
    private val costs: CostTracker,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val now: () -> Instant = Instant::now,
) {
    private val _state = MutableStateFlow(HistoryUiState(loading = true))
    val state: StateFlow<HistoryUiState> = _state.asStateFlow()
    private var all: List<ConversationEntity> = emptyList()
    private var searchJob: Job? = null

    init {
        scope.launch {
            dao.observeAll().collect { list ->
                all = list
                if (_state.value.query.isBlank()) _state.update { it.copy(items = list.map(::item), loading = false) }
            }
        }
    }

    fun actions(onBack: () -> Unit, onOpenSource: (String) -> Unit, onContinue: (Long) -> Unit) = HistoryActions(
        onQuery = ::search,
        onSelect = ::select,
        onCloseDetail = { _state.update { it.copy(selected = null) } },
        onDelete = { id -> scope.launch { dao.delete(id); _state.update { it.copy(selected = null) }; refreshSearch() } },
        onOpenSource = onOpenSource,
        onContinue = onContinue,
        onBack = onBack,
    )

    private fun search(q: String) {
        _state.update { it.copy(query = q) }
        searchJob?.cancel()
        searchJob = scope.launch {
            delay(200)
            refreshSearch()
        }
    }

    private suspend fun refreshSearch() {
        val q = _state.value.query
        val fts = HistoryFormat.ftsQuery(q)
        val found = if (fts == null) all else runCatching { dao.search(fts) }.getOrDefault(emptyList())
        _state.update { it.copy(items = found.map(::item), loading = false) }
    }

    private fun select(id: Long) {
        scope.launch {
            val c = dao.get(id) ?: return@launch
            val turns = dao.turns(id)
            val sources = dao.sources(id)
            val tools = dao.toolCalls(id).size
            val cost = runCatching { costs.conversationCost(id) }.getOrNull()
            _state.update {
                it.copy(
                    selected = HistoryDetail(
                        id = id,
                        title = title(c),
                        whenLabel = HistoryFormat.whenLabel(c.startedAt, now(), zone()),
                        lines = turns.map { t -> HistoryLine(t.speaker == Speaker.USER, t.text) },
                        sources = sources.map { s -> HistorySource(s.url, s.title ?: s.url) },
                        cost = cost?.let { k -> HistoryFormat.cost(k.gemini, k.exa) },
                        tools = when (tools) { 0 -> null; 1 -> "1 tool call"; else -> "$tools tool calls" },
                    ),
                )
            }
        }
    }

    /** Listed by last activity (a continued conversation moves up). */
    private fun item(c: ConversationEntity) = HistoryItem(c.id, title(c), HistoryFormat.whenLabel(c.endedAt ?: c.startedAt, now(), zone()))

    private fun title(c: ConversationEntity) = c.title ?: "Conversation"
}

object HistoryFormat {
    /** User text → FTS4 MATCH: each word as a prefix term (`eiffel tow` → `eiffel* tow*`); null = no search. */
    fun ftsQuery(text: String): String? {
        val words = text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        return if (words.isEmpty()) null else words.joinToString(" ") { "$it*" }
    }

    fun whenLabel(epochMs: Long, now: Instant, zone: ZoneId, locale: Locale = Locale.getDefault()): String {
        val t = Instant.ofEpochMilli(epochMs).atZone(zone)
        val today = LocalDate.ofInstant(now, zone)
        val time = t.format(DateTimeFormatter.ofPattern("HH:mm", locale))
        return when (t.toLocalDate()) {
            today -> "Today $time"
            today.minusDays(1) -> "Yesterday $time"
            else -> t.format(DateTimeFormatter.ofPattern(if (t.year == today.year) "EEE d MMM" else "d MMM yyyy", locale)) + " $time"
        }
    }

    fun cost(gemini: Double, exa: Double): String? {
        if (gemini <= 0 && exa <= 0) return null
        fun usd(v: Double) = if (v > 0 && v < 0.001) "<\$0.001" else "\$" + String.format(Locale.ROOT, "%.3f", v)
        return listOfNotNull(usd(gemini).let { "Gemini $it" }, exa.takeIf { it > 0 }?.let { "Exa ${usd(it)}" }).joinToString(" · ")
    }
}
