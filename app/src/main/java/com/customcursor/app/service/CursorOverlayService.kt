package com.customcursor.app.service
import android.app.*
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.customcursor.app.MainActivity
import com.customcursor.app.accessibility.CursorRuntime
import com.customcursor.app.accessibility.SamsungNativeCursor
import com.customcursor.app.accessibility.NativeDisplaySizing
import com.customcursor.app.model.CursorConfig
import com.customcursor.app.model.CursorShape
import com.customcursor.app.viewmodel.dataStore
import androidx.datastore.preferences.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
class CursorOverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val displaySizing by lazy { NativeDisplaySizing(this) }
    companion object {
        const val CHANNEL_ID="cursor_overlay_channel"; const val NOTIF_ID=1001
        const val ACTION_UPDATE_CONFIG="com.customcursor.app.ACTION_UPDATE_CONFIG"
        const val EXTRA_CONFIG_SHAPE="shape"; const val EXTRA_CONFIG_SIZE="size"
        const val EXTRA_FILL_COLOR="fill_color"; const val EXTRA_BORDER_COLOR="border_color"
        const val EXTRA_BORDER_THICK="border_thick"; const val EXTRA_OPACITY="opacity"
    }
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT>=Build.VERSION_CODES.O) {
            val ch=NotificationChannel(CHANNEL_ID,"Custom Cursor Overlay",NotificationManager.IMPORTANCE_MIN).apply{setShowBadge(false)}
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        startForeground(NOTIF_ID, NotificationCompat.Builder(this,CHANNEL_ID)
            .setContentTitle("CustomCursor")
            .setContentText(if (SamsungNativeCursor.available) "System pointer customization" else "Open CustomCursor to check tracking status")
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentIntent(PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true).setSilent(true).setPriority(NotificationCompat.PRIORITY_MIN).build())
        if (SamsungNativeCursor.available) scope.launch {
            dataStore.data.collect { p ->
                if (p[booleanPreferencesKey("enabled")] != true) {
                    SamsungNativeCursor.clear(force = true)
                    CursorRuntime.update("Native pointer stopped")
                    stopSelf()
                    return@collect
                }
                val defaults = CursorConfig()
                val config = defaults.copy(
                    shape = CursorShape.entries.find { it.name == p[stringPreferencesKey("shape")] } ?: defaults.shape,
                    sizeDp = p[floatPreferencesKey("size")] ?: defaults.sizeDp,
                    fillColorArgb = p[intPreferencesKey("fill_color")] ?: defaults.fillColorArgb,
                    borderColorArgb = p[intPreferencesKey("border_color")] ?: defaults.borderColorArgb,
                    borderThicknessDp = p[floatPreferencesKey("border_thickness")] ?: defaults.borderThicknessDp,
                    opacity = p[floatPreferencesKey("opacity")] ?: defaults.opacity,
                    isEnabled = true,
                    externalScale = p[floatPreferencesKey("external_scale")] ?: 1f)
                SamsungNativeCursor.apply(this@CursorOverlayService, config).fold(
                    onSuccess = { CursorRuntime.update("Native pointer configured - normal mouse controls preserved") },
                    onFailure = { CursorRuntime.update("Could not apply native pointer: ${it.cause?.message ?: it.message}") })
                displaySizing.start(scope)
            }
        }
    }
    override fun onStartCommand(i: Intent?, f: Int, s: Int): Int {
        if (SamsungNativeCursor.available) displaySizing.start(scope)
        return START_STICKY
    }
    override fun onBind(i: Intent?): IBinder?=null
    override fun onDestroy() {
        scope.cancel()
        if (SamsungNativeCursor.available) SamsungNativeCursor.clear()
        super.onDestroy()
    }
}
