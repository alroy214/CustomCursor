package com.customcursor.app.accessibility

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Display
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.lang.reflect.Proxy

/** Read-only display selection. Raw diagnostic output is never stored or logged. */
internal class NativeDisplaySizing(private val context: Context) {
    companion object {
        const val PERMISSION = "android.permission.DUMP"
        fun permitted(context: Context) = context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
    }

    private var job: Job? = null
    private val refresh = Channel<Unit>(Channel.CONFLATED)
    private fun listenForNativeIconChanges(): (() -> Unit)? =
        runCatching {
            val manager = context.getSystemService(InputManager::class.java)
            val type = Class.forName("android.hardware.input.InputManager\$SemOnPointerIconChangedListener")
            val listener = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
                when (method.name) {
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.getOrNull(0)
                    "toString" -> "CustomCursorNativeIconListener"
                    else -> { refresh.trySend(Unit); null }
                }
            }
            InputManager::class.java.getMethod("semRegisterOnPointerIconChangedListener", type, Handler::class.java)
                .invoke(manager, listener, Handler(Looper.getMainLooper()))
            HandoffTrace.log("NATIVE_SIZING immediate icon-change notifications enabled")
            val unregister: () -> Unit = {
                runCatching { InputManager::class.java.getMethod("semUnregisterOnPointerIconChangedListener", type).invoke(manager, listener) }
                Unit
            }
            unregister
        }.onFailure { HandoffTrace.log("NATIVE_SIZING polling fallback: ${it.cause?.message ?: it.message}") }.getOrNull()

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true || !permitted(context)) return
        val unregister = listenForNativeIconChanges()
        val manager = context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            private fun changed() {
                SamsungNativeCursor.refreshDisplays(context)
                refresh.trySend(Unit)
            }
            override fun onDisplayAdded(displayId: Int) = changed()
            override fun onDisplayRemoved(displayId: Int) = changed()
            override fun onDisplayChanged(displayId: Int) = changed()
        }
        manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        job = scope.launch(Dispatchers.IO) {
          try {
            var errorReported = false
            val transition = NativeDisplayTransition()
            while (isActive && permitted(context)) {
                val displays = context.getSystemService(DisplayManager::class.java).displays
                if (displays.size <= 1) {
                    transition.observe(Display.DEFAULT_DISPLAY, SystemClock.uptimeMillis())
                    withContext(Dispatchers.Main.immediate) { SamsungNativeCursor.selectDisplay(context, Display.DEFAULT_DISPLAY) }
                    withTimeoutOrNull(1000) { refresh.receive() }
                    continue
                }
                try {
                    val observed = NativePointerDisplayState.activeDisplay(readInputState())
                    val displayId = transition.observe(observed, SystemClock.uptimeMillis())
                    if (displayId != null) withContext(Dispatchers.Main.immediate) {
                        SamsungNativeCursor.selectDisplay(context, displayId).getOrThrow()
                    }
                    errorReported = false
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (!errorReported) HandoffTrace.log("NATIVE_SIZING_UNAVAILABLE ${error.message}")
                    errorReported = true
                }
                // The system animates the pointer at its native rate. This only
                // checks which display needs its bitmap, never pointer coordinates.
                withTimeoutOrNull(if (transition.pending) 10L else 100L) { refresh.receive() }
            }
          } finally {
              unregister?.invoke()
              manager.unregisterDisplayListener(listener)
          }
        }
    }

    private suspend fun readInputState(): String = coroutineScope {
        val pipe = ParcelFileDescriptor.createPipe()
        try {
            val reader = async(Dispatchers.IO) {
                ParcelFileDescriptor.AutoCloseInputStream(pipe[0]).bufferedReader().use {
                    val text = StringBuilder()
                    val buffer = CharArray(8192)
                    while (text.length < 1024 * 1024) {
                        val read = it.read(buffer)
                        if (read < 0) break
                        text.append(buffer, 0, read)
                    }
                    text.toString()
                }
            }
            try {
                check(Debug.dumpService("input", pipe[1].fileDescriptor, emptyArray())) { "Input service diagnostics unavailable" }
            } finally {
                pipe[1].close()
            }
            reader.await()
        } finally {
            runCatching { pipe[0].close() }
            runCatching { pipe[1].close() }
        }
    }
}
