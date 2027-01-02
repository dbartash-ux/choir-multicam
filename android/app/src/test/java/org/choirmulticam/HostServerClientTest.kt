package org.choirmulticam

import org.choirmulticam.sync.ClientAgent
import org.choirmulticam.sync.HostCommand
import org.choirmulticam.sync.HostPhase
import org.choirmulticam.sync.HostServer
import org.choirmulticam.sync.HostSession
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The host <-> client conversation over real loopback sockets: [HostServer] +
 * [ClientAgent], neither of which uses Android types.
 */
class HostServerClientTest {

    private val sessionId = "2026-12-27_1830_evensong"
    private val nowNs = 1_000_000_000L

    private fun newSession() =
        HostSession(sessionId = sessionId, hostDeviceId = "host01", startLeadNs = 3_000_000_000L)

    private fun waitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        fail("condition not met within $timeoutMs ms")
    }

    @Test
    fun `hello ping arm start mark stop over a real socket`() {
        val session = newSession()
        val completed = AtomicBoolean(false)
        val server = HostServer(
            session = session,
            port = 0,
            nowNs = { nowNs },
            onSessionComplete = { completed.set(true) },
        )
        val port = server.bind()
        val commands = LinkedBlockingQueue<HostCommand>()
        val agent = ClientAgent(
            deviceId = "client01",
            deviceLabel = "SM-S908U",
            position = "loft-left",
            nowNs = { nowNs },
        )

        try {
            assertTrue(agent.connect("127.0.0.1", port) { command -> commands.add(command) })

            // HELLO registers the phone on the host
            waitUntil { session.participants.any { it.deviceId == "client01" } }
            assertEquals("loft-left", session.participants.single().position)

            // PING/PONG yields a clock estimate (zero offset: same fake clock)
            waitUntil { agent.estimate != null }
            assertEquals(0.0, agent.estimate!!.offsetMs, 1e-6)

            // ARM reaches the client, ARM_ACK makes it ready
            assertEquals(1, server.arm())
            assertEquals(HostCommand.Arm(sessionId), commands.poll(5, TimeUnit.SECONDS))
            agent.sendArmAck(ready = true)
            waitUntil { session.allReady }

            // START fixes t0 at now + lead; the client maps it into its own clock
            val t0 = server.start()!!
            assertEquals(nowNs + 3_000_000_000L, t0)
            assertEquals(HostCommand.Start(t0), commands.poll(5, TimeUnit.SECONDS))
            assertEquals(t0, agent.clientNanos(t0))

            agent.sendStarted(elapsedRealtimeNanosAtStart = 7_000_000_000L)
            waitUntil { session.participants.single().startedNanos == 7_000_000_000L }

            // MARK is broadcast and recorded
            assertEquals(1, server.mark("Song 1", "song-start", 1_798_337_420_000L))
            assertEquals(
                HostCommand.Mark("Song 1", "song-start", 1_798_337_420_000L),
                commands.poll(5, TimeUnit.SECONDS),
            )

            // STOP, then STOPPED completes the session and feeds the manifest
            assertEquals(1, server.stop())
            assertEquals(HostCommand.Stop, commands.poll(5, TimeUnit.SECONDS))
            val take = JSONObject()
                .put("takeId", "t-1")
                .put("deviceLabel", "SM-S908U")
                .put("file", "clip.mp4")
            agent.sendStopped(take, sizeBytes = 4_288_000_000L, durationMs = 1_826_000L)

            waitUntil { completed.get() }
            assertEquals(HostPhase.STOPPED, session.phase)
            assertEquals(1, session.manifestDevices().size)
            assertEquals(4_288_000_000L, session.manifestDevices().single().takes.single().sizeBytes)
        } finally {
            agent.disconnect()
            server.close()
        }
    }

    @Test
    fun `a host with no client phones still completes on stop`() {
        val session = newSession()
        val completed = AtomicBoolean(false)
        val server = HostServer(
            session = session,
            port = 0,
            nowNs = { nowNs },
            onSessionComplete = { completed.set(true) },
        )
        val port = server.bind()
        try {
            server.arm()
            assertEquals(HostPhase.ARMED, session.phase)
            assertEquals(0, server.arm()) // nobody to tell
            assertTrue(server.start() != null)
            server.stop()
            assertTrue("session must complete without any client phones", completed.get())
            assertEquals(HostPhase.STOPPED, session.phase)
            assertTrue(session.manifestDevices().isEmpty())
        } finally {
            server.close()
        }
    }

    @Test
    fun `a client that disconnects stops being ready`() {
        val session = newSession()
        val server = HostServer(session = session, port = 0, nowNs = { nowNs })
        val port = server.bind()
        val agent = ClientAgent("client01", "SM-S908U", "loft-left", nowNs = { nowNs })

        try {
            assertTrue(agent.connect("127.0.0.1", port) { })
            waitUntil { session.participants.isNotEmpty() }

            server.arm()
            waitUntil { session.phase == HostPhase.ARMED }
            agent.sendArmAck(ready = true)
            waitUntil { session.allReady }

            agent.disconnect()
            waitUntil { !session.participants.single().ready }
        } finally {
            server.close()
        }
    }
}
