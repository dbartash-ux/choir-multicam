package org.choirmulticam

import org.choirmulticam.session.ManifestBuilder
import org.choirmulticam.session.ManifestChirp
import org.choirmulticam.session.ManifestDevice
import org.choirmulticam.session.ManifestFacts
import org.choirmulticam.session.ManifestMarker
import org.choirmulticam.session.ManifestTake
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ManifestBuilderTest {

    private val protocolDir = File(
        System.getProperty("repoRoot")
            ?: error("repoRoot system property not set (see testOptions in app/build.gradle.kts)"),
        "protocol",
    )

    private fun facts(
        markers: List<ManifestMarker> = emptyList(),
        chirpA: ManifestChirp = ManifestChirp("A", 123_456_789_000, 1_798_337_403_000),
        chirpB: ManifestChirp = ManifestChirp("B", 234_567_890_000, 1_798_338_603_000),
    ) = ManifestFacts(
        sessionId = "2026-12-27_1830_evensong",
        label = "Evensong rehearsal",
        appVersion = "0.1.0",
        hostDeviceId = "a1b2c3d4e5f60718",
        hostEpochMsAtStart = 1_798_337_400_000,
        chirps = listOf(chirpA, chirpB),
        songMarkers = markers,
        devices = listOf(
            ManifestDevice(
                deviceId = "a1b2c3d4e5f60718",
                label = "Pixel 8 (centre)",
                role = "host",
                positionLabel = "centre-front",
                positionNote = "closest to the choir",
                takes = listOf(ManifestTake("t-host0001", "clip.mp4", 4_321_000_000, 1_830_000)),
            ),
            ManifestDevice(
                deviceId = "ffffeeeeddddcccc",
                label = "Pixel 7 (loft-left)",
                role = "client",
                positionLabel = "loft-left",
                positionNote = null,
                takes = listOf(ManifestTake("t-7f3a1c9e", "clip.mp4", 4_288_000_000, 1_826_000)),
            ),
        ),
    )

    private fun assertConforms(json: JSONObject) {
        val tmp = File.createTempFile("manifest", ".json").apply { writeText(json.toString(2)) }
        try {
            val errors = SchemaCheck.validate(File(protocolDir, "manifest.schema.json"), tmp)
            assertTrue("manifest.json violates the schema:\n" + errors.joinToString("\n"), errors.isEmpty())
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `generated manifest conforms to the schema`() {
        assertConforms(ManifestBuilder.toJson(facts()))
    }

    @Test
    fun `manifest with song markers still conforms`() {
        val json = ManifestBuilder.toJson(
            facts(
                markers = listOf(
                    ManifestMarker("Song 1 - Ubi caritas", 1_798_337_420_000, "song-start"),
                    ManifestMarker("Song 1 - Ubi caritas", 1_798_337_760_000, "song-end"),
                ),
            ),
        )
        assertConforms(json)
        assertEquals(2, json.getJSONArray("songMarkers").length())
        assertEquals("song-start", json.getJSONArray("songMarkers").getJSONObject(0).getString("kind"))
    }

    @Test
    fun `chirp without a monotonic timestamp still conforms`() {
        val json = ManifestBuilder.toJson(
            facts(chirpA = ManifestChirp("A", null, 1_798_337_403_000)),
        )
        assertConforms(json)
        assertFalse(json.getJSONArray("chirps").getJSONObject(0).has("hostElapsedNanos"))
    }

    @Test
    fun `optional blocks are omitted when empty`() {
        val json = ManifestBuilder.toJson(facts())
        assertFalse("songMarkers must be omitted when empty", json.has("songMarkers"))
    }

    @Test
    fun `values survive the round trip`() {
        val json = ManifestBuilder.toJson(facts())
        assertEquals(1, json.getInt("schemaVersion"))
        assertEquals("2026-12-27_1830_evensong", json.getString("sessionId"))
        assertEquals("a1b2c3d4e5f60718", json.getString("hostDeviceId"))
        assertEquals(2, json.getJSONArray("chirps").length())
        assertEquals("B", json.getJSONArray("chirps").getJSONObject(1).getString("label"))
        assertEquals(2, json.getJSONArray("devices").length())
        val client = json.getJSONArray("devices").getJSONObject(1)
        assertEquals("ffffeeeeddddcccc", client.getString("deviceId"))
        assertEquals("client", client.getString("role"))
        assertEquals("loft-left", client.getJSONObject("position").getString("label"))
        assertFalse("null position note must be omitted", client.getJSONObject("position").has("note"))
        assertEquals(4_288_000_000L, client.getJSONArray("takes").getJSONObject(0).getLong("sizeBytes"))
    }
}
