package com.radionanny.zametki.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.radionanny.zametki.engine.Notifier
import com.radionanny.zametki.graph

/**
 * После перезагрузки микрофон автоматически НЕ запускается (Android это запрещает и это было бы скрытой записью).
 * Если радионяня работала до перезагрузки, пользователь получает заметное уведомление с просьбой запустить её вручную.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val g = context.graph
        if (g.engine.hasUnexpectedStopNotice()) {
            g.notifier.event(
                Notifier.ID_BOOT, "Радионяня остановлена",
                "Устройство перезагрузилось. Откройте приложение и запустите радионяню заново."
            )
        }
    }
}
