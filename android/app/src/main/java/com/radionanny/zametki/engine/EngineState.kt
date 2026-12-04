package com.radionanny.zametki.engine

import com.radionanny.zametki.data.Role
import com.radionanny.zametki.rtc.Route

enum class LinkState(val title: String) {
    STOPPED("остановлено"),
    WAITING("ожидание соединения"),
    CONNECTING("подключение"),
    CONNECTED("подключено"),
    RECONNECTING("переподключение"),
    FAILED("ошибка соединения")
}

/** Состояние удалённого устройства, как оно само сообщило. */
data class PeerStatus(
    val streaming: Boolean = false,
    val micOk: Boolean = true,
    val recording: Boolean = false,
    val locationSharing: Boolean = false,
    val battery: Int = -1,
    val charging: Boolean = false,
    val permissionsOk: Boolean = true,
    val note: String = "",
    val receivedAt: Long = 0
)

/** Единое состояние радионяни для интерфейса и уведомления. */
data class EngineState(
    val running: Boolean = false,
    val role: Role? = null,
    val link: LinkState = LinkState.STOPPED,
    val linkDetail: String = "",
    val viaServer: Boolean = false,
    val route: Route = Route.NONE,
    val routeDetail: String = "",
    val streaming: Boolean = false,
    val micActive: Boolean = false,
    val recording: Boolean = false,
    val locationSharing: Boolean = false,
    val level: Float = 0f,
    val muted: Boolean = false,
    val sessionStart: Long = 0,
    val lastActivity: Long = 0,
    val peer: PeerStatus? = null,
    val location: LocationFix? = null,
    val error: String? = null,
    val rttMs: Int = -1,
    val lossPercent: Double = 0.0,
    val jitterMs: Int = 0,
    val bitrateKbps: Int = 0,
    val weakNetwork: Boolean = false,
    val pairSas: String? = null,
    val pairSasConfirmedByMe: Boolean = false,
    val pairMessage: String? = null,
    val commandStatus: String? = null,
    val netTransport: String = "",
    val reconnectAttempt: Int = 0,
    val maxAttempts: Int = 0,
    val serverState: String = "не настроен",
    val nsdFound: String? = null,
    val unexpectedStop: Boolean = false,
    val recordingsNote: String? = null,
    val micError: String? = null
)

/** Текст постоянного уведомления: отражает реальное состояние микрофона, записи и геолокации. */
fun foregroundText(s: EngineState): String = when (s.role) {
    Role.SENDER -> {
        if (s.streaming && s.micActive || s.streaming) buildString {
            append("Микрофон активен, передача звука")
            if (s.recording) append(", идёт запись")
            if (s.locationSharing) append(", передаётся местоположение")
            if (s.route == Route.RELAY) append(" (через TURN-сервер)")
        } else buildString {
            append("Режим готовности: микрофон не используется, ожидание команды")
            if (s.recording) append(", идёт запись")
            if (s.locationSharing) append("; передаётся местоположение")
            append(" · ").append(s.link.title)
        }
    }
    Role.RECEIVER -> if (s.streaming) "Приём звука с детского устройства" + (if (s.route == Route.RELAY) " (через TURN-сервер)" else "")
    else "Родитель: ${s.link.title}"
    null -> "Заметки плюс"
}
