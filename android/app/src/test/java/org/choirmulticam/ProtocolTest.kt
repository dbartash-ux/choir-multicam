package org.choirmulticam

import org.choirmulticam.sync.Msg
import org.choirmulticam.sync.PROTOCOL_VERSION
import org.choirmulticam.sync.Protocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {

    @Test
    fun `envelope carries type and version and keeps the payload`() {
        val env = Protocol.decode(Protocol.encode(Msg.HELLO, JSONObject().put("deviceId", "abc")))
        assertEquals(Msg.HELLO, env.type)
        assertEquals(PROTOCOL_VERSION, env.version)
        assertEquals("abc", env.str("deviceId"))
        assertNull(env.optStr("notThere"))
        assertNull(env.optLong("notThere"))
    }

    @Test
    fun `payload cannot rewrite type or version`() {
        val env = Protocol.decode(
            Protocol.encode(Msg.START, JSONObject().put("t", "EVIL").put("v", 99).put("t0", 5L)),
        )
        assertEquals(Msg.START, env.type)
        assertEquals(PROTOCOL_VERSION, env.version)
        assertEquals(5L, env.long("t0"))
    }

    @Test
    fun `typed helpers round trip the documented fields`() {
        val beacon = Protocol.decode(
            Protocol.beacon("2026-12-27_1830_evensong", 8766, "host0001", "Pixel 8"),
        )
        assertEquals(Msg.BEACON, beacon.type)
        assertEquals("2026-12-27_1830_evensong", beacon.str("sessionId"))
        assertEquals(8766L, beacon.long("port"))
        assertEquals("Pixel 8", beacon.str("hostLabel"))

        val ping = Protocol.decode(Protocol.ping(111L))
        assertEquals(Msg.PING, ping.type)
        assertEquals(111L, ping.long("t1"))

        val pong = Protocol.decode(Protocol.pong(111L, 222L, 333L))
        assertEquals(Msg.PONG, pong.type)
        assertEquals(111L, pong.long("t1"))
        assertEquals(222L, pong.long("t2"))
        assertEquals(333L, pong.long("t3"))

        val start = Protocol.decode(Protocol.start(9_000_000_000L))
        assertEquals(Msg.START, start.type)
        assertEquals(9_000_000_000L, start.long("t0"))

        val stop = Protocol.decode(Protocol.stop(9_500_000_000L))
        assertEquals(Msg.STOP, stop.type)
        assertEquals(9_500_000_000L, stop.long("t1"))
    }

    @Test
    fun `a frame without a type is rejected`() {
        val failed = runCatching { Protocol.decode("""{"v":1,"x":2}""") }.isFailure
        assertTrue("decode must reject frames with no 't'", failed)
    }

    @Test
    fun `documented message types are unique`() {
        assertEquals(Msg.ALL.size, Msg.ALL.toSet().size)
        assertTrue(Msg.ALL.all { it == it.uppercase() })
        assertTrue("the protocol table lists 14 message types", Msg.ALL.size == 14)
    }
}
