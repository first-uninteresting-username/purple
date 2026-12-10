package io.github.first_uninteresting_username.purple.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** One line of the debug panel (PLAN.md "Settings": live event log: tool calls, tokens, latency). */
data class DebugEntry(val atMs: Long, val kind: String, val text: String)

/** In-memory ring buffer; never persisted, never contains audio, keys or full transcripts. */
class DebugLog(private val max: Int = 300, private val now: () -> Long = System::currentTimeMillis) {
    private val _entries = MutableStateFlow<List<DebugEntry>>(emptyList())
    val entries: StateFlow<List<DebugEntry>> = _entries.asStateFlow()

    fun add(kind: String, text: String) = _entries.update { (it + DebugEntry(now(), kind, text.take(300))).takeLast(max) }

    fun clear() { _entries.value = emptyList() }
}
