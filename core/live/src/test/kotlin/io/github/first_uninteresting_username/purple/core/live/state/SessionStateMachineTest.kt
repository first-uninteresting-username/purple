package io.github.first_uninteresting_username.purple.core.live.state

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SessionStateMachineTest {

    @Test fun `dispatch returns effects and publishes state`() = runTest {
        val m = SessionStateMachine()
        m.state.test {
            assertThat(awaitItem().phase).isEqualTo(Phase.Idle)
            assertThat(m.dispatch(SessionEvent.Start)).isEmpty()
            assertThat(awaitItem().phase).isEqualTo(Phase.Connecting)
            assertThat(m.dispatch(SessionEvent.SetupComplete)).containsExactly(SessionEffect.Earcon(EarconKind.ListenStart))
            assertThat(awaitItem().phase).isEqualTo(Phase.Listening)
        }
    }

    @Test fun `concurrent tool events are all applied`() {
        val m = SessionStateMachine()
        m.dispatch(SessionEvent.Start)
        m.dispatch(SessionEvent.SetupComplete)
        val pool = Executors.newFixedThreadPool(8)
        repeat(500) { i -> pool.execute { m.dispatch(SessionEvent.ToolStarted("c$i", ToolActivity.General)) } }
        pool.shutdown()
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue()
        assertThat(m.state.value.toolsRunning).isEqualTo(500)
    }
}
