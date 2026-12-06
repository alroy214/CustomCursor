package com.customcursor.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Build
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import com.customcursor.app.accessibility.CursorDiagnostics
import com.customcursor.app.accessibility.CursorRuntime
import com.customcursor.app.viewmodel.CursorViewModel
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.io.File

class MouseDiagnosticsActivity : ComponentActivity() {
    private var foregroundEvents = 0
    private var lastEvent = "none"
    private var overlayVisible = "not answered"
    private lateinit var movement: TextView
    private val viewModel: CursorViewModel by viewModels()
    private var lifecycleTest: Job? = null
    private var lifecycleStarted = false
    private val cycles = StringBuilder()
    private lateinit var lifecycleButton: Button
    private lateinit var lifecycleStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val density = resources.displayMetrics.density
        val padding = (16 * density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding + (32 * density).toInt(), padding, padding)
            setBackgroundColor(Color.WHITE)
        }
        fun label(value: String) = TextView(this).apply {
            text = value; textSize = 17f; setTextColor(Color.BLACK)
            setPadding(0, 8, 0, 8); column.addView(this)
        }
        label("USB mouse check")
        val nativePointer = com.customcursor.app.accessibility.SamsungNativeCursor.available
        label(if (nativePointer) "Move the mouse in the area below. The native cursor stays active and normal mouse input is preserved."
            else "Move the mouse in the area below. Custom cursor capture is temporarily paused during this check.")
        movement = label("Mouse movement: not received")
        val probe = object : View(this) {
            override fun onGenericMotionEvent(event: MotionEvent): Boolean { if (lifecycleTest?.isActive != true) record(event); return true }
            override fun onHoverEvent(event: MotionEvent): Boolean { if (lifecycleTest?.isActive != true) record(event); return true }
        }.apply { tag = "mouse-probe"; setBackgroundColor(Color.LTGRAY) }
        column.addView(probe, LinearLayout.LayoutParams(-1, (160 * density).toInt()))
        if (!nativePointer) {
        lifecycleStatus = label("Keep moving a physical mouse inside this window during the 10-cycle test (about 45 seconds). Touch remains available. Leaving this screen cancels and releases capture.")
        lifecycleButton = Button(this).apply {
            text = "Test Capture Lifecycle"
            tag = "test-lifecycle"
            setOnClickListener {
                if (lifecycleTest?.isActive == true) cancelLifecycleTest()
                else startLifecycleTest()
            }
        }
        column.addView(lifecycleButton)
        column.addView(Button(this).apply {
            text = "Show test cursor"; tag = "test-overlay"
            setOnClickListener { broadcast(CursorDiagnostics.ACTION_TEST_OVERLAY) }
        })
        label("Did the custom cursor appear for 3 seconds?")
        val answer = label("Not answered")
        val answers = LinearLayout(this)
        listOf("Yes", "No").forEach { value ->
            answers.addView(Button(this).apply {
                text = value
                setOnClickListener { overlayVisible = value; answer.text = "Test cursor visible: $value" }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        column.addView(answers)
        } else {
            overlayVisible = "Not applicable: native system pointer"
            label("This mode changes the system pointer directly. No mouse capture or overlay test is needed.")
        }
        column.addView(Button(this).apply {
            text = "Copy diagnostic report"
            setOnClickListener {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("CustomCursor mouse check", diagnosticReport()))
                Toast.makeText(this@MouseDiagnosticsActivity, "Report copied", Toast.LENGTH_SHORT).show()
            }
        })
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(column) })
    }

    private fun record(event: MotionEvent) {
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE)) return
        foregroundEvents++; lastEvent = CursorDiagnostics.eventSummary(event)
        movement.text = "Mouse movement: received ($foregroundEvents events)"
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        // Observe normal window delivery; do not consume touch or add an input overlay.
        if (lifecycleTest?.isActive == true) record(event)
        return super.dispatchGenericMotionEvent(event)
    }

    private suspend fun awaitStatus(description: String, ready: () -> Boolean) {
        withTimeout(5000) { while (!ready()) delay(50) }
        check(CursorDiagnostics.connected) { "Service disconnected during $description" }
    }

    private fun sourceSnapshot(): String {
        val manager = getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        val info = manager.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .firstOrNull { it.resolveInfo.serviceInfo.packageName == packageName }
        val reported = if (Build.VERSION.SDK_INT >= 34) info?.motionEventSources else null
        return "requested=${CursorDiagnostics.requestedSources} mask=${CursorDiagnostics.appliedMask} reported=$reported status=${CursorRuntime.status.value}"
    }

    private fun appendCycle(line: String) {
        cycles.appendLine(line)
        Log.i("CaptureLifecycle", line)
        File(filesDir, "capture-lifecycle-report.txt").writeText(diagnosticReport())
    }

    private fun startLifecycleTest() {
        if (Build.VERSION.SDK_INT < 34 || !CursorDiagnostics.connected) {
            lifecycleStatus.text = "Enable the accessibility service on Android 14 or newer first."
            return
        }
        cycles.clear()
        lifecycleStarted = true
        lifecycleButton.text = "Cancel and release mouse"
        lifecycleTest = lifecycleScope.launch {
            try {
                broadcast(CursorDiagnostics.ACTION_ARM_LIFECYCLE)
                var passed = 0
                withTimeout(65000) {
                    viewModel.stopCursor()
                    awaitStatus("initial release") { CursorDiagnostics.requestedSources == 0 && CursorRuntime.status.value.startsWith("Ready") }
                    for (cycle in 1..10) {
                        lifecycleStatus.text = "Cycle $cycle/10: capture. Keep moving the mouse."
                        viewModel.applyAndPersist()
                        awaitStatus("capture") { CursorRuntime.status.value.startsWith("Cursor ready") || CursorRuntime.status.value == "Cursor tracking" }
                        val before = CursorDiagnostics.receivedEvents
                        val drawsBefore = CursorDiagnostics.drawnMoves
                        val movesBefore = CursorDiagnostics.acceptedMoves
                        val nativeBeforeCapture = foregroundEvents
                        delay(2000)
                        val delivered = CursorDiagnostics.receivedEvents - before
                        val drawn = CursorDiagnostics.drawnMoves - drawsBefore
                        val moved = CursorDiagnostics.acceptedMoves - movesBefore
                        val nativeDuringCapture = foregroundEvents - nativeBeforeCapture
                        val captured = drawn >= 2 && moved >= 2 && nativeDuringCapture == 0 &&
                            CursorRuntime.status.value == "Cursor tracking"
                        appendCycle("Cycle $cycle CAPTURE ${if (captured) "PASS" else "NO INPUT / FAIL"}: events=$delivered drawn=$drawn moves=$moved native=$nativeDuringCapture ${sourceSnapshot()} last=${CursorDiagnostics.lastAccessibilityEvent}")
                        lifecycleStatus.text = "Cycle $cycle/10: release. Keep moving inside this window."
                        viewModel.stopCursor()
                        awaitStatus("release") { CursorDiagnostics.requestedSources == 0 && CursorRuntime.status.value.startsWith("Ready") }
                        val nativeBefore = foregroundEvents
                        val serviceBefore = CursorDiagnostics.receivedEvents
                        delay(2000)
                        val native = foregroundEvents - nativeBefore
                        val leaked = CursorDiagnostics.receivedEvents - serviceBefore
                        val released = native > 0 && leaked == 0
                        appendCycle("Cycle $cycle RELEASE ${if (released) "PASS" else "NO INPUT / FAIL"}: native=$native service=$leaked ${sourceSnapshot()} last=$lastEvent")
                        if (captured && released) passed++
                        else break
                    }
                }
                lifecycleStatus.text = "$passed/10 cycles passed. Releasing mouse. Copy diagnostic report to share results."
                appendCycle("RESULT: $passed/10 cycles passed; automatic release requested")
            } catch (cancelled: CancellationException) {
                lifecycleStatus.text = "Test cancelled or timed out. Releasing mouse."
                appendCycle("RESULT: cancelled or timed out; automatic release requested")
                throw cancelled
            } catch (error: Exception) {
                lifecycleStatus.text = "Test stopped: ${error.message}. Releasing mouse."
                appendCycle("RESULT: ${error.javaClass.simpleName}: ${error.message}; automatic release requested")
            } finally {
                broadcast(CursorDiagnostics.ACTION_STOP_LIFECYCLE)
                viewModel.stopCursor()
                withContext(NonCancellable) {
                    try {
                        awaitStatus("final release") { CursorDiagnostics.requestedSources == 0 && CursorRuntime.status.value.startsWith("Ready") }
                        appendCycle("FINAL RELEASE: confirmed; ${sourceSnapshot()}")
                        lifecycleStatus.append("\nCapture disabled.")
                    } catch (error: Exception) {
                        appendCycle("FINAL RELEASE: unconfirmed; ${sourceSnapshot()}")
                        lifecycleStatus.append("\nRelease unconfirmed. Disable CustomCursor in Accessibility settings.")
                    }
                }
                lifecycleButton.text = "Test Capture Lifecycle"
            }
        }
    }

    private fun cancelLifecycleTest() {
        lifecycleTest?.cancel()
        broadcast(CursorDiagnostics.ACTION_STOP_LIFECYCLE)
        viewModel.stopCursor()
    }

    internal fun diagnosticReport(): String = "Version: ${packageManager.getPackageInfo(packageName, 0).versionName}\n" +
        CursorDiagnostics.report(foregroundEvents, lastEvent, overlayVisible) + "\nCapture lifecycle results:\n" + cycles
    private fun broadcast(action: String) { sendBroadcast(Intent(action).setPackage(packageName)) }
    override fun onStart() { super.onStart(); broadcast(CursorDiagnostics.ACTION_BEGIN) }
    override fun onStop() {
        if (lifecycleStarted) cancelLifecycleTest()
        else broadcast(CursorDiagnostics.ACTION_END)
        super.onStop()
    }
}
