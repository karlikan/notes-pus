package com.radionanny.zametki.net

import com.radionanny.zametki.util.Crypto
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class IceConfig(
    val stunUrls: List<String>,
    val turnUrls: List<String>,
    val username: String,
    val credential: String
)

object ServerUrl {
    /** Приводит ввод пользователя к виду wss://host[:port]; открытый ws:// не допускается. */
    fun normalize(input: String): String? {
        var s = input.trim().trimEnd('/')
        if (s.isEmpty()) return null
        if (s.startsWith("https://")) s = "wss://" + s.removePrefix("https://")
        else if (s.startsWith("http://") || s.startsWith("ws://")) return null
        else if (!s.startsWith("wss://")) s = "wss://$s"
        return if (s.length > 8) s else null
    }

    fun httpBase(wss: String) = "https://" + wss.removePrefix("wss://")
}

/** WebSocket-канал через собственный signaling-сервер (TLS). Сервер ретранслирует только шифртекст. */
class WsLink(
    private val ws: WebSocket,
    label: String,
    codec: SecureCodec
) : Link(label, true, "ws", codec) {
    override fun send(text: String): Boolean = ws.send(JSONObject().put("t", "relay").put("d", text).toString())
    override fun close() { ws.close(1000, "bye") }
}

class SignalingClient(
    private val serverWss: String,
    private val pairId: String,
    private val roomToken: String,
    private val deviceId: String,
    private val codec: SecureCodec,
    private val listener: Listener
) {
    interface Listener {
        fun onJoined(link: Link, peersPresent: Int)
        fun onPeerState(link: Link, up: Boolean)
        fun onIce(config: IceConfig)
        fun onMessage(link: Link, text: String)
        fun onClosed(link: Link, reason: String)
    }

    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private var socket: WebSocket? = null
    @Volatile private var link: WsLink? = null

    fun connect() {
        val req = Request.Builder().url("$serverWss/ws").build()
        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val l = WsLink(webSocket, "через сервер ${serverWss.removePrefix("wss://")}", codec)
                link = l
                webSocket.send(
                    JSONObject().put("t", "join").put("room", pairId).put("token", roomToken)
                        .put("dev", Crypto.sha256(deviceId.toByteArray()).take(6).joinToString("") { "%02x".format(it) })
                        .toString()
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val l = link ?: return
                val j = try { JSONObject(text) } catch (_: Exception) { return }
                when (j.optString("t")) {
                    "joined" -> {
                        j.optJSONObject("ice")?.let { listener.onIce(parseIce(it)) }
                        listener.onJoined(l, j.optInt("peers", 0))
                    }
                    "peer" -> listener.onPeerState(l, j.optString("state") == "up")
                    "relay" -> { l.lastRx = System.currentTimeMillis(); listener.onMessage(l, j.optString("d")) }
                    "err" -> { listener.onClosed(l, j.optString("msg", "Ошибка сервера")); webSocket.close(1000, null) }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                link?.let { listener.onClosed(it, "Соединение с сервером закрыто") }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val l = link ?: WsLink(webSocket, "сервер", codec)
                listener.onClosed(l, describe(t, response))
            }
        })
    }

    fun close() {
        socket?.close(1000, "bye")
        socket = null
        client.dispatcher.executorService.shutdown()
    }

    private fun parseIce(j: JSONObject): IceConfig {
        fun list(name: String) = j.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        return IceConfig(list("stun"), list("turn"), j.optString("username"), j.optString("credential"))
    }

    private fun describe(t: Throwable, r: Response?): String = when {
        r != null -> "Сервер ответил ${r.code}"
        t is javax.net.ssl.SSLException -> "Ошибка TLS при подключении к серверу: ${t.message}"
        t is java.net.UnknownHostException -> "Адрес сервера не найден (проверьте интернет и адрес)"
        t is java.net.SocketTimeoutException -> "Сервер не отвечает (тайм-аут)"
        else -> "Не удалось подключиться к серверу: ${t.message}"
    }
}
