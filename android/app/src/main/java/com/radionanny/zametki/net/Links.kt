package com.radionanny.zametki.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/**
 * Канал между устройствами для рукопожатия, сигналинга WebRTC и команд (в режиме готовности).
 * Содержимое всегда шифруется [SecureCodec]; сам канал — только транспорт.
 */
abstract class Link(val label: String, val viaServer: Boolean, val remoteKey: String, val codec: SecureCodec) {
    @Volatile var authed = false
    @Volatile var lastRx: Long = System.currentTimeMillis()
    abstract fun send(text: String): Boolean
    abstract fun close()
}

class TcpLink(
    private val socket: Socket,
    label: String,
    remoteKey: String,
    codec: SecureCodec
) : Link(label, false, remoteKey, codec) {
    private val out = socket.getOutputStream()
    @Volatile private var closed = false

    override fun send(text: String): Boolean = try {
        synchronized(out) {
            out.write((text + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
        }
        true
    } catch (_: Exception) {
        false
    }

    override fun close() {
        closed = true
        runCatching { socket.close() }
    }

    fun startReading(scope: CoroutineScope, onMessage: (Link, String) -> Unit, onClosed: (Link) -> Unit): Job =
        scope.launch(Dispatchers.IO) {
            try {
                val input = socket.getInputStream().buffered()
                while (isActive && !closed) {
                    val line = readLineBounded(input, MAX_LINE) ?: break
                    lastRx = System.currentTimeMillis()
                    onMessage(this@TcpLink, line)
                }
            } catch (_: Exception) {
                // обрыв сокета — обычная ситуация
            } finally {
                close()
                onClosed(this@TcpLink)
            }
        }

    fun setHandshakeTimeout(ms: Int) { runCatching { socket.soTimeout = ms } }

    companion object {
        const val MAX_LINE = 2 * 1024 * 1024

        /** Чтение строки с ограничением длины — защита от переполнения памяти чужим клиентом. */
        fun readLineBounded(input: InputStream, max: Int): String? {
            val buf = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
                if (b == '\n'.code) return buf.toString("UTF-8")
                buf.write(b)
                if (buf.size() > max) throw java.io.IOException("Слишком длинное сообщение")
            }
        }
    }
}

/** Приём входящих подключений по TCP. Любой, кто подключился, обязан пройти проверку ключом пары. */
class TcpListener(
    private val scope: CoroutineScope,
    private val port: Int,
    private val limiter: AttemptLimiter,
    private val onAccepted: (Socket) -> Unit
) {
    private var server: ServerSocket? = null
    private var job: Job? = null
    private val active = AtomicInteger(0)

    /** Возвращает null при успехе или текст ошибки. */
    fun start(): String? {
        return try {
            val s = ServerSocket()
            s.reuseAddress = true
            s.bind(InetSocketAddress(port))
            server = s
            job = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    val client = try { s.accept() } catch (_: Exception) { break }
                    val key = client.inetAddress?.hostAddress ?: "?"
                    if (limiter.isBlocked(key) || active.get() >= MAX_CONNECTIONS) {
                        runCatching { client.close() }
                        continue
                    }
                    active.incrementAndGet()
                    client.tcpNoDelay = true
                    client.keepAlive = true
                    onAccepted(client)
                }
            }
            null
        } catch (e: Exception) {
            "Не удалось открыть порт $port: ${e.message}"
        }
    }

    fun connectionClosed() { active.updateAndGet { maxOf(0, it - 1) } }

    fun stop() {
        job?.cancel()
        runCatching { server?.close() }
        server = null
    }

    companion object { const val MAX_CONNECTIONS = 4 }
}

object TcpDialer {
    suspend fun dial(host: String, port: Int, timeoutMs: Int = 5000): Socket? = withContext(Dispatchers.IO) {
        val s = Socket()
        try {
            s.tcpNoDelay = true
            s.keepAlive = true
            s.connect(InetSocketAddress(host, port), timeoutMs)
            s
        } catch (_: Exception) {
            runCatching { s.close() }
            null
        }
    }
}

/** Экспоненциальная задержка переподключения с ограничением числа попыток (без бесконечных циклов). */
object Backoff {
    fun delayMs(attempt: Int): Long = minOf(2_000L shl (attempt - 1).coerceIn(0, 4), 30_000L)

    suspend fun wait(attempt: Int) = delay(delayMs(attempt))
}
