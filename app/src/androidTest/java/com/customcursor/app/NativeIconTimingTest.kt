package com.customcursor.app

import android.app.UiAutomation
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.graphics.Bitmap
import android.view.PointerIcon
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.lang.reflect.Proxy
import org.junit.Assume.assumeTrue
import org.junit.Test

class NativeIconTimingTest {
    @Test fun observeNativeIconUpdates() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("nativeIconTiming") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val context = instrumentation.targetContext
        val manager = context.getSystemService(InputManager::class.java)
        val listenerClass = Class.forName("android.hardware.input.InputManager\$SemOnPointerIconChangedListener")
        val listener = Proxy.newProxyInstance(listenerClass.classLoader, arrayOf(listenerClass)) { proxy, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                "toString" -> "NativeIconTimingListener"
                else -> {
                    val nativeBitmap = args?.filterIsInstance<Bitmap>()?.firstOrNull()
                    if (nativeBitmap != null) Log.i("NativeIconTiming", "ACTUAL_ICON type=${args?.getOrNull(0)} bitmap=${nativeBitmap.width}x${nativeBitmap.height} hotspot=${args?.getOrNull(2)},${args?.getOrNull(3)}")
                    val icon = args?.filterIsInstance<PointerIcon>()?.firstOrNull()
                    if (icon != null) {
                        val parcel = Parcel.obtain()
                        try {
                            icon.writeToParcel(parcel, 0)
                            parcel.setDataPosition(0)
                            val type = parcel.readInt()
                            if (type == -1 || type == 20000) {
                                val bitmap = Bitmap.CREATOR.createFromParcel(parcel)
                                Log.i("NativeIconTiming", "ACTUAL_ICON type=$type bitmap=${bitmap.width}x${bitmap.height} hotspot=${parcel.readFloat()},${parcel.readFloat()}")
                            } else Log.i("NativeIconTiming", "ACTUAL_ICON type=$type")
                        } finally { parcel.recycle() }
                    }
                    null
                }
            }
        }
        val register = InputManager::class.java.getMethod("semRegisterOnPointerIconChangedListener", listenerClass, Handler::class.java)
        val unregister = InputManager::class.java.getMethod("semUnregisterOnPointerIconChangedListener", listenerClass)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            register.invoke(manager, listener, Handler(Looper.getMainLooper()))
            Log.i("NativeIconTiming", "LISTENER_ACTIVE ordinaryUid=${android.os.Process.myUid()}")
            Thread.sleep(45000)
        } finally {
            unregister.invoke(manager, listener)
            scenario.close()
        }
    }
}
