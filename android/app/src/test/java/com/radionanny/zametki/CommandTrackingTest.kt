package com.radionanny.zametki

import com.radionanny.zametki.net.CommandDeduper
import com.radionanny.zametki.net.PendingCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandTrackingTest {
    private val clock = FakeClock()

    @Test fun duplicateCommandIsNotExecutedTwice() {
        val d = CommandDeduper(clock)
        assertEquals(CommandDeduper.Verdict.Execute, d.check("c1", clock.t))
        d.complete("c1", CommandDeduper.Result(true, "ok"))
        val v = d.check("c1", clock.t)
        assertTrue(v is CommandDeduper.Verdict.Duplicate)
        assertEquals("ok", (v as CommandDeduper.Verdict.Duplicate).result?.message)
    }

    @Test fun staleCommandRejected() {
        val d = CommandDeduper(clock)
        assertEquals(CommandDeduper.Verdict.Stale, d.check("c2", clock.t - 31_000))
    }

    @Test fun resendUntilAckedThenTimeout() {
        val p = PendingCommands(clock)
        p.add("a", "START_STREAM")
        clock.t += 3_500
        var (resend, expired) = p.tick()
        assertEquals(1, resend.size); assertTrue(expired.isEmpty())
        clock.t += 3_500
        p.tick().let { resend = it.first }
        assertEquals(1, resend.size)
        clock.t += 3_500
        val r = p.tick()
        assertEquals(1, r.second.size)
        assertTrue(p.all().isEmpty())
    }

    @Test fun ackedCommandWaitsForDoneAndExpires() {
        val p = PendingCommands(clock)
        p.add("b", "REC_START"); p.ack("b")
        clock.t += 10_000
        assertTrue(p.tick().let { it.first.isEmpty() && it.second.isEmpty() })
        clock.t += 11_000
        assertEquals(1, p.tick().second.size)
    }

    @Test fun doneRemovesPending() {
        val p = PendingCommands(clock)
        p.add("c", "STATUS")
        assertEquals("STATUS", p.done("c")?.name)
        assertTrue(p.all().isEmpty())
    }
}
