package com.customcursor.app.accessibility
import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager
import java.util.ArrayDeque

internal object HandoffTrace {
    private val lines = ArrayDeque<String>()
    private val samples = mutableMapOf<String, Long>()
    @Synchronized fun log(message: String) {
        val line = "t=${SystemClock.uptimeMillis()} $message"
        if (lines.size >= 260) lines.removeFirst()
        lines.addLast(line)
        android.util.Log.i("CursorHandoff", line)
    }
    @Synchronized fun clear() { lines.clear(); samples.clear(); log("TRACE RESET") }
    @Synchronized fun sample(channel: String, event: MotionEvent, detail: String = "") {
        val now = SystemClock.uptimeMillis()
        val key = "$channel:${event.deviceId}:${event.source}:${event.actionMasked}:$detail"
        if (now - (samples[key] ?: -1000L) < 1000) return
        if (samples.size >= 128) samples.clear()
        samples[key] = now
        log("$channel ${CursorDiagnostics.eventSummary(event)} eventTime=${event.eventTime} $detail")
    }
    fun devices(context: Context, reason: String) {
        val manager = context.getSystemService(InputManager::class.java)
        val list = manager.inputDeviceIds.asSequence().mapNotNull { id -> manager.getInputDevice(id)?.let {
            val external = if (Build.VERSION.SDK_INT >= 29) it.isExternal.toString() else "unknown"
            "id=$id name=${it.name} sources=0x${it.sources.toString(16)} virtual=${it.isVirtual} external=$external"
        } }
        log("DEVICES $reason: ${list.joinToString(" | ")}")
    }
    fun state(context: Context): String {
        val reported = if (Build.VERSION.SDK_INT >= 34) runCatching {
            context.getSystemService(AccessibilityManager::class.java)
                .getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .firstOrNull { it.resolveInfo.serviceInfo.packageName == context.packageName }?.motionEventSources
        }.getOrNull() else null
        return "backend=${if (SamsungNativeCursor.available) "native" else "accessibility"} nativeActive=${SamsungNativeCursor.active} connected=${CursorDiagnostics.connected} requested=${CursorDiagnostics.requestedSources} mask=${CursorDiagnostics.appliedMask} reported=$reported raw=${CursorDiagnostics.receivedEvents} moves=${CursorDiagnostics.acceptedMoves} draws=${CursorDiagnostics.drawnMoves} status=${CursorRuntime.status.value}"
    }
    @Synchronized fun report(context: Context): String = buildString {
        appendLine("CustomCursor ${context.packageManager.getPackageInfo(context.packageName, 0).versionName} handoff trace")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL} Android ${Build.VERSION.RELEASE} API ${Build.VERSION.SDK_INT}")
        appendLine("Current: ${state(context)}")
        lines.forEach { appendLine(it) }
    }
}
