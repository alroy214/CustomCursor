package com.customcursor.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import com.customcursor.app.accessibility.CursorDiagnostics

class MouseDiagnosticsActivity : ComponentActivity() {
    private var foregroundEvents = 0
    private var lastEvent = "none"
    private var overlayVisible = "not answered"
    private lateinit var movement: TextView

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
        label("Move the mouse in the area below. Custom cursor capture is temporarily paused during this check.")
        movement = label("Mouse movement: not received")
        val probe = object : View(this) {
            override fun onGenericMotionEvent(event: MotionEvent): Boolean { record(event); return true }
            override fun onHoverEvent(event: MotionEvent): Boolean { record(event); return true }
            override fun onTouchEvent(event: MotionEvent): Boolean { record(event); return true }
        }.apply { tag = "mouse-probe"; setBackgroundColor(Color.LTGRAY) }
        column.addView(probe, LinearLayout.LayoutParams(-1, 0, 1f))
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
        column.addView(Button(this).apply {
            text = "Copy diagnostic report"
            setOnClickListener {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("CustomCursor mouse check", diagnosticReport()))
                Toast.makeText(this@MouseDiagnosticsActivity, "Report copied", Toast.LENGTH_SHORT).show()
            }
        })
        setContentView(column)
    }

    private fun record(event: MotionEvent) {
        foregroundEvents++; lastEvent = CursorDiagnostics.eventSummary(event)
        movement.text = "Mouse movement: received ($foregroundEvents events)"
    }

    internal fun diagnosticReport(): String = "Version: ${packageManager.getPackageInfo(packageName, 0).versionName}\n" +
        CursorDiagnostics.report(foregroundEvents, lastEvent, overlayVisible)
    private fun broadcast(action: String) { sendBroadcast(Intent(action).setPackage(packageName)) }
    override fun onStart() { super.onStart(); broadcast(CursorDiagnostics.ACTION_BEGIN) }
    override fun onStop() { broadcast(CursorDiagnostics.ACTION_END); super.onStop() }
}
