package com.radionanny.zametki

import com.radionanny.zametki.net.AttemptLimiter
import com.radionanny.zametki.net.Backoff
import com.radionanny.zametki.net.IpClass
import com.radionanny.zametki.net.IpClassifier
import com.radionanny.zametki.net.LocalAddr
import com.radionanny.zametki.net.ManualAddress
import com.radionanny.zametki.net.NatAdvisor
import com.radionanny.zametki.net.ServerUrl
import com.radionanny.zametki.rtc.Route
import com.radionanny.zametki.rtc.RouteClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkTest {
    @Test fun ipClassification() {
        assertEquals(IpClass.PRIVATE_V4, IpClassifier.classify("192.168.1.10"))
        assertEquals(IpClass.PRIVATE_V4, IpClassifier.classify("172.20.0.5"))
        assertEquals(IpClass.CGNAT, IpClassifier.classify("100.72.1.1"))
        assertEquals(IpClass.PUBLIC_V4, IpClassifier.classify("8.8.8.8"))
        assertEquals(IpClass.GLOBAL_V6, IpClassifier.classify("2001:db8::1"))
        assertEquals(IpClass.ULA_V6, IpClassifier.classify("fd12:3456::1"))
        assertEquals(IpClass.LINK_LOCAL, IpClassifier.classify("fe80::1"))
        assertNull(IpClassifier.classify("example.com"))
    }

    @Test fun manualAddressParsing() {
        assertEquals("192.168.0.5" to 47831, ManualAddress.parse("192.168.0.5", 47831))
        assertEquals("192.168.0.5" to 5000, ManualAddress.parse(" 192.168.0.5:5000 ", 47831))
        assertEquals("2001:db8::1" to 47831, ManualAddress.parse("2001:db8::1", 47831))
        assertEquals("2001:db8::1" to 6000, ManualAddress.parse("[2001:db8::1]:6000", 47831))
        assertNull(ManualAddress.parse("host:99999", 1))
        assertNull(ManualAddress.parse("", 1))
        assertNull(ManualAddress.parse("a b", 1))
    }

    @Test fun serverUrlMustBeSecure() {
        assertEquals("wss://radio.example.com:8443", ServerUrl.normalize("radio.example.com:8443"))
        assertEquals("wss://x.org", ServerUrl.normalize("https://x.org/"))
        assertNull(ServerUrl.normalize("ws://x.org"))
        assertNull(ServerUrl.normalize("http://x.org"))
        assertNull(ServerUrl.normalize("  "))
    }

    @Test fun attemptLimiterBlocksAndUnblocks() {
        val clock = FakeClock()
        val l = AttemptLimiter(3, 60_000, 300_000, clock)
        repeat(2) { l.registerFailure("1.1.1.1") }
        assertFalse(l.isBlocked("1.1.1.1"))
        l.registerFailure("1.1.1.1")
        assertTrue(l.isBlocked("1.1.1.1"))
        assertFalse(l.isBlocked("2.2.2.2"))
        clock.t += 301_000
        assertFalse(l.isBlocked("1.1.1.1"))
    }

    @Test fun backoffIsBounded() {
        assertEquals(2_000, Backoff.delayMs(1))
        assertEquals(30_000, Backoff.delayMs(50))
    }

    @Test fun natAdvisorExplainsCgnat() {
        val text = NatAdvisor.advise(listOf(LocalAddr("rmnet0", "100.70.1.2", IpClass.CGNAT)), null, 47831).joinToString(" ")
        assertTrue(text.contains("CGNAT"))
        assertTrue(text.contains("TURN"))
    }

    @Test fun natAdvisorSuggestsPortForward() {
        val text = NatAdvisor.advise(listOf(LocalAddr("wlan0", "192.168.1.5", IpClass.PRIVATE_V4)), "203.0.113.7", 47831).joinToString(" ")
        assertTrue(text.contains("47831"))
        assertTrue(text.contains("203.0.113.7"))
    }

    @Test fun routeClassification() {
        assertEquals(Route.RELAY, RouteClassifier.classify("relay", "host", "1.2.3.4", "192.168.0.2"))
        assertEquals(Route.LOCAL, RouteClassifier.classify("host", "host", "192.168.0.3", "192.168.0.2"))
        assertEquals(Route.DIRECT, RouteClassifier.classify("srflx", "host", "203.0.113.7", "2001:db8::2"))
        assertEquals(Route.NONE, RouteClassifier.classify(null, null, null, null))
    }
}
