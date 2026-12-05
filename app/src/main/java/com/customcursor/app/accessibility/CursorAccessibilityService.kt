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
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {
            if (activeDisplay == displayId) failRouting("Display disconnected - tap Set Now to resume")
            overlays.remove(displayId)?.let { runCatching { it.wm.removeViewImmediate(it.view) } }
        }
    }

    private fun failRouting(message: String) {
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
            val view = CursorOverlayView(context, cfg)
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
            when (i.action) {
                CursorDiagnostics.ACTION_BEGIN -> {
                    CursorDiagnostics.sourcesBeforeCheck = if (Build.VERSION.SDK_INT >= 34) serviceInfo?.motionEventSources ?: -1 else -1
                    diagnosticMode = true
                    updateTracking()
                    return
                }
                CursorDiagnostics.ACTION_END -> { diagnosticMode = false; overlayTest?.cancel(); updateTracking(); return }
                CursorDiagnostics.ACTION_TEST_OVERLAY -> {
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
                updateTracking()
            }
        }
    }
    override fun onServiceConnected() {
        super.onServiceConnected()
        CursorDiagnostics.connected = true
        displays = getSystemService(DisplayManager::class.java)
        resolver = MotionDisplayResolver(getSystemService(InputManager::class.java))
        displays.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        overlay = overlayFor(Display.DEFAULT_DISPLAY)?.view
        val f=IntentFilter(CursorOverlayService.ACTION_UPDATE_CONFIG).apply {
            addAction(CursorDiagnostics.ACTION_BEGIN)
            addAction(CursorDiagnostics.ACTION_END)
            addAction(CursorDiagnostics.ACTION_TEST_OVERLAY)
        }
        if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.TIRAMISU) registerReceiver(receiver,f,RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(receiver,f)
        scope.launch {
            dataStore.data.collect { preferences ->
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
    private fun updateTracking() {
        if (Build.VERSION.SDK_INT < 34) {
            CursorRuntime.update("Mouse tracking requires Android 14 or newer")
            return
        }
        val info = serviceInfo ?: return
        val sources = if (cfg.isEnabled && !trackingFailed && !diagnosticMode) InputDevice.SOURCE_MOUSE else 0
        if (!diagnosticMode) CursorDiagnostics.requestedSources = sources
        info.setMotionEventSources(sources)
        serviceInfo = info
        if (!cfg.isEnabled || trackingFailed || diagnosticMode) { hideAll(); stopGestures() }
        CursorRuntime.update(when {
            diagnosticMode -> "Mouse check running - capture paused"
            trackingFailed -> routingError ?: "Cursor paused - another touch gesture interrupted it. Tap Set Now to resume"
            !cfg.isEnabled -> "Ready - tap Set Now"
            else -> "Cursor ready - move your mouse"
        })
    }
    override fun onMotionEvent(event: MotionEvent) {
        CursorDiagnostics.record(event)
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE) || !cfg.isEnabled || trackingFailed || diagnosticMode) return
        val displayId = resolver.resolve(event)
        if (displayId == null || displays.getDisplay(displayId) == null) {
            failRouting("Mouse display unknown - capture disabled. Tap Set Now to retry")
            return
        }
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
            target.view.moveTo(event.rawX, event.rawY)
        }
        CursorRuntime.pointerPosition = event.rawX to event.rawY
        gestures?.accept(event)
        if (trackingFailed) return
        hideJob?.cancel()
        hideJob = scope.launch {
            delay(3000)
            if (gestures?.inProgress != true) target.view.hideCursor()
        }
        CursorRuntime.update("Cursor tracking")
    }
    override fun onAccessibilityEvent(e: AccessibilityEvent?){}
    override fun onInterrupt(){hideAll()}
    override fun onDestroy(){
        CursorDiagnostics.connected = false
        if (Build.VERSION.SDK_INT >= 34) runCatching {
            serviceInfo?.let { it.setMotionEventSources(0); serviceInfo = it }
        }
        scope.cancel()
        if (::displays.isInitialized) displays.unregisterDisplayListener(displayListener)
        stopGestures()
        overlays.values.forEach { runCatching { it.wm.removeViewImmediate(it.view) } }
        overlays.clear(); overlay=null
        runCatching{unregisterReceiver(receiver)}
        CursorRuntime.update("Waiting for accessibility service")
        super.onDestroy()
    }
}
class CursorOverlayView(ctx: Context, private var cfg: CursorConfig) : View(ctx) {
    private var cx=-999f; private var cy=-999f
    private val fp=Paint(Paint.ANTI_ALIAS_FLAG)
    private val bp=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE}
    init{apply()}
    fun updateConfig(c: CursorConfig){cfg=c;apply();invalidate()}
    private fun apply(){fp.color=cfg.fillColorArgb;fp.alpha=(cfg.opacity*255).toInt();bp.color=cfg.borderColorArgb;bp.strokeWidth=cfg.borderThicknessDp*resources.displayMetrics.density}
    fun moveTo(screenX: Float, screenY: Float) {
        if (!screenX.isFinite() || !screenY.isFinite()) return
        val location = IntArray(2)
        getLocationOnScreen(location)
        cx = screenX - location[0]; cy = screenY - location[1]
        invalidate()
    }
    fun hideCursor(){cx=-999f;cy=-999f;invalidate()}
    override fun onDraw(canvas: Canvas) {
        if(cx<0) return
        val s=cfg.sizeDp*resources.displayMetrics.density
        when(cfg.shape){
            CursorShape.ARROW->{val p=Path().apply{moveTo(cx,cy);lineTo(cx,cy+s*.75f);lineTo(cx+s*.28f,cy+s*.55f);lineTo(cx+s*.44f,cy+s*.92f);lineTo(cx+s*.56f,cy+s*.88f);lineTo(cx+s*.4f,cy+s*.5f);lineTo(cx+s*.62f,cy+s*.5f);close()};canvas.drawPath(p,fp);canvas.drawPath(p,bp)}
            CursorShape.CIRCLE->{canvas.drawCircle(cx+s/2,cy+s/2,s/2,fp);canvas.drawCircle(cx+s/2,cy+s/2,s/2,bp)}
            CursorShape.CROSSHAIR->{val g=s*.15f;canvas.drawLine(cx-s/2,cy,cx-g,cy,fp);canvas.drawLine(cx+g,cy,cx+s/2,cy,fp);canvas.drawLine(cx,cy-s/2,cx,cy-g,fp);canvas.drawLine(cx,cy+g,cx,cy+s/2,fp);canvas.drawCircle(cx,cy,g,bp)}
            CursorShape.DIAMOND->{val p=Path().apply{moveTo(cx+s/2,cy);lineTo(cx+s,cy+s/2);lineTo(cx+s/2,cy+s);lineTo(cx,cy+s/2);close()};canvas.drawPath(p,fp);canvas.drawPath(p,bp)}
            CursorShape.STAR->{val p=Path();val ocx=cx+s/2;val ocy=cy+s/2;for(i in 0 until 10){val a=Math.PI/5*i-Math.PI/2;val r=if(i%2==0)s/2 else s/2*.4f;val x=ocx+r*cos(a).toFloat();val y=ocy+r*sin(a).toFloat();if(i==0)p.moveTo(x,y) else p.lineTo(x,y)};p.close();canvas.drawPath(p,fp);canvas.drawPath(p,bp)}
            CursorShape.HAND->{val p=Path().apply{moveTo(cx+s*.3f,cy+s*.4f);lineTo(cx+s*.3f,cy+s*.85f);lineTo(cx+s*.7f,cy+s*.85f);lineTo(cx+s*.7f,cy+s*.25f);lineTo(cx+s*.62f,cy+s*.25f);lineTo(cx+s*.62f,cy+s*.15f);lineTo(cx+s*.52f,cy+s*.15f);lineTo(cx+s*.52f,cy+s*.1f);lineTo(cx+s*.42f,cy+s*.1f);lineTo(cx+s*.42f,cy+s*.15f);lineTo(cx+s*.38f,cy+s*.15f);lineTo(cx+s*.38f,cy+s*.25f);lineTo(cx+s*.3f,cy+s*.25f);close()};canvas.drawPath(p,fp);canvas.drawPath(p,bp)}
        }
    }
}
