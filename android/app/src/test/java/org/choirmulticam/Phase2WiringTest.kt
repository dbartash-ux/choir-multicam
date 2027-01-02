package org.choirmulticam

import org.choirmulticam.capture.CaptureConfig
import org.choirmulticam.session.HostManifest
import org.choirmulticam.session.ManifestChirp
import org.choirmulticam.session.TakeClock
import org.choirmulticam.session.TakeFacts
import org.choirmulticam.session.TakeMetadata
import org.choirmulticam.sync.ChirpPlan
import org.choirmulticam.sync.HostSession
import org.choirmulticam.sync.TakeWire
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The Phase 2 wiring pieces that do not need Android: the STOPPED `take` subset,
 * the chirp schedule, and the real [HostManifest] output against the schema.
 */
class Phase2WiringTest {

    private val protocolDir = File(
        System.getProperty("repoRoot")
            ?: error("repoRoot system property not set (see testOptions in app/build.gradle.kts)"),
        "protocol",
    )

    @Test
    fun `take wire keeps the fields the manifest needs and drops the rest`() {
        val full = TakeMetadata.toJson(
            TakeFacts(
                sessionId = "2026-12-27_1830_evensong",
                takeId = "t-7f3a1c9e",
                deviceId = "c1",
                deviceLabel = "Pixel 7",
                role = "client",
                file = "clip.mp4",
                positionLabel = "loft-left",
                positionNote = "balcony",
                config = CaptureConfig(),
                clock = TakeClock(
                    elapsedRealtimeNanosAtStart = 1,
                    elapsedRealtimeNanosAtStop = 2,
                    estHostEpochMsAtStart = 3,
                ),
                exposureLocked = false,
                wbLocked = true,
            ),
        )
        val wire = TakeWire.from(full)
        assertEquals("t-7f3a1c9e", wire.getString("takeId"))
        assertEquals("Pixel 7", wire.getString("deviceLabel"))
        assertEquals("loft-left", wire.getJSONObject("position").getString("label"))
        assertEquals("balcony", wire.getJSONObject("position").getString("note"))
        assertFalse("timing data must not travel in STOPPED", wire.has("clock"))
        assertFalse(wire.has("video"))

        // And that subset is exactly what HostSession.manifestDevices() consumes.
        val s = HostSession(sessionId = "2026-12-27_1830_evensong", hostDeviceId = "h1")
        s.onHello("c1", "Pixel 7", "loft-left")
        s.onStopped("c1", wire, sizeBytes = 42, durationMs = 7)
        val dev = s.manifestDevices().single()
        assertEquals("loft-left", dev.positionLabel)
        assertEquals("balcony", dev.positionNote)
        assertEquals(42L, dev.takes.single().sizeBytes)
    }

    @Test
    fun `chirp A is scheduled after t0 and refused when too late`() {
        val t0 = 10_000_000_000L
        assertEquals(t0 + ChirpPlan.MARKER_A_DELAY_NS, ChirpPlan.markerANanos(t0, t0))
        assertNotNull(ChirpPlan.markerANanos(t0, t0 + 1_000_000_000L))
        assertNull(ChirpPlan.markerANanos(t0, t0 + 2_000_000_000L))
    }

    @Test
    fun `stop happens after the chirp B`() {
        val now = 5_000_000_000L
        val stopAt = ChirpPlan.stopAfterB(now)
        assertTrue(stopAt - now >= ChirpPlan.CHIRP_MS * 1_000_000L)
        assertEquals((ChirpPlan.CHIRP_MS + 400L) * 1_000_000L, stopAt - now)
    }

    @Test
    fun `host manifest built from a real host session conforms to the schema`() {
        val sessionId = "2026-12-27_1830_evensong"
        val s = HostSession(sessionId = sessionId, hostDeviceId = "a1b2c3d4e5f60718")
        s.onHello("ffffeeeeddddcccc", "Pixel 7", "loft-left")
        s.arm()
        s.start(nowHostNs = 1_000_000_000L)
        s.mark("Song 1", "song-start", 1_798_337_420_000L)
        s.stop(2_000_000_000L)
        s.onStopped(
            "ffffeeeeddddcccc",
            JSONObject()
                .put("deviceLabel", "Pixel 7")
                .put("takeId", "t-7f3a1c9e")
                .put("file", "clip.mp4")
                .put("position", JSONObject().put("label", "loft-left")),
            sizeBytes = 4_288_000_000L,
            durationMs = 1_826_000L,
        )
        assertTrue(s.complete())

        val json = HostManifest.from(
            session = s,
            hostDeviceId = "a1b2c3d4e5f60718",
            hostDeviceLabel = "Pixel 8",
            hostPositionLabel = "centre-wide",
            hostTakeSizeBytes = 4_321_000_000L,
            hostTakeDurationMs = 1_830_000L,
            hostTakeId = "t-host0001",
            hostEpochMsAtStart = 1_798_337_400_000L,
            chirps = listOf(
                ManifestChirp("A", 1_800_000_000L, 1_798_337_403_000L),
                ManifestChirp("B", 1_900_000_000L, 1_798_338_603_000L),
            ),
            appVersion = "0.1.0",
        )

        val tmp = File.createTempFile("host-manifest", ".json").apply { writeText(json.toString(2)) }
        try {
            val errors = SchemaCheck.validate(File(protocolDir, "manifest.schema.json"), tmp)
            assertTrue("host manifest violates the schema:\n" + errors.joinToString("\n"), errors.isEmpty())
        } finally {
            tmp.delete()
        }

        assertEquals(2, json.getJSONArray("devices").length())
        assertEquals("host", json.getJSONArray("devices").getJSONObject(0).getString("role"))
        assertEquals("client", json.getJSONArray("devices").getJSONObject(1).getString("role"))
        assertEquals(1, json.getJSONArray("songMarkers").length())
        assertEquals(1, json.getInt("schemaVersion"))
    }

    @Test
    fun `host manifest without client phones is just the host take`() {
        // Not schema-checked here: the schema requires both chirps (minItems 2),
        // which the host always produces in a real session (A at START, B at STOP).
        val s = HostSession(sessionId = "2026-12-27_1830_solo", hostDeviceId = "h1")
        val json = HostManifest.from(
            session = s,
            hostDeviceId = "h1",
            hostDeviceLabel = "Pixel 8",
            hostPositionLabel = "centre-wide",
            hostTakeSizeBytes = 1,
            hostTakeDurationMs = 2,
            hostTakeId = "t-1",
            hostEpochMsAtStart = 3,
            chirps = emptyList(),
        )
        assertEquals(1, json.getJSONArray("devices").length())
        assertFalse(json.has("songMarkers"))
    }
}
