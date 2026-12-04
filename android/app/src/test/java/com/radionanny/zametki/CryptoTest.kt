package com.radionanny.zametki

import com.radionanny.zametki.util.Crypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CryptoTest {
    private val key = Crypto.randomBytes(32)

    @Test fun sealOpenRoundTrip() {
        val plain = "Привет, радионяня".toByteArray()
        assertArrayEquals(plain, Crypto.open(key, Crypto.seal(key, plain, byteArrayOf(1)), byteArrayOf(1)))
    }

    @Test fun wrongKeyOrAadFails() {
        val blob = Crypto.seal(key, "x".toByteArray(), byteArrayOf(1))
        assertNull(Crypto.open(Crypto.randomBytes(32), blob, byteArrayOf(1)))
        assertNull(Crypto.open(key, blob, byteArrayOf(2)))
    }

    @Test fun tamperedDataFails() {
        val blob = Crypto.seal(key, "secret".toByteArray())
        blob[blob.size - 1] = (blob[blob.size - 1].toInt() xor 1).toByte()
        assertNull(Crypto.open(key, blob))
    }

    @Test fun hkdfSeparatesLabelsAndIsDeterministic() {
        val s = Crypto.randomBytes(32)
        assertArrayEquals(Crypto.hkdf(s, "a"), Crypto.hkdf(s, "a"))
        assertNotEquals(Crypto.b64(Crypto.hkdf(s, "a")), Crypto.b64(Crypto.hkdf(s, "b")))
    }

    @Test fun hkdfRfc5869Style() {
        // Известный вектор HMAC-SHA256 для проверки примитива: HMAC("key", "The quick brown fox...")
        val mac = Crypto.hmacSha256("key".toByteArray(), "The quick brown fox jumps over the lazy dog".toByteArray())
        assertEquals("f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8", mac.joinToString("") { "%02x".format(it) })
    }

    @Test fun sasIsSymmetricAndSixDigits() {
        val k = Crypto.randomBytes(32)
        val a = Crypto.sas(k, "n1", "n2")
        assertEquals(a, Crypto.sas(k, "n2", "n1"))
        assertEquals(6, a.length)
    }
}
