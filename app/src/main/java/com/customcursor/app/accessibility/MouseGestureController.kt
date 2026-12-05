package com.customcursor.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs

/** Uses only the public accessibility gesture API. Original mouse events are consumed. */
internal class MouseGestureController(
    private val service: AccessibilityService,
    private val displayId: Int,
    private val displayContext: Context,
    private val onFailure: () -> Unit
) {
    private var stroke: GestureDescription.StrokeDescription? = null
    private var busy = false
    private var pressed = false
    private var release = false
    private var moved = false
    private var x = 0f
    private var y = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var secondary = false
    private var wheel = 0f
    private var horizontalWheel = 0f
    private var generation = 0
    val inProgress: Boolean get() = busy || pressed || secondary || release || stroke != null

    fun stop() {
        // Removing the mouse source rebuilds Android's input filter and cancels any
        // in-progress accessibility gesture. Do not start another stroke during that reset.
        generation++
        reset()
    }

    fun accept(event: MotionEvent) {
        x = event.rawX
        y = event.rawY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                secondary = event.buttonState and MotionEvent.BUTTON_SECONDARY != 0
                if (!secondary) { pressed = true; moved = true; pump() }
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressed) { moved = true; pump() }
            }
            MotionEvent.ACTION_UP -> {
                if (secondary) {
                    secondary = false
                    if (!busy) singleGesture(Path().apply { moveTo(x, y) }, ViewConfiguration.getLongPressTimeout().toLong() + 80)
                } else if (pressed) {
                    pressed = false
                    release = true
                    pump()
                }
            }
            MotionEvent.ACTION_SCROLL -> {
                wheel += event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                horizontalWheel += event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                pump()
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = false
                release = stroke != null
                pump()
            }
        }
    }

    private fun pump() {
        if (busy) return
        if (stroke != null || pressed || release) {
            if (!moved && !release && stroke != null) return
            val previous = stroke
            val ending = release
            val path = Path().apply {
                moveTo(if (previous == null) x else lastX, if (previous == null) y else lastY)
                if (previous != null && (x != lastX || y != lastY)) lineTo(x, y)
            }
            val next = previous?.continueStroke(path, 0, 16, !ending)
                ?: GestureDescription.StrokeDescription(path, 0, 16, !ending)
            lastX = x; lastY = y
            moved = false; release = false
            stroke = if (ending) null else next
            dispatch(next)
        } else if (abs(wheel) > 0.001f || abs(horizontalWheel) > 0.001f) {
            val metrics = displayContext.resources.displayMetrics
            val margin = 48 * metrics.density
            val delta = (wheel * 80 * metrics.density).coerceIn(-metrics.heightPixels / 3f, metrics.heightPixels / 3f)
            val deltaX = (-horizontalWheel * 80 * metrics.density).coerceIn(-metrics.widthPixels / 3f, metrics.widthPixels / 3f)
            wheel = 0f; horizontalWheel = 0f
            val startX = x.coerceIn(margin + abs(deltaX), metrics.widthPixels - margin - abs(deltaX))
            val startY = y.coerceIn(margin + abs(delta), metrics.heightPixels - margin - abs(delta))
            singleGesture(Path().apply { moveTo(startX, startY); lineTo(startX + deltaX, startY + delta) }, 120)
        }
    }

    private fun singleGesture(path: Path, duration: Long) =
        dispatch(GestureDescription.StrokeDescription(path, 0, duration))

    private fun dispatch(next: GestureDescription.StrokeDescription) {
        busy = true
        val epoch = generation
        val builder = GestureDescription.Builder().addStroke(next)
        if (Build.VERSION.SDK_INT >= 30) builder.setDisplayId(displayId)
        val accepted = service.dispatchGesture(
            builder.build(),
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (generation != epoch) return
                    busy = false; pump()
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (generation != epoch) return
                    reset(); onFailure()
                }
            }, null
        )
        if (!accepted) { reset(); onFailure() }
    }

    private fun reset() {
        stroke = null; busy = false; pressed = false; release = false; moved = false; secondary = false; wheel = 0f; horizontalWheel = 0f
    }
}
