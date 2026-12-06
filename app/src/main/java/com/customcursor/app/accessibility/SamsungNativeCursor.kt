package com.customcursor.app.accessibility

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.MotionEvent
import android.view.PointerIcon
import com.customcursor.app.model.CursorConfig
import com.customcursor.app.model.CursorShape
import kotlin.math.ceil
import kotlin.math.max

/** Samsung's app-whitelisted API. No input monitor, event capture or gesture injection. */
internal object SamsungNativeCursor {
    private val setter = runCatching {
        PointerIcon::class.java.getMethod("semSetDefaultPointerIcon",
            Int::class.javaPrimitiveType, PointerIcon::class.java)
    }.getOrNull()
    val available: Boolean get() = setter != null
    @Volatile var active = false
        private set
    private var applied: CursorConfig? = null
    private var selectedDisplayId = Display.DEFAULT_DISPLAY
    private var appliedDensityDpi: Int? = null
    private var appliedPixelScale: Float? = null
    @Volatile var appliedDisplayId: Int? = null
        private set

    internal data class Image(val bitmap: Bitmap, val hotspotX: Float, val hotspotY: Float)

    internal fun render(context: Context, config: CursorConfig, scale: Float = 1f): Image {
        val density = context.resources.displayMetrics.density
        val scaled = config.copy(sizeDp = config.sizeDp.coerceIn(16f, 80f) * scale,
            borderThicknessDp = config.borderThicknessDp * scale)
        val size = scaled.sizeDp * density
        // Paint's default miter limit is 4: sharp star/arrow tips can extend
        // up to twice the stroke width beyond the nominal shape bounds.
        val padding = ceil(max(2f, scaled.borderThicknessDp * density * 2f + 2f))
        val extent = ceil(size + padding * 2).toInt()
        val bitmap = Bitmap.createBitmap(extent, extent, Bitmap.Config.ARGB_8888)
        val hotspotX = padding + size * if (config.shape == CursorShape.CROSSHAIR) .5f else config.shape.hotspotX
        val hotspotY = padding + size * if (config.shape == CursorShape.CROSSHAIR) .5f else config.shape.hotspotY
        // Reuse exactly the same geometry and hotspot as the live preview/overlay.
        val view = CursorOverlayView(context, scaled)
        view.layout(0, 0, extent, extent)
        view.moveTo(hotspotX, hotspotY)
        view.draw(Canvas(bitmap))
        return Image(bitmap, hotspotX, hotspotY)
    }

    fun apply(context: Context, config: CursorConfig): Result<Unit> = runCatching {
        checkNotNull(setter) { "Samsung native pointer API unavailable" }
        val displays = context.getSystemService(DisplayManager::class.java)
        val display = displays.getDisplay(selectedDisplayId) ?: displays.getDisplay(Display.DEFAULT_DISPLAY)
        val targetId = display?.displayId ?: Display.DEFAULT_DISPLAY
        val targetContext = if (display != null) context.createDisplayContext(display) else context
        val densityDpi = targetContext.resources.displayMetrics.densityDpi
        if (active && applied == config && appliedDisplayId == targetId && appliedDensityDpi == densityDpi) return@runCatching
        val scale = if (targetId == Display.DEFAULT_DISPLAY) 1f else config.externalScale.coerceIn(1f, 2f)
        val pixelScale = targetContext.resources.displayMetrics.density * scale
        val sameAppearance = applied?.copy(externalScale = config.externalScale) == config
        if (active && sameAppearance && appliedPixelScale == pixelScale) {
            // Identical pixels and hotspot across displays need no global icon swap.
            applied = config
            appliedDisplayId = targetId
            appliedDensityDpi = densityDpi
            HandoffTrace.log("NATIVE_SHARED_IMAGE display=$targetId scale=$scale; no icon swap")
            return@runCatching
        }
        val image = render(targetContext, config, scale)
        val icon = PointerIcon.create(image.bitmap, image.hotspotX, image.hotspotY)
        setter.invoke(null, MotionEvent.TOOL_TYPE_MOUSE, icon)
        active = true
        applied = config
        appliedDisplayId = targetId
        appliedDensityDpi = densityDpi
        appliedPixelScale = pixelScale
        HandoffTrace.log("NATIVE_APPLIED display=$targetId density=${targetContext.resources.displayMetrics.density} scale=$scale shape=${config.shape} size=${config.sizeDp} hotspot=${image.hotspotX},${image.hotspotY}; input capture disabled")
    }

    fun selectDisplay(context: Context, displayId: Int): Result<Unit> {
        if (!available || displayId < 0) return Result.success(Unit)
        if (context.getSystemService(DisplayManager::class.java).getDisplay(displayId) == null) return Result.success(Unit)
        if (selectedDisplayId != displayId) HandoffTrace.log("NATIVE_DISPLAY $selectedDisplayId -> $displayId (system pointer state)")
        selectedDisplayId = displayId
        val config = applied
        return if (active && config != null) apply(context, config) else Result.success(Unit)
    }

    fun clear(force: Boolean = false): Result<Unit> = runCatching {
        if (!active && !force) return@runCatching
        setter?.invoke(null, MotionEvent.TOOL_TYPE_MOUSE, null)
        active = false
        applied = null
        appliedDisplayId = null
        appliedDensityDpi = null
        appliedPixelScale = null
        HandoffTrace.log("NATIVE_STOPPED; system default restored")
    }
}
