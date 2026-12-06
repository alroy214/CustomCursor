package com.customcursor.app.accessibility

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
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

    internal data class Image(val bitmap: Bitmap, val hotspotX: Float, val hotspotY: Float)

    internal fun render(context: Context, config: CursorConfig): Image {
        val density = context.resources.displayMetrics.density
        val size = config.sizeDp.coerceIn(16f, 80f) * density
        // Paint's default miter limit is 4: sharp star/arrow tips can extend
        // up to twice the stroke width beyond the nominal shape bounds.
        val padding = ceil(max(2f, config.borderThicknessDp * density * 2f + 2f))
        val extent = ceil(size + padding * 2).toInt()
        val bitmap = Bitmap.createBitmap(extent, extent, Bitmap.Config.ARGB_8888)
        val hotspotX = padding + size * if (config.shape == CursorShape.CROSSHAIR) .5f else config.shape.hotspotX
        val hotspotY = padding + size * if (config.shape == CursorShape.CROSSHAIR) .5f else config.shape.hotspotY
        // Reuse exactly the same geometry and hotspot as the live preview/overlay.
        val view = CursorOverlayView(context, config)
        view.layout(0, 0, extent, extent)
        view.moveTo(hotspotX, hotspotY)
        view.draw(Canvas(bitmap))
        return Image(bitmap, hotspotX, hotspotY)
    }

    fun apply(context: Context, config: CursorConfig): Result<Unit> = runCatching {
        checkNotNull(setter) { "Samsung native pointer API unavailable" }
        if (active && applied == config) return@runCatching
        val image = render(context, config)
        val icon = PointerIcon.create(image.bitmap, image.hotspotX, image.hotspotY)
        setter.invoke(null, MotionEvent.TOOL_TYPE_MOUSE, icon)
        active = true
        applied = config
        HandoffTrace.log("NATIVE_APPLIED shape=${config.shape} size=${config.sizeDp} hotspot=${image.hotspotX},${image.hotspotY}; input capture disabled")
    }

    fun clear(force: Boolean = false): Result<Unit> = runCatching {
        if (!active && !force) return@runCatching
        setter?.invoke(null, MotionEvent.TOOL_TYPE_MOUSE, null)
        active = false
        applied = null
        HandoffTrace.log("NATIVE_STOPPED; system default restored")
    }
}
