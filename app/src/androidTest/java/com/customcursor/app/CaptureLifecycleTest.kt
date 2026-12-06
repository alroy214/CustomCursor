package com.customcursor.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.customcursor.app.accessibility.CursorDiagnostics
import com.customcursor.app.accessibility.CursorRuntime
import com.customcursor.app.model.CursorShape
import com.customcursor.app.viewmodel.CursorViewModel
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Exercise the real application enable/disable path with emulator hardware mouse input. */
class CaptureLifecycleTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private fun shell(command: String): String = automation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText().trim() }
    }
    private fun phase(value: String) {
        val tmp = File(context.filesDir, "mouse-test-phase.tmp")
        tmp.writeText(value)
        check(tmp.renameTo(File(context.filesDir, "mouse-test-phase")))
    }
    private fun waitFor(message: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20000
        while (!check() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue("$message; " + snapshot(), check())
    }
    private fun snapshot(): String {
        val info = context.getSystemService(AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .firstOrNull { it.resolveInfo.serviceInfo.packageName == context.packageName }
        return "status=${CursorRuntime.status.value}, connected=${CursorDiagnostics.connected}, " +
            "requested=${CursorDiagnostics.requestedSources}, reported=${info?.motionEventSources}, " +
            "events=${CursorDiagnostics.receivedEvents}, last=${CursorDiagnostics.lastAccessibilityEvent}, " +
            "pointer=${CursorRuntime.pointerPosition}, api=${Build.VERSION.SDK_INT}"
    }
    private fun assertOverlayVisible() {
        // Input delivery and SurfaceFlinger presentation are asynchronous. Keep the
        // visibility assertion, but allow a bounded render interval below the 3s idle hide.
        val deadline = android.os.SystemClock.uptimeMillis() + 2000
        while (true) {
            val original = automation.takeScreenshot()
            val screenshot = original.copy(Bitmap.Config.ARGB_8888, false)
            original.recycle()
            try {
                val pixels = IntArray(screenshot.width * screenshot.height)
                screenshot.getPixels(pixels, 0, screenshot.width, 0, 0, screenshot.width, screenshot.height)
                if (pixels.count { Color.red(it) > 230 && Color.blue(it) > 230 && Color.green(it) < 40 } > 150) return
                if (android.os.SystemClock.uptimeMillis() >= deadline) {
                    File(context.filesDir, "overlay-failure.png").outputStream().use {
                        screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                    fail("Magenta cursor not visible within 2s; " + snapshot())
                }
            } finally { screenshot.recycle() }
            Thread.sleep(100)
        }
    }
    @Test fun capturesAndReleasesHardwareMouseTenTimes() {
        assertTrue("Requires API 34 or newer", Build.VERSION.SDK_INT >= 34)
        assertEquals("Requires emulator hardware driver", "true", InstrumentationRegistry.getArguments().getString("hardwareMouse"))
        val previous = shell("settings get secure enabled_accessibility_services")
        val previousEnabled = shell("settings get secure accessibility_enabled")
        shell("settings delete secure enabled_accessibility_services")
        Thread.sleep(300)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        lateinit var probe: NativeProbe
        try {
            scenario.onActivity { activity ->
                probe = NativeProbe(activity)
                activity.setContentView(probe)
                ViewModelProvider(activity)[CursorViewModel::class.java].stopCursor()
            }
            shell("settings put secure enabled_accessibility_services com.customcursor.app/com.customcursor.app.accessibility.CursorAccessibilityService")
            shell("settings put secure accessibility_enabled 1")
            waitFor("Service connected and disabled") { CursorDiagnostics.connected && CursorRuntime.status.value.startsWith("Ready") }
            val nativeBeforeCheck = probe.hovers
            phase("NATIVE_PRECHECK")
            waitFor("Preflight: hardware mouse reaches the ordinary window before capture") { probe.hovers > nativeBeforeCheck }
            Log.i("CaptureLifecycle", "NATIVE PRECHECK passed: native=${probe.hovers} lastNative=${probe.last}; " + snapshot())
            for (cycle in 1..10) {
                val beforeCapture = CursorDiagnostics.receivedEvents
                scenario.onActivity {
                    ViewModelProvider(it)[CursorViewModel::class.java].apply {
                        updateShape(CursorShape.CIRCLE)
                        updateFillColor(Color.MAGENTA)
                        updateOpacity(1f)
                        updateSize(48f)
                        applyAndPersist()
                    }
                }
                waitFor("Cycle $cycle: capture registered") { CursorRuntime.status.value.startsWith("Cursor ready") }
                Log.i("CaptureLifecycle", "Cycle $cycle before mouse: " + snapshot())
                phase("CAPTURE_$cycle")
                waitFor("Cycle $cycle: physical mouse events reach service") {
                    CursorDiagnostics.receivedEvents > beforeCapture && CursorRuntime.status.value == "Cursor tracking"
                }
                Thread.sleep(250)
                assertOverlayVisible()
                assertTrue("Expected VirtioMouse hardware device: " + snapshot(), CursorDiagnostics.lastAccessibilityEvent.contains("name=QEMU Virtio Mouse"))
                Log.i("CaptureLifecycle", "Cycle $cycle CAPTURE passed: " + snapshot())
                scenario.onActivity { ViewModelProvider(it)[CursorViewModel::class.java].stopCursor() }
                waitFor("Cycle $cycle: source released") { CursorRuntime.status.value.startsWith("Ready") && CursorDiagnostics.requestedSources == 0 }
                val nativeBefore = probe.hovers
                val serviceBefore = CursorDiagnostics.receivedEvents
                if (cycle == 5) {
                    // Reproduce the API 37 Play Store regression: an old Apply
                    // broadcast reaches the service after Stop was committed.
                    context.sendBroadcast(android.content.Intent("com.customcursor.app.ACTION_UPDATE_CONFIG")
                        .setPackage(context.packageName))
                    instrumentation.waitForIdleSync()
                    Log.i("CaptureLifecycle", "Cycle 5 injected obsolete Apply broadcast after release")
                }
                phase("RELEASE_$cycle")
                waitFor("Cycle $cycle: native mouse movement restored") { probe.hovers > nativeBefore }
                Thread.sleep(600)
                assertEquals("Cycle $cycle: stopped service should receive no mouse events", serviceBefore, CursorDiagnostics.receivedEvents)
                assertEquals("Cycle $cycle: delayed Apply must not rearm after Stop", 0, CursorDiagnostics.requestedSources)
                assertTrue("Cycle $cycle: still released; " + snapshot(), CursorRuntime.status.value.startsWith("Ready"))
                assertTrue("Cycle $cycle: mouse mask remains released", CursorDiagnostics.appliedMask != InputDevice.SOURCE_MOUSE)
                Log.i("CaptureLifecycle", "Cycle $cycle RELEASE passed: native=${probe.hovers} lastNative=${probe.last}; " + snapshot())
            }
            // The actual Samsung filter replacement cannot be reproduced by AOSP.
            // Exercise the application's response to its private native-window evidence:
            // capture previously worked, then fresh native events bypass it.
            val beforeBypassCapture = CursorDiagnostics.receivedEvents
            scenario.onActivity { ViewModelProvider(it)[CursorViewModel::class.java].applyAndPersist() }
            waitFor("Bypass check: capture registered") { CursorRuntime.status.value.startsWith("Cursor ready") }
            phase("CAPTURE_BYPASS")
            waitFor("Bypass check: capture first worked") {
                CursorDiagnostics.receivedEvents > beforeBypassCapture && CursorRuntime.status.value == "Cursor tracking"
            }
            Thread.sleep(1200)
            fun signalNative(eventTime: Long) {
                context.sendBroadcast(android.content.Intent("com.customcursor.app.NATIVE_MOUSE_BYPASS")
                    .putExtra("eventTime", eventTime).setPackage(context.packageName))
                instrumentation.waitForIdleSync()
            }
            signalNative(1L)
            assertEquals("Queued old events must not release capture", InputDevice.SOURCE_MOUSE, CursorDiagnostics.appliedMask)
            signalNative(android.os.SystemClock.uptimeMillis())
            assertEquals("One native sample must not release capture", InputDevice.SOURCE_MOUSE, CursorDiagnostics.appliedMask)
            Thread.sleep(550)
            signalNative(android.os.SystemClock.uptimeMillis())
            waitFor("Confirmed bypass releases capture without another mask reset") {
                CursorDiagnostics.appliedMask == 0 && CursorRuntime.status.value == "Mouse capture unavailable - normal pointer restored"
            }
            assertNull("A failed capture must not retain a stale pointer", CursorRuntime.pointerPosition)
            val nativeBeforeBypassRelease = probe.hovers
            phase("RELEASE_BYPASS")
            waitFor("Native input restored after bypass handling") { probe.hovers > nativeBeforeBypassRelease }
            Log.i("CaptureLifecycle", "BYPASS fail-safe passed (simulated private signal, not Samsung filter replacement): " + snapshot())
            phase("DONE")
        } finally {
            phase("FINISHED")
            scenario.onActivity { ViewModelProvider(it)[CursorViewModel::class.java].stopCursor() }
            if (previous == "null" || previous.isEmpty()) shell("settings delete secure enabled_accessibility_services")
            else shell("settings put secure enabled_accessibility_services $previous")
            if (previousEnabled == "null" || previousEnabled.isEmpty()) shell("settings delete secure accessibility_enabled")
            else shell("settings put secure accessibility_enabled $previousEnabled")
            scenario.close()
        }
    }
    private class NativeProbe(context: Context) : View(context) {
        @Volatile var hovers = 0
        @Volatile var last = "none"
        init { setBackgroundColor(Color.WHITE) }
        override fun onHoverEvent(event: MotionEvent): Boolean {
            if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
                assertEquals("QEMU Virtio Mouse", event.device?.name)
                hovers++
                last = CursorDiagnostics.eventSummary(event)
            }
            return true
        }
    }
}
