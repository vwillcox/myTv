package com.vwillcox.mytv.music.sendspin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class SendspinTest {
    @Test fun pairingTokenMatchesTheSpecification() {
        // The reference vector of section 11.5: a key of 00..1f and a secret of e0..ff.
        val payload = ByteArray(32) { it.toByte() } + ByteArray(32) { (0xE0 + it).toByte() }
        assertEquals(
            "AAAQEAYEAUDAOCAJBIFQYDIOB4IBCEQTCQKRMFYYDENBWHA5DYP6BYPC4PSOLZXH5DU6V97M5XXO74HR6LZ7J5PW674PT6X37T6757Y",
            Identity.base32(payload),
        )
    }

    @Test fun sentinelMatchesTheSpecification() {
        assertEquals("GFsV9tLaSQm9HcFWpKsgYQOr7wFTvNUtkmFwuVz3zoo", Identity.pskId(Identity.SentinelPsk))
    }

    @Test fun pairingAgainReplacesAndTheOldestGoesFirst() {
        var me = Identity()
        for (i in 1..9) me = me.paired("server$i", "k$i")
        me = me.paired("server5", "new")
        assertEquals(8, me.servers.size)
        assertTrue("server1" !in me.servers)
        assertEquals("new", me.servers["server5"])
    }

    @Test fun cipherCountsMessages() {
        val key = ByteArray(32) { 7 }
        val a = NoiseCipher(key)
        val b = NoiseCipher(key)
        val first = a.encrypt("same".toByteArray())
        val second = a.encrypt("same".toByteArray())
        assertTrue(!first.contentEquals(second))
        assertArrayEquals("same".toByteArray(), b.decrypt(first))
        // Sent again, it's refused.
        assertTrue(runCatching { b.decrypt(first) }.isFailure)
    }

    @Test fun clockFollowsAnOffsetAndDrift() {
        // A server clock far from this one and 40 ppm fast, asked every 5 s across a network that varies by up to 2 ms.
        val random = Random(1)
        fun server(t: Long) = 9_000_000_000_000L + t + (t * 40e-6).toLong()
        val filter = TimeFilter()
        var t = 123_456_789L
        repeat(120) {
            val out = 300L + random.nextLong(2000)
            val back = 300L + random.nextLong(2000)
            val t2 = server(t + out)
            val t4 = t + out + back
            filter.update(((t2 - t) + (t2 - t4)) / 2, (t4 - t) / 2, t4)
            t += 5_000_000
        }
        val wrong = abs(filter.toClient(server(t)) - t)
        assertTrue("$wrong µs out", wrong < 500)
    }
}
