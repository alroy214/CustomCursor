package com.customcursor.app

import android.app.UiAutomation
import android.content.Intent
import android.widget.Button
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.customcursor.app.accessibility.CursorDiagnostics
import com.customcursor.app.accessibility.CursorRuntime
import com.customcursor.app.viewmodel.CursorViewModel
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Exercise the actual tablet button with the same VirtioMouse host driver. */
class TabletLifecycleControlTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private fun shell(command: String) = automation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText().trim() }
    }
    private fun waitFor(message: String, timeout: Long = 10000, ready: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeout
        while (!ready() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue("$message: ${CursorRuntime.status.value}", ready())
    }
    @Test fun watchdogReleasesWithoutActivityCleanup() {
        val previous = shell("settings get secure enabled_accessibility_services")
        val enabled = shell("settings get secure accessibility_enabled")
        shell("settings put secure enabled_accessibility_services com.customcursor.app/com.customcursor.app.accessibility.CursorAccessibilityService")
        shell("settings put secure accessibility_enabled 1")
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            waitFor("Service connected") { CursorDiagnostics.connected }
            File(context.filesDir, "mouse-test-phase").writeText("TABLET_RUN")
            context.sendBroadcast(Intent(CursorDiagnostics.ACTION_ARM_LIFECYCLE).setPackage(context.packageName))
            scenario.onActivity { ViewModelProvider(it)[CursorViewModel::class.java].applyAndPersist() }
            waitFor("Watchdog test captures hardware input") { CursorRuntime.status.value == "Cursor tracking" }
            waitFor("Service watchdog releases without activity cleanup", 80000) {
                CursorDiagnostics.requestedSources == 0 && CursorRuntime.status.value.startsWith("Ready")
            }
            val before = CursorDiagnostics.receivedEvents
            Thread.sleep(1000)
            assertEquals("Service stays released while hardware mouse keeps moving", before, CursorDiagnostics.receivedEvents)
            android.util.Log.i("CaptureLifecycle", "WATCHDOG PASS: released without activity cleanup; service events=$before")
        } finally {
            context.sendBroadcast(Intent(CursorDiagnostics.ACTION_STOP_LIFECYCLE).setPackage(context.packageName))
            scenario.close()
            shell(if (previous == "null") "settings delete secure enabled_accessibility_services" else "settings put secure enabled_accessibility_services $previous")
            shell(if (enabled == "null") "settings delete secure accessibility_enabled" else "settings put secure accessibility_enabled $enabled")
            File(context.filesDir, "mouse-test-phase").writeText("FINISHED")
        }
    }
    @Test fun buttonCompletesAndReleasesOnCancelAndLeave() {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("hardwareMouse"))
        val previous = shell("settings get secure enabled_accessibility_services")
        val enabled = shell("settings get secure accessibility_enabled")
        shell("settings put secure enabled_accessibility_services com.customcursor.app/com.customcursor.app.accessibility.CursorAccessibilityService")
        shell("settings put secure accessibility_enabled 1")
        val scenario = ActivityScenario.launch(MouseDiagnosticsActivity::class.java)
        try {
            waitFor("Service connected") { CursorDiagnostics.connected }
            File(context.filesDir, "mouse-test-phase").writeText("TABLET_RUN")
            scenario.onActivity { it.findViewById<android.view.View>(android.R.id.content).findViewWithTag<Button>("test-lifecycle").performClick() }
            val reportFile = File(context.filesDir, "capture-lifecycle-report.txt")
            waitFor("All ten tablet cycles complete", 65000) {
                reportFile.exists() && reportFile.readText().contains("RESULT: 10/10 cycles passed") && reportFile.readText().contains("FINAL RELEASE: confirmed")
            }
            assertEquals(0, CursorDiagnostics.requestedSources)
            File(context.filesDir, "tablet-complete-report.txt").writeText(reportFile.readText())
            // Cancel while capture is active, then wait beyond any queued rearm.
            scenario.onActivity { it.findViewById<android.view.View>(android.R.id.content).findViewWithTag<Button>("test-lifecycle").performClick() }
            waitFor("Capture started for cancel") { CursorDiagnostics.requestedSources != 0 && CursorRuntime.status.value == "Cursor tracking" }
            scenario.onActivity { it.findViewById<android.view.View>(android.R.id.content).findViewWithTag<Button>("test-lifecycle").performClick() }
            waitFor("Cancel released") { reportFile.readText().contains("RESULT: cancelled") && reportFile.readText().contains("FINAL RELEASE: confirmed") }
            Thread.sleep(1000)
            assertEquals(0, CursorDiagnostics.requestedSources)
            scenario.onActivity { it.findViewById<android.view.View>(android.R.id.content).findViewWithTag<Button>("test-lifecycle").performClick() }
            waitFor("Capture started for leave") { CursorRuntime.status.value == "Cursor tracking" }
            scenario.moveToState(Lifecycle.State.CREATED)
            waitFor("Leaving released") { CursorDiagnostics.requestedSources == 0 && CursorRuntime.status.value.startsWith("Ready") }
            Thread.sleep(1000)
            assertEquals(0, CursorDiagnostics.requestedSources)
        } finally {
            context.sendBroadcast(Intent(CursorDiagnostics.ACTION_STOP_LIFECYCLE).setPackage(context.packageName))
            scenario.close()
            shell(if (previous == "null") "settings delete secure enabled_accessibility_services" else "settings put secure enabled_accessibility_services $previous")
            shell(if (enabled == "null") "settings delete secure accessibility_enabled" else "settings put secure accessibility_enabled $enabled")
            File(context.filesDir, "mouse-test-phase").writeText("FINISHED")
        }
    }
}
