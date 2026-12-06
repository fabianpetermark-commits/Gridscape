package com.minigames.core.engine

import com.minigames.core.models.GamePhase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GameSessionTest {

    private data class TestState(
        override val phase: GamePhase = GamePhase.READY,
        override val elapsedPlayTimeMs: Long = 0L,
        val commands: List<String> = emptyList(),
    ) : GameState

    private class FakeTimeSource(var now: Long = 0L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    private class BlockingTimeSource(var now: Long) : TimeSource {
        @Volatile var blockNextRead = false
        val readEntered = java.util.concurrent.CountDownLatch(1)
        val releaseRead = java.util.concurrent.CountDownLatch(1)

        override fun nowMillis(): Long {
            val captured = now
            if (blockNextRead) {
                blockNextRead = false
                readEntered.countDown()
                check(releaseRead.await(2, java.util.concurrent.TimeUnit.SECONDS)) {
                    "Timed out waiting to release the clock read"
                }
            }
            return captured
        }
    }

    private class FakeEngine : GameEngine<TestState, String, Unit> {
        override fun createInitialState(config: Unit, seed: Long) = TestState()
        override fun start(state: TestState) = state.copy(phase = GamePhase.PLAYING)
        override fun pause(state: TestState) = state.copy(phase = GamePhase.PAUSED)
        override fun resume(state: TestState) = state.copy(phase = GamePhase.PLAYING)
        override fun onCommand(state: TestState, command: String) =
            state.copy(commands = state.commands + command)
        override fun onTick(state: TestState, deltaMillis: Long) =
            state.copy(elapsedPlayTimeMs = state.elapsedPlayTimeMs + deltaMillis)
    }

    private fun session(
        clock: TimeSource = FakeTimeSource(),
        maxDeltaMillis: Long = 100L,
    ) = GameSession(FakeEngine(), Unit, initialSeed = 1L, timeSource = clock, maxDeltaMillis = maxDeltaMillis)

    @Test
    fun `initial state is ready and start transitions only once`() {
        val session = session()
        assertEquals(GamePhase.READY, session.state.value.phase)
        session.start()
        val started = session.state.value
        assertEquals(GamePhase.PLAYING, started.phase)
        session.start()
        assertSame(started, session.state.value)
    }

    @Test
    fun `pause and resume are phase guarded and idempotent`() {
        val session = session()
        session.pause()
        assertEquals(GamePhase.READY, session.state.value.phase)
        session.start()
        session.pause()
        val paused = session.state.value
        assertEquals(GamePhase.PAUSED, paused.phase)
        session.pause()
        assertSame(paused, session.state.value)
        session.resume()
        val resumed = session.state.value
        assertEquals(GamePhase.PLAYING, resumed.phase)
        session.resume()
        assertSame(resumed, session.state.value)
    }

    @Test
    fun `first clock step establishes baseline and later step advances elapsed time`() {
        val clock = FakeTimeSource(1_000L)
        val session = session(clock)
        session.start()
        session.stepClock()
        assertEquals(0L, session.state.value.elapsedPlayTimeMs)
        clock.now += 35L
        session.stepClock()
        assertEquals(35L, session.state.value.elapsedPlayTimeMs)
    }

    @Test
    fun `clock delta is clamped to maximum`() {
        val clock = FakeTimeSource(10L)
        val session = session(clock, maxDeltaMillis = 100L)
        session.start()
        session.stepClock()
        clock.now += 500L
        session.stepClock()
        assertEquals(100L, session.state.value.elapsedPlayTimeMs)
    }

    @Test
    fun `commands are dispatched only while playing`() {
        val session = session()
        session.dispatchCommand("before")
        assertTrue(session.state.value.commands.isEmpty())
        session.start()
        session.dispatchCommand("during")
        assertEquals(listOf("during"), session.state.value.commands)
        session.pause()
        session.dispatchCommand("after")
        assertEquals(listOf("during"), session.state.value.commands)
    }

    @Test
    fun `reset creates fresh ready state and resets clock baseline`() {
        val clock = FakeTimeSource(100L)
        val session = session(clock)
        session.start()
        session.stepClock()
        clock.now = 150L
        session.stepClock()
        assertEquals(50L, session.state.value.elapsedPlayTimeMs)

        session.reset(Unit, seed = 2L)
        assertEquals(GamePhase.READY, session.state.value.phase)
        assertEquals(0L, session.state.value.elapsedPlayTimeMs)
        session.start()
        clock.now = 10_000L
        session.stepClock()
        assertEquals(0L, session.state.value.elapsedPlayTimeMs)
        clock.now += 20L
        session.stepClock()
        assertEquals(20L, session.state.value.elapsedPlayTimeMs)
    }

    @Test
    fun `host background pauses and foreground does not resume or inject a large delta`() {
        val clock = FakeTimeSource(1_000L)
        val session = session(clock)
        session.start()
        session.stepClock()
        clock.now += 30L
        session.stepClock()
        assertEquals(30L, session.state.value.elapsedPlayTimeMs)

        session.onHostBackgrounded()
        assertEquals(GamePhase.PAUSED, session.state.value.phase)
        clock.now += 60_000L
        session.onHostForegrounded()
        assertEquals(GamePhase.PAUSED, session.state.value.phase)
        session.stepClock()
        assertEquals(30L, session.state.value.elapsedPlayTimeMs)

        session.resume()
        session.stepClock()
        assertEquals(30L, session.state.value.elapsedPlayTimeMs)
        clock.now += 25L
        session.stepClock()
        assertEquals(55L, session.state.value.elapsedPlayTimeMs)
    }


    @Test
    fun `clock read racing with pause and resume cannot overwrite the resumed baseline`() {
        val clock = BlockingTimeSource(100L)
        val session = session(clock)
        session.start()
        session.stepClock()

        clock.now = 110L
        clock.blockNextRead = true
        val tickThread = Thread { session.stepClock() }
        tickThread.start()
        assertTrue(clock.readEntered.await(2, java.util.concurrent.TimeUnit.SECONDS))

        clock.now = 1_000L
        val lifecycleThread = Thread {
            session.pause()
            session.resume()
        }
        lifecycleThread.start()

        clock.releaseRead.countDown()
        tickThread.join(2_000L)
        lifecycleThread.join(2_000L)
        assertFalse(tickThread.isAlive, "Clock tick thread did not finish")
        assertFalse(lifecycleThread.isAlive, "Lifecycle thread did not finish")

        clock.now = 1_020L
        session.stepClock()
        assertEquals(30L, session.state.value.elapsedPlayTimeMs)
    }

    @Test
    fun `clock steps after pause resume and phase changes use a fresh baseline`() {
        val clock = FakeTimeSource(5L)
        val session = session(clock)
        session.start()
        session.stepClock()
        clock.now += 40L
        session.stepClock()
        assertEquals(40L, session.state.value.elapsedPlayTimeMs)

        session.pause()
        clock.now += 5_000L
        session.stepClock()
        session.resume()
        session.stepClock()
        assertEquals(40L, session.state.value.elapsedPlayTimeMs)
        clock.now += 15L
        session.stepClock()
        assertEquals(55L, session.state.value.elapsedPlayTimeMs)
    }
}
