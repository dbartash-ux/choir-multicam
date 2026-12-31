package org.choirmulticam

import org.choirmulticam.sync.HostPhase
import org.choirmulticam.sync.HostSession
import org.choirmulticam.sync.Msg
import org.choirmulticam.sync.Protocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostSessionTest {

    private val sessionId = "2026-12-27_1830_evensong"
    private val lead = 3_000_000_000L

    private fun session() = HostSession(sessionId = sessionId, hostDeviceId = "host01", startLeadNs = lead)

    private fun takeJson(label: String = "Pixel 7", position: String = "loft-left") = JSONObject()
        .put("schemaVersion", 1)
        .put("sessionId", sessionId)
        .put("takeId", "t-7f3a1c9e")
        .put("deviceId", "c1")
        .put("deviceLabel", label)
        .put("role", "client")
        .put("position", JSONObject().put("label", position).put("note", "balcony"))
        .put("file", "clip.mp4")

    @Test
    fun `hello is acknowledged and registers the phone`() {
        val s = session()
        val out = s.onHello("c1", "Pixel 7", "loft-left")

        assertEquals(1, out.size)
        assertEquals("c1", out[0].deviceId)
        val ack = Protocol.decode(out[0].text)
        assertEquals(Msg.HELLO_ACK, ack.type)
        assertEquals(sessionId, ack.str("sessionId"))
        assertEquals("client", ack.str("role"))
        assertTrue(ack.bool("clockSyncRequired"))

        assertEquals(1, s.participants.size)
        assertEquals("Pixel 7", s.participants[0].label)
        assertEquals("loft-left", s.participants[0].position)
    }

    @Test
    fun `ping is answered with the client timestamp echoed back`() {
        val s = session()
        s.onHello("c1", "Pixel 7", "")
        val out = s.onPing("c1", t1ClientNs = 111, t2HostNs = 222, t3HostNs = 333)

        val pong = Protocol.decode(out.single().text)
        assertEquals(Msg.PONG, pong.type)
        assertEquals(111L, pong.long("t1"))
        assertEquals(222L, pong.long("t2"))
        assertEquals(333L, pong.long("t3"))
    }

    @Test
    fun `arm goes to every participant and clears previous readiness`() {
        val s = session()
        s.onHello("c1", "Pixel 7", "")
        s.onHello("c2", "Pixel 8", "")
        s.onArmAck("c1", ready = true, hostOffsetMs = -12.4, rttMs = 2.1)
        s.onArmAck("c2", ready = true, hostOffsetMs = 5.0, rttMs = 1.2)
        assertTrue(s.allReady)

        val out = s.arm()

        assertEquals(HostPhase.ARMED, s.phase)
        assertEquals(setOf("c1", "c2"), out.map { it.deviceId }.toSet())
        assertTrue(out.all { Protocol.decode(it.text).type == Msg.ARM })
        assertFalse("readiness must be re-established after ARM", s.allReady)
        assertEquals(-12.4, s.participants.first { it.deviceId == "c1" }.hostOffsetMs!!, 1e-9)
    }

    @Test
    fun `start fixes t0 a lead time ahead and only works from armed`() {
        val s = session()
        s.onHello("c1", "Pixel 7", "")
        assertTrue("START before ARM must be ignored", s.start(1_000_000_000L).isEmpty())
        assertNull(s.t0HostNanos)

        s.arm()
        val out = s.start(nowHostNs = 1_000_000_000L)

        assertEquals(HostPhase.RECORDING, s.phase)
        assertEquals(1_000_000_000L + lead, s.t0HostNanos)
        val start = Protocol.decode(out.single().text)
        assertEquals(Msg.START, start.type)
        assertEquals(1_000_000_000L + lead, start.long("t0"))
        assertTrue("a second START must be a no-op", s.start(2_000_000_000L).isEmpty())
    }

    @Test
    fun `song markers are recorded and broadcast only while recording`() {
        val s = session()
        s.onHello("c1", "Pixel 7", "")
        assertTrue("MARK before START is ignored", s.mark("Song 1", "song-start", 1_798_337_420_000L).isEmpty())
        assertEquals(0, s.songMarkers.size)

        s.arm()
        s.start(1_000_000_000L)
        val out = s.mark("Song 1 - Ubi caritas", "song-start", 1_798_337_420_000L)

        val mark = Protocol.decode(out.single().text)
        assertEquals(Msg.MARK, mark.type)
        assertEquals("Song 1 - Ubi caritas", mark.str("label"))
        assertEquals("song-start", mark.str("kind"))
        assertEquals(1, s.songMarkers.size)
        assertEquals(1_798_337_420_000L, s.songMarkers[0].hostEpochMs)
    }

    @Test
    fun `stop completes only after every client reported its take`() {
        val s = session()
        s.onHello("c1", "Pixel 7", "")
        s.onHello("c2", "Pixel 8", "")
        s.arm()
        s.start(1_000_000_000L)

        val stopOut = s.stop(nowHostNs = 9_000_000_000L)
        assertEquals(2, stopOut.size)
        assertEquals(Msg.STOP, Protocol.decode(stopOut[0].text).type)
        assertEquals(HostPhase.STOPPING, s.phase)
        assertFalse(s.complete())

        s.onStopped("c1", takeJson(), sizeBytes = 4_288_000_000, durationMs = 1_826_000)
        assertFalse("one of two reported", s.allStopped)
        assertFalse(s.complete())

        s.onStopped("c2", takeJson(label = "Pixel 8", position = "front-right"), 100, 200)
        assertTrue(s.allStopped)
        assertTrue(s.complete())
        assertEquals(HostPhase.STOPPED, s.phase)
    }

    @Test
    fun `manifest entries are built from the reported takes`() {
        val s = session()
        s.onHello("c1", "Pixel 7", "loft-left")
        s.arm()
        s.start(0L)
        s.stop(1L)
        assertTrue("no take yet means no manifest entry", s.manifestDevices().isEmpty())

        s.onStopped("c1", takeJson(label = "Pixel 7 (loft)", position = "loft-left"), 4_288_000_000, 1_826_000)
        val devices = s.manifestDevices()

        assertEquals(1, devices.size)
        val d = devices[0]
        assertEquals("c1", d.deviceId)
        assertEquals("Pixel 7 (loft)", d.label)
        assertEquals("client", d.role)
        assertEquals("loft-left", d.positionLabel)
        assertEquals("balcony", d.positionNote)
        assertEquals("t-7f3a1c9e", d.takes.single().takeId)
        assertEquals("clip.mp4", d.takes.single().file)
        assertEquals(4_288_000_000L, d.takes.single().sizeBytes)
        assertEquals(1_826_000L, d.takes.single().durationMs)
    }

    @Test
    fun `messages from unknown devices are ignored`() {
        val s = session()
        s.onStarted("ghost", 123L)
        s.onStopped("ghost", takeJson(), 1, 1)
        s.onArmAck("ghost", true, 0.0, 0.0)
        s.onDisconnected("ghost")
        assertTrue(s.participants.isEmpty())
        assertFalse(s.allReady)
        assertFalse(s.allStopped)
    }

    @Test
    fun `disconnect drops readiness until the peer comes back`() {
        val s = session()
        s.onHello("c1", "Pixel 7", "")
        s.onArmAck("c1", ready = true, hostOffsetMs = 1.0, rttMs = 1.0)
        assertTrue(s.allReady)

        s.onDisconnected("c1")
        assertFalse(s.allReady)

        s.onArmAck("c1", ready = true, hostOffsetMs = 1.0, rttMs = 1.0)
        assertTrue(s.allReady)
    }
}
