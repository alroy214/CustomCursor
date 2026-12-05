package com.customcursor.app.accessibility

import android.hardware.input.InputManager
import android.os.Build
import android.os.Parcel
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent

/**
 * AOSP's raw MotionEvent display getter is not in SDK 35. Try the public verified
 * event first. Accessibility filter events may not have a dispatcher signature.
 * For those, read the public Parcelable representation only if its layout is
 * confirmed on this runtime using locally constructed events with explicit IDs.
 * No guessed display ID is returned on an unsupported format.
 */
internal class MotionDisplayResolver(private val inputManager: InputManager) {
    private val parcelSupported by lazy {
        if (Build.VERSION.SDK_INT < 34) false else runCatching {
            listOf(0, 23, 7919).all { expected ->
                val now = SystemClock.uptimeMillis()
                val props = arrayOf(MotionEvent.PointerProperties().apply {
                    id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE
                })
                val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 12f; y = 34f })
                val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE,
                    1, props, coords, 0, 0, 1f, 1f, 137, 0,
                    InputDevice.SOURCE_MOUSE, expected, 0, MotionEvent.CLASSIFICATION_NONE)
                    ?: return@all false
                try { parcelDisplay(event) == expected } finally { event.recycle() }
            }
        }.getOrDefault(false)
    }

    fun resolve(event: MotionEvent): Int? {
        if (Build.VERSION.SDK_INT < 30) return null
        val verified = runCatching { inputManager.verifyInputEvent(event)?.displayId }.getOrNull()
        if (verified != null && verified >= 0) return verified
        return if (parcelSupported) parcelDisplay(event)?.takeIf { it >= 0 } else null
    }

    private fun parcelDisplay(event: MotionEvent): Int? {
        val p = Parcel.obtain()
        return try {
            event.writeToParcel(p, 0)
            p.setDataPosition(0)
            // Java MotionEvent type token, then native AOSP parcel header.
            if (p.dataAvail() < 28) return null
            p.readInt()
            if (p.readInt() != event.pointerCount) return null
            if (p.readInt() != event.historySize + 1) return null
            p.readInt() // event ID
            if (p.readInt() != event.deviceId || p.readInt() != event.source) return null
            p.readInt()
        } catch (_: Exception) { null } finally { p.recycle() }
    }
}
