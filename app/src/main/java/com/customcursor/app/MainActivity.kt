package com.customcursor.app
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.customcursor.app.ui.screens.DashboardScreen
import com.customcursor.app.ui.theme.CustomCursorTheme
import com.customcursor.app.viewmodel.CursorViewModel
class MainActivity : ComponentActivity() {
    private val viewModel: CursorViewModel by viewModels()
    private var lastBypassSignal = -1000L
    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
        if (event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) {
            com.customcursor.app.accessibility.HandoffTrace.sample("NATIVE_WINDOW", event)
            val now = android.os.SystemClock.uptimeMillis()
            if (event.actionMasked == android.view.MotionEvent.ACTION_HOVER_MOVE &&
                com.customcursor.app.accessibility.CursorDiagnostics.requestedSources == android.view.InputDevice.SOURCE_MOUSE &&
                com.customcursor.app.accessibility.CursorDiagnostics.appliedMask == android.view.InputDevice.SOURCE_MOUSE &&
                now - lastBypassSignal >= 500L) {
                lastBypassSignal = now
                sendBroadcast(android.content.Intent("com.customcursor.app.NATIVE_MOUSE_BYPASS")
                    .putExtra("eventTime", event.eventTime).setPackage(packageName))
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { CustomCursorTheme { DashboardScreen(viewModel) } }
    }
}
