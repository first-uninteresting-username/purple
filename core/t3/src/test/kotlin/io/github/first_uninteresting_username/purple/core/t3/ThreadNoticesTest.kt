package io.github.first_uninteresting_username.purple.core.t3

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ThreadNoticesTest {
    private fun t(status: ThreadStatus, needsAnswer: Boolean = false) =
        T3Thread("t1", "p", "Fix it", status, needsAnswer, null, null, null, null, false)

    @Test fun `active to completed is finished`() {
        assertThat(ThreadNotices.between(t(ThreadStatus.Running), t(ThreadStatus.Completed))).isEqualTo(ThreadNotice.Finished(t(ThreadStatus.Completed)))
        assertThat(ThreadNotices.between(t(ThreadStatus.Waiting), t(ThreadStatus.Idle))).isInstanceOf(ThreadNotice.Finished::class.java)
    }

    @Test fun `active to failed or interrupted is stopped`() {
        listOf(ThreadStatus.Failed, ThreadStatus.Interrupted, ThreadStatus.Cancelled, ThreadStatus.RolledBack).forEach {
            assertThat(ThreadNotices.between(t(ThreadStatus.Running), t(it))).isInstanceOf(ThreadNotice.Stopped::class.java)
        }
    }

    @Test fun `a new blocking question needs an answer`() {
        assertThat(ThreadNotices.between(t(ThreadStatus.Running), t(ThreadStatus.Waiting, needsAnswer = true)))
            .isInstanceOf(ThreadNotice.NeedsAnswer::class.java)
        // Still waiting on the same question: no repeat.
        assertThat(ThreadNotices.between(t(ThreadStatus.Waiting, true), t(ThreadStatus.Waiting, true))).isNull()
    }

    @Test fun `no notice for progress, settled threads or first sight`() {
        assertThat(ThreadNotices.between(t(ThreadStatus.Starting), t(ThreadStatus.Running))).isNull()
        assertThat(ThreadNotices.between(t(ThreadStatus.Completed), t(ThreadStatus.Completed))).isNull()
        assertThat(ThreadNotices.between(null, t(ThreadStatus.Completed))).isNull()
    }

    @Test fun `waiting at the end of a normal turn is not a question`() {
        assertThat(ThreadNotices.between(t(ThreadStatus.Running), t(ThreadStatus.Waiting))).isNull()
    }
}
