package com.radionanny.zametki

import com.radionanny.zametki.rtc.AdaptiveBitrate
import com.radionanny.zametki.util.Sdp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTest {
    private val sdp = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111 63\r\na=rtpmap:111 opus/48000/2\r\na=fmtp:111 minptime=10;useinbandfec=1;stereo=1\r\na=rtpmap:63 red/48000/2\r\n"

    @Test fun opusIsTunedToMonoWithBitrate() {
        val out = Sdp.tuneOpus(sdp, 32000, dtx = false)
        val line = out.lines().first { it.startsWith("a=fmtp:111") }
        assertTrue(line.contains("stereo=0"))
        assertTrue(line.contains("maxaveragebitrate=32000"))
        assertTrue(line.contains("useinbandfec=1"))
        assertTrue(line.contains("usedtx=0"))
    }

    @Test fun fmtpIsAddedWhenMissing() {
        val bare = "m=audio 9 RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\n"
        assertTrue(Sdp.tuneOpus(bare, 20000, dtx = true).contains("a=fmtp:111 "))
    }

    @Test fun sdpWithoutOpusIsUntouched() {
        assertEquals("v=0", Sdp.tuneOpus("v=0", 32000, false))
    }

    @Test fun bitrateDropsFastOnLoss() {
        assertEquals(24_000, AdaptiveBitrate.next(32_000, 64_000, 10.0, 100, 2).bitrate)
    }

    @Test fun bitrateNeverBelowMinimum() {
        assertEquals(AdaptiveBitrate.MIN_BPS, AdaptiveBitrate.next(AdaptiveBitrate.MIN_BPS, 64_000, 20.0, 900, 0).bitrate)
    }

    @Test fun bitrateRisesSlowlyAndIsCapped() {
        var step = AdaptiveBitrate.Step(30_000, 0)
        repeat(2) { step = AdaptiveBitrate.next(step.bitrate, 32_000, 0.0, 50, step.goodStreak); assertEquals(30_000, step.bitrate) }
        step = AdaptiveBitrate.next(step.bitrate, 32_000, 0.0, 50, step.goodStreak)
        assertEquals(32_000, step.bitrate)
    }
}
