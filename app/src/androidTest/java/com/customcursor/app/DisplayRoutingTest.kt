package com.customcursor.app

import android.hardware.input.InputManager
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import com.customcursor.app.accessibility.MotionDisplayResolver
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class DisplayRoutingTest {
    @Test fun readsExplicitDisplayFromUnsignedMouseEvents() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = MotionDisplayResolver(context.getSystemService(InputManager::class.java))
        val now = SystemClock.uptimeMillis()
        for (displayId in listOf(0, 2, 7)) {
            val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, 1,
                arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }),
                arrayOf(MotionEvent.PointerCoords().apply { x = 100f; y = 120f }),
                0, 0, 1f, 1f, 5, 0, InputDevice.SOURCE_MOUSE, displayId, 0, MotionEvent.CLASSIFICATION_NONE)!!
            try { assertEquals(displayId, resolver.resolve(event)) } finally { event.recycle() }
        }
    }
}
