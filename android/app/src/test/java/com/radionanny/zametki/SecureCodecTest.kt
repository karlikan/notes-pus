package com.radionanny.zametki

import com.radionanny.zametki.net.SecureCodec
import com.radionanny.zametki.util.Crypto
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecureCodecTest {
    private val key = Crypto.randomBytes(32)
    private val aad = "pair".toByteArray()
    private val clock = FakeClock()

    @Test fun roundTrip() {
        val c = SecureCodec(key, aad, clock)
        val text = c.encode(JSONObject().put("type", "cmd").put("name", "START_STREAM"))
        assertFalse(text.contains("START_STREAM"))
        val d = SecureCodec(key, aad, clock).decode(text)
        assertTrue(d is SecureCodec.Decoded.Ok)
        assertEquals("START_STREAM", (d as SecureCodec.Decoded.Ok).msg.getString("name"))
    }

    @Test fun replayIsRejected() {
        val text = SecureCodec(key, aad, clock).encode(JSONObject().put("type", "x"))
        val rx = SecureCodec(key, aad, clock)
        assertTrue(rx.decode(text) is SecureCodec.Decoded.Ok)
        assertEquals(SecureCodec.Decoded.Replay, rx.decode(text))
    }

    @Test fun staleMessageIsRejected() {
        val text = SecureCodec(key, aad, clock).encode(JSONObject().put("type", "x"))
        clock.t += 11 * 60_000
        assertEquals(SecureCodec.Decoded.Stale, SecureCodec(key, aad, clock).decode(text))
    }

    @Test fun foreignKeyIsInvalid() {
        val text = SecureCodec(Crypto.randomBytes(32), aad, clock).encode(JSONObject().put("type", "x"))
        assertEquals(SecureCodec.Decoded.Invalid, SecureCodec(key, aad, clock).decode(text))
    }

    @Test fun garbageIsInvalid() {
        assertEquals(SecureCodec.Decoded.Invalid, SecureCodec(key, aad, clock).decode("not json"))
        assertEquals(SecureCodec.Decoded.Invalid, SecureCodec(key, aad, clock).decode("{\"d\":\"AAAA\"}"))
    }
}
