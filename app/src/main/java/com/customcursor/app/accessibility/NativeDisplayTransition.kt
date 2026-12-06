package com.customcursor.app.accessibility

/** Immediate first crossing; only reversals within 40ms wait for the dwell to expire. */
internal class NativeDisplayTransition(private val dwellMs: Long = 40) {
    private var current: Int? = null
    private var changedAt = Long.MIN_VALUE
    var pending = false
        private set

    fun observe(displayId: Int?, nowMs: Long): Int? {
        pending = false
        if (displayId == null || displayId == current) return null
        if (current != null && nowMs - changedAt < dwellMs) {
            pending = true
            return null
        }
        current = displayId
        changedAt = nowMs
        return displayId
    }
}
