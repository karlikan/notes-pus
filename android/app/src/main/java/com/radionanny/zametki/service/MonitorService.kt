package com.radionanny.zametki.service

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.radionanny.zametki.data.Role
import com.radionanny.zametki.engine.Notifier
import com.radionanny.zametki.engine.foregroundText
import com.radionanny.zametki.graph
import com.radionanny.zametki.pairing.PairState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground Service. Запускается только после явного действия пользователя, пока приложение на переднем плане.
 * Детская: тип microphone (+location, если разрешена геолокация). Родитель: тип mediaPlayback.
 * START_NOT_STICKY: система не перезапускает сервис из фона (Android 14+ запрещает это для микрофона) —
 * вместо этого при следующем запуске пользователю показывается честное сообщение.
 */
class MonitorService : Service() {
    private var scope: CoroutineScope? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @android.annotation.SuppressLint("InlinedApi") // на API < 29 тип сервиса игнорируется системой
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val g = graph
        val pair = g.pairStore.pair.value
        if (pair == null || pair.state != PairState.TRUSTED) {
            stopSelf(); return START_NOT_STICKY
        }
        val sender = pair.selfRole == Role.SENDER
        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (sender && !micOk) {
            g.notifier.event(Notifier.ID_LINK, "Нет доступа к микрофону", "Разрешите микрофон в настройках Android и запустите радионяню снова")
            stopSelf(); return START_NOT_STICKY
        }
        var type = if (sender) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        val locOk = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (sender && locOk) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        try {
            ServiceCompat.startForeground(this, Notifier.ID_SERVICE, g.notifier.foreground(foregroundText(g.engine.state.value)), type)
        } catch (e: Exception) {
            // Например, ForegroundServiceStartNotAllowedException при запуске из фона или SecurityException.
            g.notifier.event(Notifier.ID_LINK, "Не удалось запустить радионяню", "Android запретил запуск: ${e.message}. Откройте приложение и запустите заново.")
            stopSelf(); return START_NOT_STICKY
        }
        running = true
        acquireLocks()
        g.engine.start(fromService = true)
        scope?.cancel()
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope = s
        s.launch {
            g.engine.state.map { foregroundText(it) }.distinctUntilChanged().collect { g.notifier.updateForeground(it) }
        }
        return START_NOT_STICKY
    }

    private fun acquireLocks() {
        if (wake == null) {
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zametki:monitor").apply { acquire(24 * 60 * 60 * 1000L) }
        }
        if (wifi == null) {
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(wifiMode(), "zametki:monitor").apply { acquire() }
        }
    }

    @Suppress("DEPRECATION")
    private fun wifiMode(): Int =
        if (android.os.Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF

    override fun onDestroy() {
        running = false
        scope?.cancel()
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        runCatching { wifi?.takeIf { it.isHeld }?.release() }
        wake = null; wifi = null
        graph.engine.stop(byUser = true)
        super.onDestroy()
    }

    companion object {
        @Volatile var running = false
            private set

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, MonitorService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MonitorService::class.java))
        }
    }
}
