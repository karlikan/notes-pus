package com.radionanny.zametki

import com.radionanny.zametki.data.Role
import com.radionanny.zametki.pairing.PairPayload
import com.radionanny.zametki.pairing.PairState
import com.radionanny.zametki.pairing.PairStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTest {
    @Test fun payloadRoundTrip() {
        val store = PairStore(InMemoryKv())
        val p = store.create("Детская 1", Role.SENDER, 47831, "wss://s.example.com")
        val text = PairPayload(p.pairId, p.secret, p.selfId, p.selfName, p.selfRole, listOf("192.168.1.5"), 47831, p.server, p.expiresAt).encode()
        val d = PairPayload.decode("  " + text.chunked(40).joinToString("\n") + " ")
        assertNotNull(d)
        assertEquals(p.pairId, d!!.pairId)
        assertEquals(p.secret, d.secret)
        assertEquals(listOf("192.168.1.5"), d.hosts)
        assertEquals("Детская 1", d.creatorName)
    }

    @Test fun garbagePayloadRejected() {
        assertNull(PairPayload.decode("hello"))
        assertNull(PairPayload.decode("ZPLUS1:AAAA"))
    }

    @Test fun joinerGetsComplementaryRoleAndSharedKeys() {
        val a = PairStore(InMemoryKv()); val b = PairStore(InMemoryKv())
        val pa = a.create("A", Role.SENDER, 1, "")
        val payload = PairPayload(pa.pairId, pa.secret, pa.selfId, "A", Role.SENDER, emptyList(), 1, "", pa.expiresAt)
        val pb = b.join(payload, "B")
        assertEquals(Role.RECEIVER, pb.selfRole)
        assertTrue(pa.keys.sig.contentEquals(pb.keys.sig))
        assertEquals(pa.keys.room, pb.keys.room)
        assertEquals(pa.keys.nsdName, pb.keys.nsdName)
        assertFalse(pa.keys.nsdName.contains(pa.pairId))
    }

    @Test fun pairSurvivesReloadAndClearRevokesKeys() {
        val kv = InMemoryKv()
        val s1 = PairStore(kv)
        s1.create("A", Role.RECEIVER, 1, "")
        s1.markTrusted("peer-id", "B", Role.SENDER)
        val s2 = PairStore(kv)
        assertEquals(PairState.TRUSTED, s2.pair.value?.state)
        assertEquals("peer-id", s2.pair.value?.peerId)
        s2.clear()
        assertNull(PairStore(kv).pair.value)
    }

    @Test fun deviceIdIsStable() {
        val s = PairStore(InMemoryKv())
        assertEquals(s.deviceId(), s.deviceId())
    }
}
