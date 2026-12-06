package com.customcursor.app.model
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
data class CursorConfig(
    val shape: CursorShape = CursorShape.ARROW,
    val sizeDp: Float = 32f,
    val fillColorArgb: Int = Color(0xFF00E5FF).toArgb(),
    val borderColorArgb: Int = Color(0xFF1A1A2E).toArgb(),
    val borderThicknessDp: Float = 2f,
    val opacity: Float = 1f,
    val isEnabled: Boolean = false,
    val externalScale: Float = 1f
)
/** Hotspot in units of cursor size, relative to each shape's drawing origin. */
enum class CursorShape(val label: String, val hotspotX: Float, val hotspotY: Float) {
    ARROW("Arrow", 0f, 0f),
    HAND("Hand", .47f, .10f),
    CROSSHAIR("Crosshair", 0f, 0f),
    CIRCLE("Circle", .5f, .5f),
    DIAMOND("Diamond", .5f, .5f),
    STAR("Star", .5f, .5f)
}
