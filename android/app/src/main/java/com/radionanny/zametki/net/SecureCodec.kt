package com.radionanny.zametki.net

import com.radionanny.zametki.util.Crypto
import org.json.JSONObject

/**
 * Шифрованный конверт для всех сообщений между устройствами (и для сигналинга, и для команд).
 * AES-256-GCM, ключ выводится из секрета пары; в AAD — идентификатор пары.
 * Внутри — JSON с уникальным id и временной меткой: защита от повтора и устаревших сообщений.
 * Сервер сигналинга видит только непрозрачный шифртекст.
 */
class SecureCodec(
    private val key: ByteArray,
    private val aad: ByteArray,
    private val now: () -> Long = System::currentTimeMillis,
    private val maxSkewMs: Long = 10 * 60_000L
) {
    sealed class Decoded {
        data class Ok(val msg: JSONObject) : Decoded()
        data object Invalid : Decoded()
        data object Replay : Decoded()
        data object Stale : Decoded()
    }

    private val seen = LinkedHashSet<String>()

    fun encode(msg: JSONObject): String {
        msg.put("id", msg.optString("id").ifEmpty { Crypto.randomId(12) })
        msg.put("ts", now())
        val sealed = Crypto.seal(key, msg.toString().toByteArray(Charsets.UTF_8), aad)
        return JSONObject().put("v", 1).put("d", Crypto.b64(sealed)).toString()
    }

    fun decode(text: String): Decoded {
        val plain = try {
            val d = JSONObject(text).getString("d")
            Crypto.open(key, Crypto.fromB64(d), aad)
        } catch (_: Exception) {
            null
        } ?: return Decoded.Invalid
        val msg = try { JSONObject(String(plain, Charsets.UTF_8)) } catch (_: Exception) { return Decoded.Invalid }
        val ts = msg.optLong("ts", 0)
        if (kotlin.math.abs(now() - ts) > maxSkewMs) return Decoded.Stale
        val id = msg.optString("id")
        if (id.isEmpty()) return Decoded.Invalid
        synchronized(seen) {
            if (!seen.add(id)) return Decoded.Replay
            if (seen.size > 2048) seen.remove(seen.first())
        }
        return Decoded.Ok(msg)
    }
}
