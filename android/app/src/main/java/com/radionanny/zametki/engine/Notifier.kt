package com.radionanny.zametki.engine

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.radionanny.zametki.MainActivity
import com.radionanny.zametki.R

/** Системные уведомления. Уведомление радионяни ведёт на экран PIN-кода, а не прямо в панель. */
class Notifier(private val context: Context) {
    private val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "Работа радионяни", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Постоянное уведомление, пока работает микрофон или приём звука"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_EVENTS, "События радионяни", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Потеря и восстановление связи, низкий заряд, ошибки"
            }
        )
    }

    private fun openIntent(): PendingIntent {
        val i = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_FROM_NOTIFICATION, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun foreground(text: String): Notification =
        NotificationCompat.Builder(context, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Заметки плюс")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent())
            .build()

    fun updateForeground(text: String) = post(ID_SERVICE, foreground(text))

    fun event(id: Int, title: String, text: String) {
        post(
            id,
            NotificationCompat.Builder(context, CH_EVENTS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openIntent())
                .build()
        )
    }

    /** Отдельное заметное уведомление, пока ведётся запись звука. */
    fun recording(on: Boolean) {
        if (!on) { nm.cancel(ID_RECORDING); return }
        post(
            ID_RECORDING,
            NotificationCompat.Builder(context, CH_SERVICE)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Заметки плюс — идёт запись звука")
                .setContentText("Микрофон записывается по команде родительского устройства")
                .setOngoing(true)
                .setContentIntent(openIntent())
                .build()
        )
    }

    private fun post(id: Int, n: Notification) {
        if (Build_SDK_33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        nm.notify(id, n)
    }

    private val Build_SDK_33 get() = android.os.Build.VERSION.SDK_INT >= 33

    companion object {
        const val CH_SERVICE = "monitor_service"
        const val CH_EVENTS = "monitor_events"
        const val ID_SERVICE = 1001
        const val ID_RECORDING = 1002
        const val ID_LINK = 1003
        const val ID_BATTERY = 1004
        const val ID_BOOT = 1005
    }
}
