package com.radionanny.zametki

import com.radionanny.zametki.security.PinManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinManagerTest {
    private val clock = FakeClock()
    private val kv = InMemoryKv()
    private val pin = PinManager(kv, clock, iterations = 1000)

    @Test fun notSetByDefault() {
        assertFalse(pin.isSet())
        assertEquals(PinManager.Result.NotSet, pin.verify("1234"))
    }

    @Test fun correctPinAccepted() {
        pin.setPin("4821")
        assertEquals(PinManager.Result.Ok, pin.verify("4821"))
    }

    @Test fun pinIsNeverStoredInPlainText() {
        pin.setPin("4821")
        assertFalse(kv.get("pin_record")!!.contains("4821"))
    }

    @Test fun invalidFormatRejected() {
        assertFalse(PinManager.isValidFormat("12"))
        assertFalse(PinManager.isValidFormat("12ab"))
        assertFalse(PinManager.isValidFormat("123456789"))
        assertTrue(PinManager.isValidFormat("1234"))
    }

    @Test fun lockoutAfterFiveWrongAttemptsAndExpires() {
        pin.setPin("1111")
        repeat(4) { assertTrue(pin.verify("0000") is PinManager.Result.Wrong) }
        assertTrue(pin.verify("0000") is PinManager.Result.Locked)
        // Даже правильный PIN во время блокировки не принимается.
        assertTrue(pin.verify("1111") is PinManager.Result.Locked)
        clock.t += 31_000
        assertEquals(PinManager.Result.Ok, pin.verify("1111"))
    }

    @Test fun lockoutGrowsWithMoreFailures() {
        pin.setPin("1111")
        repeat(5) { pin.verify("0000") }
        clock.t += 31_000
        val r = pin.verify("0000") as PinManager.Result.Locked
        assertTrue(r.untilMs - clock.t > 40_000)
    }

    @Test fun changePinRequiresOldPin() {
        pin.setPin("1111")
        assertTrue(pin.changePin("9999", "2222") is PinManager.Result.Wrong)
        assertEquals(PinManager.Result.Ok, pin.changePin("1111", "2222"))
        assertEquals(PinManager.Result.Ok, pin.verify("2222"))
    }
}
