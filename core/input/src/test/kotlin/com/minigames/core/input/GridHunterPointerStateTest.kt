package com.minigames.core.input

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class GridHunterPointerStateTest {
    @Test fun `second pointer cannot replace active pointer`() {
        val state = GridHunterPointerState()
        assertTrue(state.down(1, 10f, 20f, true, 80f))
        assertFalse(state.down(2, 30f, 40f, true, 60f))
        assertEquals(1, state.activePointer)
        assertEquals(1, state.radialPointer)
    }
    @Test fun `cancelling active pointer clears state`() {
        val state = GridHunterPointerState()
        state.down(1, 10f, 20f, true, 80f)
        assertTrue(state.cancel(1))
        assertEquals(-1, state.activePointer)
        assertEquals(-1, state.radialPointer)
    }
    @Test fun `cancelling unrelated pointer preserves active gesture`() {
        val state = GridHunterPointerState()
        state.down(1, 10f, 20f, true, 80f)
        assertFalse(state.cancel(2))
        assertEquals(1, state.activePointer)
        assertEquals(1, state.radialPointer)
    }
    @Test fun `reset clears radial and swipe coordinates`() {
        val state = GridHunterPointerState()
        state.down(1, 10f, 20f, true, 80f)
        state.drag(1, 50f, 90f)
        state.reset()
        assertEquals(-1, state.activePointer)
        assertEquals(-1, state.radialPointer)
        assertEquals(0f, state.touchStartX)
        assertEquals(0f, state.touchStartY)
        assertEquals(0f, state.radialStartX)
        assertEquals(0f, state.radialStartY)
        assertEquals(0f, state.radialEndX)
        assertEquals(0f, state.radialEndY)
    }
    @Test fun `finishing active pointer resets gesture state`() {
        val state = GridHunterPointerState()
        state.down(7, 12f, 24f, true, 76f)
        state.drag(7, 32f, 96f)
        assertTrue(state.finish(7))
        assertEquals(-1, state.activePointer)
        assertEquals(-1, state.radialPointer)
        assertEquals(0f, state.radialEndX)
        assertEquals(0f, state.radialEndY)
    }
    @Test
    fun `radial hit area is circular and accepts touch tolerance`() {
        assertTrue(GridHunterPointerState.isInsideRadialArea(
            x = 0f, y = 0f, centerX = 0f, centerY = 0f, hitRadius = 10f
        ))
        assertTrue(GridHunterPointerState.isInsideRadialArea(
            x = 12f, y = 0f, centerX = 0f, centerY = 0f, hitRadius = 12f
        ))
        assertFalse(GridHunterPointerState.isInsideRadialArea(
            x = 10f, y = 10f, centerX = 0f, centerY = 0f, hitRadius = 12f
        ))
        assertFalse(GridHunterPointerState.isInsideRadialArea(
            x = 1f, y = 1f, centerX = 0f, centerY = 0f, hitRadius = 0f
        ))
    }

}
