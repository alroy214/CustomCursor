package com.customcursor.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.ViewModelProvider
import com.customcursor.app.accessibility.CursorRuntime
import com.customcursor.app.viewmodel.CursorViewModel
import com.customcursor.app.model.CursorShape
import com.customcursor.app.service.CursorOverlayService
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MouseTrackingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val context = instrumentation.targetContext
    private fun shell(command: String): String = automation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText().trim() }
    }
    private fun waitFor(message: String, check: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30000
        while (!check() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue(message + "; status=" + CursorRuntime.status.value, check())
    }
    private fun phase(value: String) { File(context.filesDir, "mouse-test-phase").writeText(value) }

    @Test
    fun realMouseDrawsCursorAndSupportsTouchEmulationWithoutShizuku() {
        org.junit.Assume.assumeTrue("Requires hardware mouse event driver", InstrumentationRegistry.getArguments().getString("hardwareMouse") == "true")
        val previous = shell("settings get secure enabled_accessibility_services")
        shell("settings delete secure enabled_accessibility_services")
        Thread.sleep(300)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        lateinit var probe: ProbeView
        try {
            scenario.onActivity { activity -> probe = ProbeView(activity); activity.setContentView(probe) }
            shell("settings put secure enabled_accessibility_services com.customcursor.app/com.customcursor.app.accessibility.CursorAccessibilityService")
            shell("settings put secure accessibility_enabled 1")
            waitFor("Service should connect") { CursorRuntime.status.value.startsWith("Ready") || CursorRuntime.status.value.startsWith("Cursor ready") }
            scenario.onActivity { activity ->
                ViewModelProvider(activity)[CursorViewModel::class.java].apply {
                    updateShape(CursorShape.CIRCLE)
                    updateFillColor(Color.MAGENTA)
                    updateSize(48f)
                    applyAndPersist()
                }
                activity.startForegroundService(android.content.Intent(activity, CursorOverlayService::class.java))
            }
            waitFor("Service should request mouse tracking") { CursorRuntime.status.value.startsWith("Cursor ready") }
            val accessibility = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
            val registered = accessibility.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .firstOrNull { it.resolveInfo.serviceInfo.packageName == context.packageName }
            assertNotNull("The running service must be discoverable through the accessibility API", registered)
            assertEquals(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_GENERIC, registered!!.feedbackType)
            assertEquals("Mouse capture must not enable touch exploration", 0, registered.flags and android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE)
            val pointerBeforeInjectedEvent = CursorRuntime.pointerPosition
            val oldHovers = probe.hovers
            val now = android.os.SystemClock.uptimeMillis()
            val injectedMouse = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, 500f, 800f, 0).apply {
                source = InputDevice.SOURCE_MOUSE
            }
            assertTrue("Injected mouse event should reach input dispatch", automation.injectInputEvent(injectedMouse, true))
            injectedMouse.recycle()
            waitFor("Injected mouse must reach the underlying view") { probe.hovers > oldHovers }
            assertEquals("Injected mouse bypasses the accessibility input filter", pointerBeforeInjectedEvent, CursorRuntime.pointerPosition)
            phase("MOVE")
            waitFor("Real mouse motion must reach the service") { CursorRuntime.status.value == "Cursor tracking" }
            Thread.sleep(300)
            val screen = automation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
            File(context.filesDir, "mouse-screen.png").outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val pixels = IntArray(screen.width * screen.height)
            screen.getPixels(pixels, 0, screen.width, 0, 0, screen.width, screen.height)
            assertTrue("The configured magenta cursor must be visible at " + CursorRuntime.pointerPosition, pixels.count { Color.red(it) > 230 && Color.blue(it) > 230 && Color.green(it) < 40 } > 150)
            screen.recycle()

            phase("CLICK")
            waitFor("Primary click must reach the underlying view") { probe.clicks >= 1 }
            assertEquals(InputDevice.SOURCE_TOUCHSCREEN, probe.lastSource)

            val dragsBefore = probe.moves
            val upsBefore = probe.ups
            phase("DRAG")
            waitFor("Dragging must be translated into a continuous touch stroke") { probe.moves > dragsBefore && probe.ups > upsBefore }

            val scrollUps = probe.ups
            phase("SCROLL")
            waitFor("Wheel must produce a swipe in the underlying view") { probe.ups > scrollUps }
            assertTrue("Wheel-down swipe should move upward", probe.endY < probe.startY)

            val horizontalWheelAvailable = InputDevice.getDeviceIds().asSequence().mapNotNull { InputDevice.getDevice(it) }
                .any { it.supportsSource(InputDevice.SOURCE_MOUSE) && it.getMotionRange(MotionEvent.AXIS_HSCROLL) != null }
            if (horizontalWheelAvailable) {
                val horizontalUps = probe.ups
                phase("HSCROLL")
                waitFor("Horizontal wheel must produce a horizontal swipe") { probe.ups > horizontalUps }
                assertTrue("Wheel-right swipe should move left", probe.endX < probe.startX)
            }

            phase("RIGHT")
            waitFor("Secondary click must produce a long press") { probe.longClicks >= 1 }

            val lastMoves = probe.moves
            val lastUps = probe.ups
            val lastCancels = probe.cancels
            phase("CANCEL_DRAG")
            waitFor("A drag must be active before stopping") { probe.moves > lastMoves }

            scenario.onActivity { ViewModelProvider(it)[CursorViewModel::class.java].stopCursor() }
            waitFor("Stopping must restore ordinary mouse input") { CursorRuntime.status.value.startsWith("Ready") }
            waitFor("Stopping during a drag must release the simulated finger") { probe.ups > lastUps || probe.cancels > lastCancels }
            val oldClicks = probe.clicks
            phase("STOP")
            waitFor("Mouse must still work after the cursor is stopped") { probe.clicks > oldClicks }
            assertEquals(InputDevice.SOURCE_MOUSE, probe.lastSource)
            phase("DONE")
        } finally {
            phase("FINISHED")
            scenario.onActivity { ViewModelProvider(it)[CursorViewModel::class.java].stopCursor() }
            if (previous == "null" || previous.isEmpty()) shell("settings delete secure enabled_accessibility_services")
            else shell("settings put secure enabled_accessibility_services $previous")
            scenario.close()
        }
    }

    private class ProbeView(context: Context) : View(context) {
        @Volatile var clicks = 0
        @Volatile var hovers = 0
        @Volatile var longClicks = 0
        @Volatile var moves = 0
        @Volatile var ups = 0
        @Volatile var cancels = 0
        @Volatile var lastSource = 0
        @Volatile var startY = 0f
        @Volatile var endY = 0f
        @Volatile var startX = 0f
        @Volatile var endX = 0f
        init {
            setBackgroundColor(Color.WHITE)
            setOnClickListener { clicks++ }
            setOnLongClickListener { longClicks++; true }
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            lastSource = event.source
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startY = event.y; startX = event.x }
                MotionEvent.ACTION_MOVE -> moves++
                MotionEvent.ACTION_UP -> { endY = event.y; endX = event.x; ups++ }
                MotionEvent.ACTION_CANCEL -> cancels++
            }
            super.onTouchEvent(event)
            return true
        }
        override fun onHoverEvent(event: MotionEvent): Boolean {
            hovers++
            return true
        }
    }
}
