package com.customcursor.app

import android.app.UiAutomation
import android.graphics.Bitmap
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.customcursor.app.accessibility.CursorRuntime
import org.junit.Assert.*
import org.junit.Test

class MouseDiagnosticsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private fun shell(command: String) = automation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText().trim() }
    }
    private fun waitFor(message: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15000
        while (!check() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue(message + ": " + CursorRuntime.status.value, check())
    }

    @Test
    fun reportsNativeInputAndTestsOverlaySeparately() {
        val previous = shell("settings get secure enabled_accessibility_services")
        shell("settings delete secure enabled_accessibility_services")
        Thread.sleep(200)
        val main = ActivityScenario.launch(MainActivity::class.java)
        var check: ActivityScenario<MouseDiagnosticsActivity>? = null
        try {
            shell("settings put secure enabled_accessibility_services com.customcursor.app/com.customcursor.app.accessibility.CursorAccessibilityService")
            shell("settings put secure accessibility_enabled 1")
            waitFor("Accessibility service should connect") { CursorRuntime.status.value.startsWith("Ready") || CursorRuntime.status.value.startsWith("Cursor ready") }
            check = ActivityScenario.launch(MouseDiagnosticsActivity::class.java)
            waitFor("Diagnostic screen must pause capture") { CursorRuntime.status.value.startsWith("Mouse check") }
            var x = 0f; var y = 0f
            check.onActivity { activity ->
                val probe = activity.findViewById<View>(android.R.id.content).findViewWithTag<View>("mouse-probe")
                val location = IntArray(2)
                probe.getLocationOnScreen(location)
                x = location[0] + probe.width / 2f; y = location[1] + probe.height / 2f
            }
            val now = android.os.SystemClock.uptimeMillis()
            val mouse = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, x, y, 0).apply { source = InputDevice.SOURCE_MOUSE }
            assertTrue(automation.injectInputEvent(mouse, true)); mouse.recycle()
            var report = ""
            waitFor("Diagnostic report must capture the actual input source") {
                check?.onActivity { report = it.diagnosticReport() }
                report.contains("Last foreground event: source=0x2002")
            }
            assertTrue(report.contains("Service connected: true"))
            assertTrue(report.contains("Input devices:"))

            val before = automation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
            check.onActivity { it.findViewById<View>(android.R.id.content).findViewWithTag<Button>("test-overlay").performClick() }
            Thread.sleep(250)
            val after = automation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
            var changed = 0
            for (py in after.height / 2 until after.height / 2 + 100) {
                for (px in after.width / 2 until after.width / 2 + 100) {
                    if (before.getPixel(px, py) != after.getPixel(px, py)) changed++
                }
            }
            before.recycle(); after.recycle()
            assertTrue("Test overlay should draw even without mouse motion", changed > 100)
            check.close(); check = null
            waitFor("Leaving diagnostics must restore service status") { !CursorRuntime.status.value.startsWith("Mouse check") }
        } finally {
            check?.close(); main.close()
            if (previous == "null" || previous.isEmpty()) shell("settings delete secure enabled_accessibility_services")
            else shell("settings put secure enabled_accessibility_services $previous")
        }
    }
}
