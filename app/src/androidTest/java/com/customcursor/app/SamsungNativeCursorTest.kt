package com.customcursor.app

import android.app.UiAutomation
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.hardware.display.DisplayManager
import android.view.accessibility.AccessibilityManager
import android.accessibilityservice.AccessibilityServiceInfo
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.customcursor.app.accessibility.CursorDiagnostics
import com.customcursor.app.accessibility.CursorRuntime
import com.customcursor.app.accessibility.SamsungNativeCursor
import com.customcursor.app.model.CursorConfig
import com.customcursor.app.model.CursorShape
import com.customcursor.app.service.CursorOverlayService
import com.customcursor.app.viewmodel.CursorViewModel
import com.customcursor.app.viewmodel.dataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class SamsungNativeCursorTest {
    @Test fun transitionsUsePreparedIconsAndIdenticalImagesSkipSetter() {
        assumeTrue("Physical Samsung native API required", SamsungNativeCursor.available)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val context = instrumentation.targetContext
        val displays = context.getSystemService(DisplayManager::class.java).displays
        assumeTrue("Two displays required", displays.size >= 2)
        val tablet = displays.first { it.displayId == 0 }
        val external = displays.first { it.displayId != 0 }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            instrumentation.runOnMainSync {
                val config = CursorConfig(shape = CursorShape.ARROW, externalScale = 1.3f)
                SamsungNativeCursor.apply(context, config).getOrThrow()
                val renders = SamsungNativeCursor.renderedImages
                val setters = SamsungNativeCursor.setterCalls
                repeat(10) {
                    SamsungNativeCursor.selectDisplay(context, tablet.displayId).getOrThrow()
                    SamsungNativeCursor.selectDisplay(context, external.displayId).getOrThrow()
                }
                assertEquals("Crossings must never render images", renders, SamsungNativeCursor.renderedImages)
                assertTrue("Different sizes still switch native icons", SamsungNativeCursor.setterCalls > setters)
                val ratio = context.createDisplayContext(tablet).resources.displayMetrics.density /
                    context.createDisplayContext(external).resources.displayMetrics.density
                assertTrue("Test requires supported matching multiplier", ratio in 1f..2f)
                SamsungNativeCursor.apply(context, config.copy(externalScale = ratio)).getOrThrow()
                val sharedRenders = SamsungNativeCursor.renderedImages
                val sharedSetters = SamsungNativeCursor.setterCalls
                repeat(10) {
                    SamsungNativeCursor.selectDisplay(context, tablet.displayId).getOrThrow()
                    SamsungNativeCursor.selectDisplay(context, external.displayId).getOrThrow()
                }
                assertEquals(sharedRenders, SamsungNativeCursor.renderedImages)
                assertEquals("Identical pixels/hotspot must skip setter", sharedSetters, SamsungNativeCursor.setterCalls)
            }
        } finally {
            scenario.onActivity { ViewModelProvider(it)[CursorViewModel::class.java].applyAndPersist() }
            scenario.close()
        }
    }

    private fun waitFor(message: String, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15000
        while (!predicate() && SystemClock.uptimeMillis() < deadline) Thread.sleep(50)
        assertTrue("$message: ${CursorRuntime.status.value}", predicate())
    }

    @Test fun allShapesHaveVisiblePixelsAndValidNativeHotspots() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (shape in CursorShape.entries) {
            val image = SamsungNativeCursor.render(context, CursorConfig(shape = shape))
            assertTrue(shape.name, image.hotspotX >= 0 && image.hotspotX < image.bitmap.width)
            assertTrue(shape.name, image.hotspotY >= 0 && image.hotspotY < image.bitmap.height)
            val pixels = IntArray(image.bitmap.width * image.bitmap.height)
            image.bitmap.getPixels(pixels, 0, image.bitmap.width, 0, 0, image.bitmap.width, image.bitmap.height)
            assertTrue("${shape.name} must draw visible pixels", pixels.count { Color.alpha(it) > 0 } > 20)
            // Padding must contain the stroke rather than clipping its outside edge.
            assertTrue(shape.name, (0 until image.bitmap.width).all { x ->
                Color.alpha(image.bitmap.getPixel(x, 0)) == 0 &&
                    Color.alpha(image.bitmap.getPixel(x, image.bitmap.height - 1)) == 0 })
            assertTrue(shape.name, (0 until image.bitmap.height).all { y ->
                Color.alpha(image.bitmap.getPixel(0, y)) == 0 &&
                    Color.alpha(image.bitmap.getPixel(image.bitmap.width - 1, y)) == 0 })
            image.bitmap.recycle()
        }
    }

    @Test fun nativeImagesFollowEachDisplayDensity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val displays = context.getSystemService(DisplayManager::class.java).displays
        for (display in displays) {
            val target = context.createDisplayContext(display)
            val image = SamsungNativeCursor.render(target, CursorConfig(shape = CursorShape.CIRCLE, sizeDp = 32f))
            val density = target.resources.displayMetrics.density
            val margin = kotlin.math.ceil(kotlin.math.max(2f, 2f * density * 2f + 2f))
            assertEquals("Display ${display.displayId} uses its own density",
                kotlin.math.ceil(32f * density + margin * 2).toInt(), image.bitmap.width)
            assertEquals(image.bitmap.width / 2f, image.hotspotX, 1f)
            image.bitmap.recycle()
        }
    }

    @Test fun matchingPixelSizesHaveIdenticalImagesAndClickHotspots() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun densityContext(dpi: Int) = context.createConfigurationContext(
            android.content.res.Configuration(context.resources.configuration).apply { densityDpi = dpi })
        for (shape in CursorShape.entries) {
            val config = CursorConfig(shape = shape)
            val tablet = SamsungNativeCursor.render(densityContext(320), config)
            val external = SamsungNativeCursor.render(densityContext(160), config, 2f)
            assertTrue("${shape.name}: matching pixel sizes must not change the image", tablet.bitmap.sameAs(external.bitmap))
            assertEquals(tablet.hotspotX, external.hotspotX, 0f)
            assertEquals(tablet.hotspotY, external.hotspotY, 0f)
            tablet.bitmap.recycle()
            external.bitmap.recycle()
        }
    }

    @Test fun repeatedApplyStopAndServiceRestartNeverRequestMouseCapture() {
        assumeTrue("Physical Samsung native API required", SamsungNativeCursor.available)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val context = instrumentation.targetContext
        val original = runBlocking { context.dataStore.data.first() }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            for (shape in CursorShape.entries) {
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[CursorViewModel::class.java].apply {
                        updateShape(shape)
                        applyAndPersist()
                    }
                }
                waitFor("Native ${shape.name} applied") { SamsungNativeCursor.active && CursorRuntime.status.value.startsWith("Native pointer configured") }
                assertEquals(0, CursorDiagnostics.requestedSources)
                if (Build.VERSION.SDK_INT >= 34) {
                    val info = context.getSystemService(AccessibilityManager::class.java)
                        .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                        .firstOrNull { it.resolveInfo.serviceInfo.packageName == context.packageName }
                    assertTrue("Native mode must not request mouse sources", info == null || info.motionEventSources == 0)
                }
                scenario.onActivity { ViewModelProvider(it)[CursorViewModel::class.java].stopCursor() }
                waitFor("Native pointer stopped") { !SamsungNativeCursor.active && CursorRuntime.status.value == "Native pointer stopped" }
            }
            android.util.Log.i("NativePointerProbe", "NATIVE_LIFECYCLE_PASSED all six shapes apply/stop; requestedSources=0")
        } finally {
            runBlocking { context.dataStore.updateData { original } }
            if (original[booleanPreferencesKey("enabled")] == true) {
                context.startForegroundService(Intent(context, CursorOverlayService::class.java))
                waitFor("Original enabled native cursor restored") { SamsungNativeCursor.active }
            } else {
                context.stopService(Intent(context, CursorOverlayService::class.java))
                SamsungNativeCursor.clear(force = true)
            }
            scenario.close()
        }
    }
}
