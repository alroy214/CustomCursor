package com.customcursor.app.accessibility

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object CursorRuntime {
    @Volatile internal var pointerPosition: Pair<Float, Float>? = null
    private val state = MutableStateFlow("Waiting for accessibility service")
    val status = state.asStateFlow()
    internal fun update(message: String) { state.value = message }
}
