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
    private data class DisplaySpec(val id: Int, val densityDpi: Int)
    private data class CachedIcon(val image: Image, val icon: PointerIcon)
    private var cacheConfig: CursorConfig? = null
    private var cacheDisplays = emptyList<DisplaySpec>()
    private var icons = emptyMap<Int, CachedIcon>()
    private var appliedIcon: CachedIcon? = null
    internal var renderedImages = 0
        private set
    internal var setterCalls = 0
        private set
    @Volatile var appliedDisplayId: Int? = null
        private set

    internal data class Image(val bitmap: Bitmap, val hotspotX: Float, val hotspotY: Float)

    fun refreshDisplays(context: Context) {
        applied?.let { config -> apply(context, config).onFailure {
            HandoffTrace.log("NATIVE_CACHE_UNAVAILABLE ${it.message}")
        } }
    }

    // Called on the main thread. Build every connected display's icon before a
    // crossing, and retain PointerIcon objects rather than only their bitmaps.
    internal fun prepare(context: Context, config: CursorConfig) {
        val displays = context.getSystemService(DisplayManager::class.java).displays.sortedBy { it.displayId }
        val specs = displays.map { DisplaySpec(it.displayId,
            context.createDisplayContext(it).resources.displayMetrics.densityDpi) }
        if (cacheConfig == config && cacheDisplays == specs) return
        val unique = mutableListOf<CachedIcon>()
        val next = displays.associate { display ->
            val target = context.createDisplayContext(display)
            val scale = if (display.displayId == Display.DEFAULT_DISPLAY) 1f else config.externalScale.coerceIn(1f, 2f)
            val image = render(target, config, scale)
            renderedImages++
            val identical = (unique + listOfNotNull(appliedIcon)).firstOrNull {
                it.image.hotspotX == image.hotspotX && it.image.hotspotY == image.hotspotY &&
                    it.image.bitmap.sameAs(image.bitmap)
            }
            val cached = identical ?: CachedIcon(image,
                PointerIcon.create(image.bitmap, image.hotspotX, image.hotspotY)).also { unique.add(it) }
            if (identical != null) image.bitmap.recycle()
            display.displayId to cached
        }
        icons = next
        cacheConfig = config
        cacheDisplays = specs
        HandoffTrace.log("NATIVE_CACHE prepared displays=${next.keys} unique=${next.values.distinct().size}")
    }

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
        prepare(context, config)
        val targetId = selectedDisplayId.takeIf { icons.containsKey(it) } ?: Display.DEFAULT_DISPLAY
        val cached = checkNotNull(icons[targetId]) { "No display available for native pointer" }
        if (!active || appliedIcon !== cached) {
            setter.invoke(null, MotionEvent.TOOL_TYPE_MOUSE, cached.icon)
            setterCalls++
            HandoffTrace.log("NATIVE_APPLIED display=$targetId cached=true shape=${config.shape} size=${config.sizeDp}; input capture disabled")
        } else if (appliedDisplayId != targetId) {
            HandoffTrace.log("NATIVE_SHARED_IMAGE display=$targetId; no icon swap")
        }
        active = true
        applied = config
        appliedDisplayId = targetId
        appliedIcon = cached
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
        appliedIcon = null
        icons = emptyMap()
        cacheConfig = null
        cacheDisplays = emptyList()
        HandoffTrace.log("NATIVE_STOPPED; system default restored")
    }
}
