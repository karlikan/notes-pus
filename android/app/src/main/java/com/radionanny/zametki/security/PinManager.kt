package com.radionanny.zametki.security

import com.radionanny.zametki.util.Crypto
import org.json.JSONObject
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * PIN-код: в памяти и на диске в открытом виде не хранится. Хранится соль и PBKDF2-хеш
 * (внутри зашифрованного SecureKv). После серии неверных вводов включается временная блокировка.
 */
class PinManager(
    private val kv: SecureKv,
    private val now: () -> Long = System::currentTimeMillis,
    private val iterations: Int = 120_000
) {
    sealed class Result {
        data object Ok : Result()
        data class Wrong(val attemptsBeforeLock: Int) : Result()
        data class Locked(val untilMs: Long) : Result()
        data object NotSet : Result()
    }

    fun isSet(): Boolean = kv.get(KEY) != null

    fun lockedUntil(): Long {
        val until = load()?.optLong("lock", 0L) ?: 0L
        return if (until > now()) until else 0L
    }

    fun setPin(pin: String) {
        require(isValidFormat(pin)) { "PIN должен состоять из 4–8 цифр" }
        val salt = Crypto.randomBytes(16)
        store(salt, hash(pin, salt, iterations), iterations, 0, 0L)
    }

    fun verify(pin: String): Result {
        val rec = load() ?: return Result.NotSet
        val lock = rec.optLong("lock", 0L)
        if (lock > now()) return Result.Locked(lock)
        val salt = Crypto.fromB64(rec.getString("salt"))
        val iter = rec.getInt("iter")
        val expected = Crypto.fromB64(rec.getString("hash"))
        val ok = Crypto.constantTimeEquals(expected, hash(pin, salt, iter))
        if (ok) {
            store(salt, expected, iter, 0, 0L)
            return Result.Ok
        }
        val fails = rec.optInt("fails", 0) + 1
        var newLock = 0L
        if (fails >= MAX_FAILS) {
            // 30 с, затем удвоение за каждую следующую ошибку, максимум 15 минут.
            val steps = (fails - MAX_FAILS).coerceAtMost(5)
            newLock = now() + minOf(30_000L shl steps, 15 * 60_000L)
        }
        store(salt, expected, iter, fails, newLock)
        return if (newLock > 0) Result.Locked(newLock) else Result.Wrong(MAX_FAILS - fails)
    }

    fun changePin(old: String, new: String): Result {
        val r = verify(old)
        if (r is Result.Ok) setPin(new)
        return r
    }

    private fun hash(pin: String, salt: ByteArray, iter: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iter, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun load(): JSONObject? = kv.get(KEY)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun store(salt: ByteArray, hash: ByteArray, iter: Int, fails: Int, lock: Long) {
        kv.put(
            KEY,
            JSONObject().put("salt", Crypto.b64(salt)).put("hash", Crypto.b64(hash))
                .put("iter", iter).put("fails", fails).put("lock", lock).toString()
        )
    }

    companion object {
        private const val KEY = "pin_record"
        const val MAX_FAILS = 5
        fun isValidFormat(pin: String) = pin.length in 4..8 && pin.all { it.isDigit() }
    }
}
