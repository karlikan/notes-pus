package com.radionanny.zametki.util

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Криптографические примитивы приложения. Все ключи создаются локально на устройствах:
 * общий секрет пары (32 байта) генерируется на первом телефоне и передаётся на второй через QR/текст,
 * а рабочие ключи выводятся из него через HKDF-SHA256 с разными метками (разделение ключей).
 */
object Crypto {
    private val random = SecureRandom()
    private const val GCM_TAG_BITS = 128
    private const val IV_LEN = 12

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    fun randomId(bytes: Int = 16): String = b64(randomBytes(bytes))

    fun b64(data: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(data)

    fun fromB64(s: String): ByteArray = Base64.getUrlDecoder().decode(s)

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** HKDF-SHA256 (RFC 5869), соль — нули; длина вывода до 32 байт (один блок expand). */
    fun hkdf(secret: ByteArray, info: String, length: Int = 32): ByteArray {
        require(length in 1..32)
        val prk = hmacSha256(ByteArray(32), secret)
        val t1 = hmacSha256(prk, info.toByteArray(Charsets.UTF_8) + byteArrayOf(1))
        return t1.copyOf(length)
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    /** AES-256-GCM. Результат: IV(12) || шифртекст+тег. */
    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        val iv = randomBytes(IV_LEN)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return iv + cipher.doFinal(plain)
    }

    /** Возвращает null, если ключ неверен или данные изменены. */
    fun open(key: ByteArray, blob: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray? {
        if (blob.size < IV_LEN + 16) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, blob.copyOfRange(0, IV_LEN))
            )
            cipher.updateAAD(aad)
            cipher.doFinal(blob, IV_LEN, blob.size - IV_LEN)
        } catch (_: Exception) {
            null
        }
    }

    /** Шестизначный код сверки (SAS) из двух случайных значений рукопожатия. */
    fun sas(key: ByteArray, nonceA: String, nonceB: String): String {
        val (x, y) = if (nonceA <= nonceB) nonceA to nonceB else nonceB to nonceA
        val h = hmacSha256(key, "$x|$y".toByteArray(Charsets.UTF_8))
        val n = ((h[0].toInt() and 0x7f) shl 24) or ((h[1].toInt() and 0xff) shl 16) or
            ((h[2].toInt() and 0xff) shl 8) or (h[3].toInt() and 0xff)
        return (n % 1_000_000).toString().padStart(6, '0')
    }
}
