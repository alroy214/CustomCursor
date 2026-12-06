package com.customcursor.app.accessibility

import android.os.Build
import android.view.InputDevice
import android.view.MotionEvent

internal object CursorDiagnostics {
    const val ACTION_BEGIN = "com.customcursor.app.BEGIN_MOUSE_CHECK"
    const val ACTION_END = "com.customcursor.app.END_MOUSE_CHECK"
    const val ACTION_TEST_OVERLAY = "com.customcursor.app.TEST_CURSOR_OVERLAY"
    const val ACTION_ARM_LIFECYCLE = "com.customcursor.app.ARM_LIFECYCLE"
    const val ACTION_STOP_LIFECYCLE = "com.customcursor.app.STOP_LIFECYCLE"
    @Volatile var connected = false
    @Volatile var requestedSources = 0
    @Volatile var sourcesBeforeCheck = -1
    @Volatile var appliedMask = 0
    @Volatile var acceptedMoves = 0L
    @Volatile var drawnMoves = 0L
    @Volatile var receivedEvents = 0
    @Volatile var lastAccessibilityEvent = "none"

    fun eventSummary(event: MotionEvent): String =
        "source=0x${event.source.toString(16)} flags=0x${event.flags.toString(16)} action=${event.actionMasked} device=${event.deviceId} name=${event.device?.name} x=${event.rawX} y=${event.rawY} tool=${event.getToolType(0)}"

    fun record(event: MotionEvent) { receivedEvents++; lastAccessibilityEvent = eventSummary(event) }

    fun report(foregroundEvents: Int, lastForegroundEvent: String, overlayVisible: String): String = buildString {
        appendLine("CustomCursor diagnostics")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Android: ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT}; patch ${Build.VERSION.SECURITY_PATCH}")
        appendLine("Service connected: $connected")
        appendLine("Status: ${CursorRuntime.status.value}")
        appendLine("Requested mouse sources: 0x${requestedSources.toString(16)}")
        appendLine("System sources before check: 0x${sourcesBeforeCheck.toString(16)}")
        appendLine("Applied mask: $appliedMask; accepted distinct moves: $acceptedMoves; drawn moves: $drawnMoves")
        appendLine("Accessibility motion events: $receivedEvents")
        appendLine("Last accessibility event: $lastAccessibilityEvent")
        appendLine("Foreground input events: $foregroundEvents")
        appendLine("Last foreground event: $lastForegroundEvent")
        appendLine("Test overlay visible: $overlayVisible")
        appendLine("Input devices:")
        InputDevice.getDeviceIds().forEach { id ->
            InputDevice.getDevice(id)?.let {
                val external = if (Build.VERSION.SDK_INT >= 29) it.isExternal.toString() else "unknown"
                appendLine("  ${it.name}; sources=0x${it.sources.toString(16)}; external=$external; virtual=${it.isVirtual}; vendor=${it.vendorId}; product=${it.productId}")
            }
        }
    }
}
