package com.minigames.core.input

/** GL-independent state for one active pointer and its optional radial drag. */
class GridHunterPointerState {
    companion object {
        /**
         * Circular hit test in UI coordinates (origin at bottom-left).
         * A slightly enlarged radius can be supplied for touch accessibility.
         */
        fun isInsideRadialArea(
            x: Float,
            y: Float,
            centerX: Float,
            centerY: Float,
            hitRadius: Float,
        ): Boolean {
            if (hitRadius <= 0f) return false
            val dx = x - centerX
            val dy = y - centerY
            return dx * dx + dy * dy <= hitRadius * hitRadius
        }
    }

    var activePointer: Int = NO_POINTER
        private set
    var radialPointer: Int = NO_POINTER
        private set
    var touchStartX: Float = 0f
        private set
    var touchStartY: Float = 0f
        private set
    var radialStartX: Float = 0f
        private set
    var radialStartY: Float = 0f
        private set
    var radialEndX: Float = 0f
        private set
    var radialEndY: Float = 0f
        private set

    fun down(pointer: Int, x: Float, screenY: Float, isRadial: Boolean, uiY: Float): Boolean {
        if (activePointer != NO_POINTER) return false
        activePointer = pointer
        touchStartX = x
        touchStartY = screenY
        if (isRadial) {
            radialPointer = pointer
            radialStartX = x
            radialStartY = uiY
            radialEndX = x
            radialEndY = uiY
        }
        return true
    }

    fun drag(pointer: Int, x: Float, uiY: Float) {
        if (pointer == activePointer && pointer == radialPointer) {
            radialEndX = x
            radialEndY = uiY
        }
    }

    fun finish(pointer: Int): Boolean {
        if (pointer != activePointer) return false
        reset()
        return true
    }

    fun cancel(pointer: Int): Boolean = finish(pointer)

    fun reset() {
        activePointer = NO_POINTER
        radialPointer = NO_POINTER
        touchStartX = 0f
        touchStartY = 0f
        radialStartX = 0f
        radialStartY = 0f
        radialEndX = 0f
        radialEndY = 0f
    }

    private companion object { const val NO_POINTER = -1 }
}
