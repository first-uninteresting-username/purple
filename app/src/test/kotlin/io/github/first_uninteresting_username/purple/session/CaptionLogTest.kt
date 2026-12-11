package io.github.first_uninteresting_username.purple.session

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.live.session.HistoryTurn
import io.github.first_uninteresting_username.purple.feature.sheet.Speaker
import org.junit.Test

class CaptionLogTest {
    @Test fun `chunks from one speaker join into one line`() {
        val log = CaptionLog()
        log.append(Speaker.Model, "Hello")
        log.append(Speaker.Model, " there.")
        assertThat(log.lines.map { it.text }).containsExactly("Hello there.")
    }

    @Test fun `a speaker change starts a new line`() {
        val log = CaptionLog()
        log.append(Speaker.User, "What's up")
        log.append(Speaker.Model, "Not much")
        log.append(Speaker.User, " and you?")
        assertThat(log.lines.map { it.speaker }).containsExactly(Speaker.User, Speaker.Model, Speaker.User).inOrder()
        assertThat(log.lines.last().text).isEqualTo("and you?")
    }

    @Test fun `end of turn closes the line`() {
        val log = CaptionLog()
        log.append(Speaker.Model, "One.")
        log.endTurn()
        log.append(Speaker.Model, "Two.")
        assertThat(log.lines.map { it.text }).containsExactly("One.", "Two.").inOrder()
    }

    @Test fun `ids are unique and stable`() {
        val log = CaptionLog()
        log.append(Speaker.User, "a")
        val id = log.lines.single().id
        log.append(Speaker.User, "b")
        assertThat(log.lines.single().id).isEqualTo(id)
        log.append(Speaker.Model, "c")
        assertThat(log.lines.map { it.id }.toSet()).hasSize(2)
    }

    @Test fun `blank chunks are ignored`() {
        val log = CaptionLog()
        log.append(Speaker.User, "  ")
        assertThat(log.lines).isEmpty()
    }

    @Test fun `keeps only the newest lines`() {
        val log = CaptionLog(max = 2)
        log.append(Speaker.User, "1"); log.endTurn()
        log.append(Speaker.User, "2"); log.endTurn()
        log.append(Speaker.User, "3")
        assertThat(log.lines.map { it.text }).containsExactly("2", "3").inOrder()
    }

    @Test fun `earlier turns of a continued conversation show and seed, but aren't recorded again`() {
        val done = mutableListOf<String>()
        val log = CaptionLog(prior = listOf(HistoryTurn(true, "Old question"), HistoryTurn(false, "Old answer")), onLineDone = { _, t -> done += t })
        assertThat(log.lines.map { it.text }).containsExactly("Old question", "Old answer").inOrder()
        log.append(Speaker.User, "New question")
        log.finish()
        assertThat(done).containsExactly("New question")
        assertThat(log.history().map { it.text }).containsExactly("Old question", "Old answer", "New question").inOrder()
    }

    @Test fun `history is cut to the newest turns that fit the seed budget`() {
        val log = CaptionLog(prior = (1..10).map { HistoryTurn(it % 2 == 1, "turn $it " + "x".repeat(90)) }, maxSeedChars = 350)
        assertThat(log.history().map { it.text.split(' ').take(2).joinToString(" ") })
            .containsExactly("turn 8", "turn 9", "turn 10").inOrder()
    }

    @Test fun `a formatted card is its own finished line between spoken lines`() {
        val done = mutableListOf<String>()
        val log = CaptionLog(onLineDone = { s, t -> done += "$s:$t" })
        log.append(Speaker.Model, "Here are the steps.")
        log.addFormatted("1. Preheat\n2. Bake")
        log.append(Speaker.Model, "Anything else?")
        assertThat(log.lines.map { it.text to it.formatted }).containsExactly(
            "Here are the steps." to false, "1. Preheat\n2. Bake" to true, "Anything else?" to false,
        ).inOrder()
        assertThat(done).containsExactly("Model:Here are the steps.", "Model:1. Preheat\n2. Bake").inOrder()
        assertThat(log.history().map { it.text }).contains("1. Preheat\n2. Bake")
    }

    @Test fun `history keeps the whole transcript as turns`() {
        val log = CaptionLog(max = 1)
        log.append(Speaker.User, "Hi")
        log.append(Speaker.Model, "Hello")
        assertThat(log.history()).containsExactly(HistoryTurn(true, "Hi"), HistoryTurn(false, "Hello")).inOrder()
    }
}
