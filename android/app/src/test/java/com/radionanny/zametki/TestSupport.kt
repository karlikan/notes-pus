package com.radionanny.zametki

import com.radionanny.zametki.security.SecureKv

class InMemoryKv : SecureKv {
    private val m = HashMap<String, String>()
    override fun get(key: String) = m[key]
    override fun put(key: String, value: String) { m[key] = value }
    override fun remove(key: String) { m.remove(key) }
}

class FakeClock(var t: Long = 1_000_000L) : () -> Long {
    override fun invoke() = t
}
