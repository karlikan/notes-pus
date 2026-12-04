package com.radionanny.zametki.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat

data class LocationFix(val lat: Double, val lon: Double, val accuracy: Float, val ts: Long, val provider: String)

/** Определение координат средствами Android (GPS, сеть Wi-Fi/мобильная) — без сервисов Google. */
class LocationSharer(private val context: Context) {
    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private var listener: LocationListener? = null
    private var last: LocationFix? = null
    private var intervalMs = 30_000L

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun isActive() = listener != null

    /** Возвращает null при успехе или понятное описание проблемы. */
    @SuppressLint("MissingPermission")
    fun start(intervalSec: Int, onFix: (LocationFix) -> Unit): String? {
        if (!hasPermission()) return "Нет разрешения на геолокацию на устройстве «Детская»."
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) return "Геолокация выключена в настройках Android на устройстве «Детская»."
        stop()
        intervalMs = intervalSec.coerceIn(5, 3600) * 1000L
        last = null
        val l = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                val fix = LocationFix(location.latitude, location.longitude, location.accuracy, System.currentTimeMillis(), location.provider ?: "?")
                if (isBetter(fix)) { last = fix; onFix(fix) }
            }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        return try {
            providers.forEach { lm.requestLocationUpdates(it, intervalMs, 0f, l, Looper.getMainLooper()) }
            listener = l
            providers.firstNotNullOfOrNull { lm.getLastKnownLocation(it) }?.let { l.onLocationChanged(it) }
            null
        } catch (e: SecurityException) {
            "Система запретила доступ к геолокации: ${e.message}"
        }
    }

    // Не заменяем свежую точную GPS-координату менее точной сетевой.
    private fun isBetter(f: LocationFix): Boolean {
        val p = last ?: return true
        val age = f.ts - p.ts
        return age > intervalMs * 2 || f.accuracy <= p.accuracy || f.provider == p.provider
    }

    fun stop() {
        listener?.let { runCatching { lm.removeUpdates(it) } }
        listener = null
    }
}
