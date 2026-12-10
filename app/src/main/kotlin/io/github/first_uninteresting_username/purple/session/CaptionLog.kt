package io.github.first_uninteresting_username.purple.session

import io.github.first_uninteresting_username.purple.core.live.session.HistoryTurn
import io.github.first_uninteresting_username.purple.feature.sheet.CaptionLine
import io.github.first_uninteresting_username.purple.feature.sheet.Speaker

/**
 * Turns streaming input/output transcription chunks into caption lines: consecutive chunks from
 * one speaker join until the speaker changes or the turn ends. Keeps the newest [max] lines for
 * the sheet and the whole transcript for reseeding ("think harder") and history.
 */
class CaptionLog(
    private val max: Int = 50,
    /** A line is finished (speaker changed, turn ended or [finish]): history writes it. */
    private val onLineDone: (Speaker, String) -> Unit = { _, _ -> },
) {
    private data class Entry(val id: Long, val speaker: Speaker, val text: StringBuilder, var open: Boolean)

    private val entries = mutableListOf<Entry>()
    private var nextId = 1L

    val lines: List<CaptionLine>
        get() = entries.takeLast(max).map { CaptionLine(it.id, it.speaker, it.text.toString().trim()) }

    fun append(speaker: Speaker, chunk: String) {
        if (chunk.isBlank() && entries.lastOrNull()?.let { it.open && it.speaker == speaker } != true) return
        val last = entries.lastOrNull()
        if (last != null && last.open && last.speaker == speaker) {
            last.text.append(chunk)
        } else {
            last?.let(::close)
            entries += Entry(nextId++, speaker, StringBuilder(chunk), open = true)
        }
    }

    fun endTurn() {
        entries.lastOrNull()?.let(::close)
    }

    /** Session over: the open line (if any) is done. */
    fun finish() = endTurn()

    private fun close(e: Entry) {
        if (!e.open) return
        e.open = false
        e.text.toString().trim().takeIf { it.isNotEmpty() }?.let { onLineDone(e.speaker, it) }
    }

    fun history(): List<HistoryTurn> =
        entries.map { HistoryTurn(fromUser = it.speaker == Speaker.User, text = it.text.toString().trim()) }.filter { it.text.isNotEmpty() }
}
