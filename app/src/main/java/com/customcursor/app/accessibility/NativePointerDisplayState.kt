package com.customcursor.app.accessibility

/** Samsung input diagnostics: use only an unambiguous, visible mouse controller. */
internal object NativePointerDisplayState {
    fun activeDisplay(input: String): Int? {
        val section = input.substringAfter("MousePointerControllers:", "")
            .substringBefore("TouchPointerControllers:")
            .substringBefore("StylusPointerControllers:")
        if (section.isEmpty()) return null
        val visible = mutableSetOf<Int>()
        var display: Int? = null
        for (line in section.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("Pointer Display ID:")) {
                display = trimmed.substringAfter(':').trim().toIntOrNull()?.takeIf { it >= 0 }
            } else if (trimmed.startsWith("alpha:")) {
                val alpha = trimmed.substringAfter(':').trim().toFloatOrNull()
                if (alpha != null && alpha > 0.05f) display?.let(visible::add)
                display = null
            }
        }
        return visible.singleOrNull()
    }
}
