package com.customcursor.app

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.PointerIcon
import androidx.test.platform.app.InstrumentationRegistry
import com.customcursor.app.accessibility.CursorDiagnostics
import java.io.File
import org.junit.Test

/** Physical Samsung probe. Uses only the firmware-whitelisted vendor setter. */
class NativePointerTest {
    @Test fun nativeMouseIconOutsideOurWindow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        org.junit.Assume.assumeTrue("Opt-in physical Samsung probe",
            InstrumentationRegistry.getArguments().getString("nativePointerProbe") == "true")
        val context = instrumentation.targetContext
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val stop = File(context.filesDir, "native-pointer-stop")
        stop.delete()
        val setter = PointerIcon::class.java.getMethod("semSetDefaultPointerIcon",
            Int::class.javaPrimitiveType, PointerIcon::class.java)
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawCircle(48f, 48f, 44f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.MAGENTA })
            drawCircle(48f, 48f, 10f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK })
        }
        val icon = PointerIcon.create(bitmap, 48f, 48f)
        context.sendBroadcast(Intent(CursorDiagnostics.ACTION_BEGIN).setPackage(context.packageName))
        instrumentation.waitForIdleSync()
        try {
            // No shell identity is adopted for this call. It executes as the ordinary app UID.
            setter.invoke(null, MotionEvent.TOOL_TYPE_MOUSE, icon)
            Log.i("NativePointerProbe", "SETTER_ACCEPTED ordinaryUid=${Process.myUid()} tool=mouse size=96 hotspot=48,48")
            automation.executeShellCommand("input keyevent KEYCODE_HOME").close()
            File(context.filesDir, "native-pointer-phase").writeText("NATIVE_ACTIVE")
            val deadline = SystemClock.uptimeMillis() + 180000
            while (!stop.exists() && SystemClock.uptimeMillis() < deadline) Thread.sleep(250)
        } finally {
            setter.invoke(null, MotionEvent.TOOL_TYPE_MOUSE, null)
            Log.i("NativePointerProbe", "NATIVE_DEFAULT_RESTORED")
            context.sendBroadcast(Intent(CursorDiagnostics.ACTION_END).setPackage(context.packageName))
            File(context.filesDir, "native-pointer-phase").writeText("FINISHED")
        }
    }
}
