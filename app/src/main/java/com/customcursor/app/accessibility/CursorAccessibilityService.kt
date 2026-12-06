package com.customcursor.app.accessibility
import android.accessibilityservice.AccessibilityService
import android.content.*
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.view.*
import android.view.accessibility.AccessibilityEvent
import com.customcursor.app.model.CursorConfig
import com.customcursor.app.model.CursorShape
import com.customcursor.app.service.CursorOverlayService
import com.customcursor.app.viewmodel.dataStore
import androidx.datastore.preferences.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlin.math.*
class CursorAccessibilityService : AccessibilityService() {
    private lateinit var wm: WindowManager
    private var overlay: CursorOverlayView? = null
    private var cfg = CursorConfig()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var trackingFailed = false
    private var diagnosticMode = false
    private var overlayTest: Job? = null
    private lateinit var displays: DisplayManager
    private lateinit var resolver: MotionDisplayResolver
    private data class DisplayOverlay(val wm: WindowManager, val view: CursorOverlayView, val context: Context)
    private val overlays = mutableMapOf<Int, DisplayOverlay>()
    private var activeDisplay: Int? = null
    private var gestures: MouseGestureController? = null
    private var hideJob: Job? = null
    private var routingError: String? = null
    private var captureJob: Job? = null
    private var appliedSources: Int? = null
    private var lifecycleWatchdog: Job? = null
    // Experimental: retain the generic motion feature without selecting a
    // concrete device source. AOSP excludes source-class bits when matching.
    private val parkedMask = InputDevice.SOURCE_CLASS_BUTTON
    private var hasCaptured = false
    private var parkingAllowed = true
    private var lastMove: Triple<Int, Float, Float>? = null
    private var captureEpoch = 0L
    private lateinit var inputManager: InputManager
    private var reportJob: Job? = null
    private var invalidRouteJob: Job? = null
    private var deviceRecovery: Job? = null
    private var lastDeviceId: Int? = null
    private var lastDrawEpoch = -1L
    private var maskChangedAt = 0L
    private var deviceChangedWhileReleased = false
    private var lastCapturedMouseAt = 0L
    private var firstNativeBypassAt = 0L
    private val nativeBypassAction = "com.customcursor.app.NATIVE_MOUSE_BYPASS"
    private val knownMice = mutableSetOf<Int>()
    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(id: Int) = deviceChanged("ADDED", id)
        override fun onInputDeviceRemoved(id: Int) = deviceChanged("REMOVED", id)
        override fun onInputDeviceChanged(id: Int) = deviceChanged("CHANGED", id)
    }
    private fun deviceChanged(kind: String, id: Int) {
        val mouseBefore = id in knownMice
        val device = inputManager.getInputDevice(id)
        val mouseNow = device?.supportsSource(InputDevice.SOURCE_MOUSE) == true
        if (mouseNow) knownMice.add(id) else knownMice.remove(id)
        HandoffTrace.log("DEVICE $kind id=$id mouseBefore=$mouseBefore mouseNow=$mouseNow name=${device?.name} epoch=$captureEpoch")
        HandoffTrace.devices(this, kind)
        if (!mouseBefore && !mouseNow) return
        if (!wantsCapture()) {
            deviceChangedWhileReleased = true
            HandoffTrace.log("RELEASED_DEVICE_CHANGE id=$id; full reset required on next capture")
            return
        }
        if (gestures?.inProgress == true) return
        deviceRecovery?.cancel()
        deviceRecovery = scope.launch {
            delay(180)
            if (wantsCapture() && gestures?.inProgress != true) rearmCapture("device $kind $id")
        }
    }
    private fun rearmCapture(reason: String, fullReset: Boolean = false) {
        HandoffTrace.log("REARM $reason epoch=$captureEpoch")
        if (!wantsCapture() || gestures?.inProgress == true) return
        captureJob?.cancel()
        captureJob = null
        hideAll()
        stopGestures()
        resetEvidence()
        val mask = if (parkingAllowed && !fullReset) parkedMask else 0
        if (!applyCaptureSources(mask)) { failRouting("Cannot release for recovery"); return }
        updateTracking()
    }
    private fun transientRoute(event: MotionEvent, reason: String) {
        HandoffTrace.log("INVALID_ROUTE $reason action=${event.actionMasked} device=${event.deviceId}")
        if (event.buttonState != 0 || gestures?.inProgress == true ||
            event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_SCROLL) {
            failRouting(reason)
            return
        }
        hideAll()
        stopGestures()
        if (invalidRouteJob == null) invalidRouteJob = scope.launch {
            delay(500)
            invalidRouteJob = null
            if (wantsCapture()) failRouting("Unresolved display after transient event")
        }
    }

    private fun resetEvidence() {
        captureEpoch++
        lastMove = null
        lastCapturedMouseAt = 0L
        firstNativeBypassAt = 0L
        lastDeviceId = null
        invalidRouteJob?.cancel()
        invalidRouteJob = null
        HandoffTrace.log("RESET epoch=$captureEpoch")
        CursorRuntime.pointerPosition = null
    }

    private fun stopLifecycleCheck() {
        lifecycleWatchdog?.cancel()
        lifecycleWatchdog = null
        // Pause immediately, then persist disabled before accepting normal input again.
        diagnosticMode = true
        cfg = cfg.copy(isEnabled = false)
        updateTracking()
        scope.launch {
            dataStore.edit { it[booleanPreferencesKey("enabled")] = false }
            diagnosticMode = false
            cfg = cfg.copy(isEnabled = false)
            updateTracking()
        }
    }

    private fun wantsCapture() = !SamsungNativeCursor.available && cfg.isEnabled && !trackingFailed && !diagnosticMode

    @android.annotation.TargetApi(34)
    private fun applyCaptureSources(sources: Int): Boolean {
        return runCatching {
            val info = serviceInfo ?: return false
            if (appliedSources != sources || info.motionEventSources != sources) {
                HandoffTrace.log("MASK $appliedSources -> $sources epoch=$captureEpoch actualBefore=${info.motionEventSources}")
                maskChangedAt = android.os.SystemClock.uptimeMillis()
                info.setMotionEventSources(sources)
                serviceInfo = info
                HandoffTrace.log("MASK returned ${serviceInfo?.motionEventSources}")
            }
            appliedSources = sources
            CursorDiagnostics.appliedMask = sources
            true
        }.getOrDefault(false)
    }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {
            if (activeDisplay == displayId) failRouting("Display disconnected - tap Set Now to resume")
            overlays.remove(displayId)?.let { runCatching { it.wm.removeViewImmediate(it.view) } }
        }
    }

    private fun failRouting(message: String) {
        HandoffTrace.log("FAIL $message activeDisplay=$activeDisplay last=${CursorDiagnostics.lastAccessibilityEvent}")
        routingError = message
        trackingFailed = true
        updateTracking()
    }

    private fun overlayFor(displayId: Int): DisplayOverlay? {
        overlays[displayId]?.let { return it }
        val display = displays.getDisplay(displayId) ?: return null
        return runCatching {
            // AccessibilityService supplies an accessibility overlay token for this display.
            val context = if (displayId == Display.DEFAULT_DISPLAY) this else createDisplayContext(display)
            val manager = context.getSystemService(WINDOW_SERVICE) as WindowManager
            val view = CursorOverlayView(context, cfg) { epoch ->
                if (epoch == captureEpoch && wantsCapture() &&
                    appliedSources == InputDevice.SOURCE_MOUSE) {
                    CursorDiagnostics.drawnMoves++
                    if (lastDrawEpoch != epoch) {
                        lastDrawEpoch = epoch
                        HandoffTrace.log("FIRST_DRAW epoch=$epoch display=$displayId")
                    }
                    CursorRuntime.update("Cursor tracking")
                }
            }
            val params = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT)
            manager.addView(view, params)
            DisplayOverlay(manager, view, context).also { overlays[displayId] = it }
        }.getOrNull()
    }

    private fun hideAll() {
        hideJob?.cancel()
        overlays.values.forEach { it.view.hideCursor() }
    }

    private fun stopGestures() {
        gestures?.stop()
        gestures = null
        activeDisplay = null
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, i: Intent) {
            HandoffTrace.log("ACTION ${i.action} mask=$appliedSources enabled=${cfg.isEnabled}")
            when (i.action) {
                nativeBypassAction -> {
                    val eventTime = i.getLongExtra("eventTime", 0L)
                    if (wantsCapture() && appliedSources == InputDevice.SOURCE_MOUSE &&
                        eventTime > maxOf(maskChangedAt, lastCapturedMouseAt) + 700) {
                        // Ignore queued input around a registration change. Confirm two fresh
                        // native samples, even if capture worked earlier in this epoch.
                        if (firstNativeBypassAt == 0L || eventTime - firstNativeBypassAt > 2000) {
                            firstNativeBypassAt = eventTime
                            HandoffTrace.log("NATIVE_BYPASS_SUSPECT eventTime=$eventTime epoch=$captureEpoch")
                        } else if (eventTime - firstNativeBypassAt >= 400) {
                            HandoffTrace.log("NATIVE_BYPASS_CONFIRMED epoch=$captureEpoch; releasing capture, no unverified filter reset")
                            failRouting("Mouse capture unavailable - normal pointer restored")
                        }
                    }
                    return
                }
                CursorDiagnostics.ACTION_ARM_LIFECYCLE -> {
                    diagnosticMode = false
                    lifecycleWatchdog?.cancel()
                    lifecycleWatchdog = scope.launch {
                        delay(70000)
                        stopLifecycleCheck()
                    }
                    updateTracking()
                    return
                }
                CursorDiagnostics.ACTION_STOP_LIFECYCLE -> { stopLifecycleCheck(); return }
                CursorDiagnostics.ACTION_BEGIN -> {
                    CursorDiagnostics.sourcesBeforeCheck = if (Build.VERSION.SDK_INT >= 34) serviceInfo?.motionEventSources ?: -1 else -1
                    diagnosticMode = true
                    updateTracking()
                    return
                }
                CursorDiagnostics.ACTION_END -> { diagnosticMode = false; overlayTest?.cancel(); updateTracking(); return }
                CursorDiagnostics.ACTION_TEST_OVERLAY -> {
                    if (Build.VERSION.SDK_INT < 30) return
                    overlayTest?.cancel()
                    overlayTest = scope.launch {
                        val bounds = wm.currentWindowMetrics.bounds
                        overlay?.moveTo(bounds.exactCenterX(), bounds.exactCenterY())
                        delay(3000)
                        overlay?.hideCursor()
                    }
                    return
                }
            }
            if (i.action==CursorOverlayService.ACTION_UPDATE_CONFIG) {
                cfg=cfg.copy(
                    shape=CursorShape.entries.find{it.name==i.getStringExtra(CursorOverlayService.EXTRA_CONFIG_SHAPE)}?:cfg.shape,
                    sizeDp=i.getFloatExtra(CursorOverlayService.EXTRA_CONFIG_SIZE,cfg.sizeDp),
                    fillColorArgb=i.getIntExtra(CursorOverlayService.EXTRA_FILL_COLOR,cfg.fillColorArgb),
                    borderColorArgb=i.getIntExtra(CursorOverlayService.EXTRA_BORDER_COLOR,cfg.borderColorArgb),
                    borderThicknessDp=i.getFloatExtra(CursorOverlayService.EXTRA_BORDER_THICK,cfg.borderThicknessDp),
                    opacity=i.getFloatExtra(CursorOverlayService.EXTRA_OPACITY,cfg.opacity))
                cfg = cfg.copy(isEnabled = true)
                trackingFailed = false
                routingError = null
                overlays.values.forEach { it.view.updateConfig(cfg) }
                updateTracking(retry = true)
            }
        }
    }
    override fun onServiceConnected() {
        super.onServiceConnected()
        appliedSources = null
        hasCaptured = false
        parkingAllowed = true
        resetEvidence()
        CursorDiagnostics.connected = true
        displays = getSystemService(DisplayManager::class.java)
        inputManager = getSystemService(InputManager::class.java)
        resolver = MotionDisplayResolver(inputManager)
        knownMice.clear()
        knownMice.addAll(inputManager.inputDeviceIds.filter { inputManager.getInputDevice(it)?.supportsSource(InputDevice.SOURCE_MOUSE) == true })
        inputManager.registerInputDeviceListener(deviceListener, Handler(Looper.getMainLooper()))
        HandoffTrace.log("ACCESSIBILITY_CONNECTED")
        HandoffTrace.devices(this, "connected")
        reportJob = scope.launch {
            while (isActive) {
                delay(4000)
                HandoffTrace.log("STATE epoch=$captureEpoch ${HandoffTrace.state(this@CursorAccessibilityService)}")
            }
        }
        displays.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        if (!SamsungNativeCursor.available) overlay = overlayFor(Display.DEFAULT_DISPLAY)?.view
        val f=IntentFilter(CursorOverlayService.ACTION_UPDATE_CONFIG).apply {
            addAction(nativeBypassAction)
            addAction(CursorDiagnostics.ACTION_BEGIN)
            addAction(CursorDiagnostics.ACTION_END)
            addAction(CursorDiagnostics.ACTION_TEST_OVERLAY)
            addAction(CursorDiagnostics.ACTION_ARM_LIFECYCLE)
            addAction(CursorDiagnostics.ACTION_STOP_LIFECYCLE)
        }
        if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.TIRAMISU) registerReceiver(receiver,f,RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(receiver,f)
        scope.launch {
            dataStore.data.collect { preferences ->
                HandoffTrace.log("PREF enabled=${preferences[booleanPreferencesKey("enabled")]}")
                cfg = CursorConfig(
                    shape = CursorShape.entries.find { it.name == preferences[stringPreferencesKey("shape")] } ?: CursorShape.ARROW,
                    sizeDp = preferences[floatPreferencesKey("size")] ?: 32f,
                    fillColorArgb = preferences[intPreferencesKey("fill_color")] ?: CursorConfig().fillColorArgb,
                    borderColorArgb = preferences[intPreferencesKey("border_color")] ?: CursorConfig().borderColorArgb,
                    borderThicknessDp = preferences[floatPreferencesKey("border_thickness")] ?: 2f,
                    opacity = preferences[floatPreferencesKey("opacity")] ?: 1f,
                    isEnabled = preferences[booleanPreferencesKey("enabled")] ?: false
                )
                overlays.values.forEach { it.view.updateConfig(cfg) }
                updateTracking()
            }
        }
    }
    private fun updateTracking(retry: Boolean = false) {
        if (SamsungNativeCursor.available) {
            captureJob?.cancel()
            captureJob = null
            deviceRecovery?.cancel()
            deviceRecovery = null
            CursorDiagnostics.requestedSources = 0
            if (Build.VERSION.SDK_INT >= 34) applyCaptureSources(0)
            hideAll()
            stopGestures()
            return
        }
        if (Build.VERSION.SDK_INT < 34) {
            CursorRuntime.update("Mouse tracking requires Android 14 or newer")
            return
        }
        val wanted = wantsCapture()
        CursorDiagnostics.requestedSources = if (wanted) InputDevice.SOURCE_MOUSE else 0
        if (!wanted) {
            captureJob?.cancel()
            captureJob = null
            deviceRecovery?.cancel()
            deviceRecovery = null
            val mask = if (hasCaptured && parkingAllowed && !trackingFailed) parkedMask else 0
            var released = applyCaptureSources(mask)
            if (!released && mask != 0) {
                parkingAllowed = false
                released = applyCaptureSources(0)
            }
            resetEvidence()
            hideAll()
            stopGestures()
            CursorRuntime.update(when {
                !released -> "Could not release capture - disable CustomCursor in Accessibility settings"
                diagnosticMode -> "Mouse check running - capture paused"
                trackingFailed -> routingError ?: "Cursor paused - another touch gesture interrupted it. Tap Set Now to resume"
                else -> "Ready - tap Set Now"
            })
            return
        }
        if (appliedSources == InputDevice.SOURCE_MOUSE) {
            if (retry && lastMove == null && android.os.SystemClock.uptimeMillis() - maskChangedAt > 1200) {
                rearmCapture("explicit retry without movement", fullReset = true)
                return
            }
            if (lastMove == null) CursorRuntime.update("Cursor ready - move your mouse (not yet verified)")
            return
        }
        if (captureJob != null) return
        val fullReset = deviceChangedWhileReleased
        if (fullReset) {
            HandoffTrace.log("HANDOFF_RESET: mouse changed during release; dropping generic source mask to zero")
            if (!applyCaptureSources(0)) {
                failRouting("Cannot reset mouse capture")
                return
            }
            deviceChangedWhileReleased = false
        }
        CursorRuntime.update("Starting mouse capture")
        captureJob = scope.launch {
            // A zero-mask transition can rebuild the generic input feature in AOSP.
            // Give the system transaction time to settle before requesting mouse again.
            delay(if (fullReset || appliedSources == 0) 700L else 350L)
            captureJob = null
            if (!wantsCapture()) return@launch
            resetEvidence()
            if (!applyCaptureSources(InputDevice.SOURCE_MOUSE)) {
                failRouting("Cannot register mouse capture - tap Set Now to retry")
                return@launch
            }
            hasCaptured = true
            CursorRuntime.update("Cursor ready - move your mouse (not yet verified)")
        }
    }
    override fun onMotionEvent(event: MotionEvent) {
        CursorDiagnostics.record(event)
        HandoffTrace.sample("RAW", event, "epoch=$captureEpoch mask=$appliedSources")
        if (appliedSources == parkedMask) {
            if (event.eventTime <= maskChangedAt) {
                HandoffTrace.sample("STALE_PARK_EVENT", event)
                return
            }
            parkingAllowed = false
            failRouting("Unexpected motion in parked state - hard release used")
            return
        }
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE) || !wantsCapture() ||
            appliedSources != InputDevice.SOURCE_MOUSE) return
        lastCapturedMouseAt = event.eventTime
        firstNativeBypassAt = 0L
        val displayId = resolver.resolve(event)
        HandoffTrace.sample("ROUTED", event, "display=$displayId epoch=$captureEpoch")
        if (displayId == null || displays.getDisplay(displayId) == null) {
            transientRoute(event, "Mouse display unknown: $displayId")
            return
        }
        invalidRouteJob?.cancel()
        invalidRouteJob = null
        if (lastDeviceId != null && lastDeviceId != event.deviceId) {
            HandoffTrace.log("EVENT_DEVICE_SWITCH $lastDeviceId -> ${event.deviceId}")
            if (gestures?.inProgress == true) { failRouting("Device changed during gesture"); return }
            hideAll()
            stopGestures()
            resetEvidence()
        }
        lastDeviceId = event.deviceId
        val target = overlayFor(displayId)
        if (target == null) {
            failRouting("Cannot attach cursor to display - capture disabled. Tap Set Now to retry")
            return
        }
        if (activeDisplay != displayId) {
            if (gestures?.inProgress == true) {
                failRouting("Display changed during a gesture - capture disabled. Tap Set Now to resume")
                return
            }
            hideAll()
            stopGestures()
            activeDisplay = displayId
            gestures = MouseGestureController(this, displayId, target.context) {
                if (cfg.isEnabled && !diagnosticMode) trackingFailed = true
                updateTracking()
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT ||
            event.actionMasked == MotionEvent.ACTION_CANCEL) {
            target.view.hideCursor()
        } else {
            val position = Triple(displayId, event.rawX, event.rawY)
            val movement = event.actionMasked == MotionEvent.ACTION_HOVER_MOVE ||
                event.actionMasked == MotionEvent.ACTION_MOVE
            if (movement && event.rawX.isFinite() && event.rawY.isFinite() && position != lastMove) {
                lastMove = position
                CursorDiagnostics.acceptedMoves++
                target.view.moveTo(event.rawX, event.rawY, captureEpoch)
                CursorRuntime.pointerPosition = event.rawX to event.rawY
            } else target.view.moveTo(event.rawX, event.rawY)
        }
        gestures?.accept(event)
        if (trackingFailed) return
        hideJob?.cancel()
        hideJob = scope.launch {
            delay(3000)
            if (gestures?.inProgress != true) target.view.hideCursor()
        }
        // Tracking is confirmed only when a fresh movement has drawn.
    }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt(){HandoffTrace.log("INTERRUPT");hideAll()}
    override fun onDestroy(){
        HandoffTrace.log("DESTROY epoch=$captureEpoch mask=$appliedSources")
        CursorDiagnostics.connected = false
        if (::inputManager.isInitialized) inputManager.unregisterInputDeviceListener(deviceListener)
        reportJob?.cancel()
        captureJob?.cancel()
        captureJob = null
        if (Build.VERSION.SDK_INT >= 34) runCatching {
            serviceInfo?.let { it.setMotionEventSources(0); serviceInfo = it }
        }
        scope.cancel()
        if (::displays.isInitialized) displays.unregisterDisplayListener(displayListener)
        stopGestures()
        overlays.values.forEach { runCatching { it.wm.removeViewImmediate(it.view) } }
        overlays.clear(); overlay=null
        runCatching{unregisterReceiver(receiver)}
        if (!SamsungNativeCursor.available) CursorRuntime.update("Waiting for accessibility service")
        super.onDestroy()
    }
}
class CursorOverlayView(ctx: Context, private var cfg: CursorConfig,
    private val onMovementDrawn: (Long) -> Unit = {}
) : View(ctx) {
    private var cx=0f; private var cy=0f
    private var cursorVisible = false
    private var pendingEpoch: Long? = null
    private val fp=Paint(Paint.ANTI_ALIAS_FLAG)
    private val bp=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE}
    init{apply()}
    fun updateConfig(c: CursorConfig){cfg=c;apply();invalidate()}
    private fun apply(){fp.color=cfg.fillColorArgb;fp.alpha=(cfg.opacity*255).toInt();bp.color=cfg.borderColorArgb;bp.strokeWidth=cfg.borderThicknessDp*resources.displayMetrics.density}
    fun moveTo(screenX: Float, screenY: Float, epoch: Long? = null) {
        if (!screenX.isFinite() || !screenY.isFinite()) return
        val location = IntArray(2)
        getLocationOnScreen(location)
        cx = screenX - location[0]; cy = screenY - location[1]
        cursorVisible = true
        if (epoch != null) pendingEpoch = epoch
        invalidate()
    }
    fun hideCursor(){cursorVisible=false;pendingEpoch=null;invalidate()}
    override fun onDraw(canvas: Canvas) {
        if(!cursorVisible) return
        val s=cfg.sizeDp*resources.displayMetrics.density
        canvas.save()
        canvas.translate(-cfg.shape.hotspotX * s, -cfg.shape.hotspotY * s)
        when(cfg.shape){
            CursorShape.ARROW->{val p=Path().apply{moveTo(cx,cy);lineTo(cx,cy+s*.75f);lineTo(cx+s*.28f,cy+s*.55f);lineTo(cx+s*.44f,cy+s*.92f);lineTo(cx+s*.56f,cy+s*.88f);lineTo(cx+s*.4f,cy+s*.5f);lineTo(cx+s*.62f,cy+s*.5f);close()};canvas.drawPath(p,fp);canvas.drawPath(p,bp)}
            CursorShape.CIRCLE->{canvas.drawCircle(cx+s/2,cy+s/2,s/2,fp);canvas.drawCircle(cx+s/2,cy+s/2,s/2,bp)}
            CursorShape.CROSSHAIR->{val g=s*.15f;canvas.drawLine(cx-s/2,cy,cx-g,cy,fp);canvas.drawLine(cx+g,cy,cx+s/2,cy,fp);canvas.drawLine(cx,cy-s/2,cx,cy-g,fp);canvas.drawLine(cx,cy+g,cx,cy+s/2,fp);canvas.drawCircle(cx,cy,g,bp)}
            CursorShape.DIAMOND->{val p=Path().apply{moveTo(cx+s/2,cy);lineTo(cx+s,cy+s/2);lineTo(cx+s/2,cy+s);lineTo(cx,cy+s/2);close()};canvas.drawPath(p,fp);canvas.drawPath(p,bp)}
            CursorShape.STAR->{val p=Path();val ocx=cx+s/2;val ocy=cy+s/2;for(i in 0 until 10){val a=Math.PI/5*i-Math.PI/2;val r=if(i%2==0)s/2 else s/2*.4f;val x=ocx+r*cos(a).toFloat();val y=ocy+r*sin(a).toFloat();if(i==0)p.moveTo(x,y) else p.lineTo(x,y)};p.close();canvas.drawPath(p,fp);canvas.drawPath(p,bp)}
            CursorShape.HAND->{val p=Path().apply{moveTo(cx+s*.3f,cy+s*.4f);lineTo(cx+s*.3f,cy+s*.85f);lineTo(cx+s*.7f,cy+s*.85f);lineTo(cx+s*.7f,cy+s*.25f);lineTo(cx+s*.62f,cy+s*.25f);lineTo(cx+s*.62f,cy+s*.15f);lineTo(cx+s*.52f,cy+s*.15f);lineTo(cx+s*.52f,cy+s*.1f);lineTo(cx+s*.42f,cy+s*.1f);lineTo(cx+s*.42f,cy+s*.15f);lineTo(cx+s*.38f,cy+s*.15f);lineTo(cx+s*.38f,cy+s*.25f);lineTo(cx+s*.3f,cy+s*.25f);close()};canvas.drawPath(p,fp);canvas.drawPath(p,bp)}
        }
        canvas.restore()
        if (isAttachedToWindow && isShown && cx >= 0 && cy >= 0 && cx < width && cy < height) {
            pendingEpoch?.let(onMovementDrawn)
            pendingEpoch = null
        }
    }
}
