package com.radionanny.zametki.security

import android.content.Context
import com.radionanny.zametki.util.Crypto

/** Хранилище секретов «ключ → строка». Значения всегда шифруются. */
interface SecureKv {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
}

class AndroidSecureKv(context: Context, private val box: SecretBox = KeystoreBox()) : SecureKv {
    private val prefs = context.getSharedPreferences("zp_secure", Context.MODE_PRIVATE)

    override fun get(key: String): String? {
        val raw = prefs.getString(key, null) ?: return null
        return try {
            String(box.decrypt(Crypto.fromB64(raw)), Charsets.UTF_8)
        } catch (_: Exception) {
            // Ключ Keystore потерян (например, после сброса защиты экрана): данные считаются недействительными.
            prefs.edit().remove(key).apply()
            null
        }
    }

    override fun put(key: String, value: String) {
        prefs.edit().putString(key, Crypto.b64(box.encrypt(value.toByteArray(Charsets.UTF_8)))).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}
