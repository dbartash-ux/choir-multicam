package org.choirmulticam

import org.choirmulticam.capture.CaptureConfig
import org.choirmulticam.session.TakeClock
import org.choirmulticam.session.TakeFacts
import org.choirmulticam.session.TakeMetadata
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The sidecar the app writes has to satisfy protocol/take.schema.json:
 * the editor refuses anything else, so this test is the guard.
 */
class TakeMetadataTest {

    private val protocolDir = File(
        System.getProperty("repoRoot")
            ?: error("repoRoot system property not set (see testOptions in app/build.gradle.kts)"),
        "protocol",
    )

    private fun facts(issues: List<String> = emptyList()) = TakeFacts(
        sessionId = "2026-12-27_1830_evensong",
        takeId = "t-7f3a1c9e",
        deviceId = "a1b2c3d4e5f60718",
        deviceLabel = "Pixel 7 (loft-left)",
        role = "host",
        file = "clip.mp4",
        positionLabel = "loft-left",
        config = CaptureConfig(),
        rotation = 0,
        clock = TakeClock(
            elapsedRealtimeNanosAtStart = 123_456_789_000,
            elapsedRealtimeNanosAtStop = 234_567_890_000,
            estHostEpochMsAtStart = 1_798_337_400_000,
        ),
        exposureLocked = false,
        wbLocked = true,
        issues = issues,
    )

    @Test
    fun `generated take json conforms to the schema`() {
        val json = TakeMetadata.toJson(facts()).toString(2)
        val tmp = File.createTempFile("take", ".json").apply { writeText(json) }
        try {
            val errors = SchemaCheck.validate(File(protocolDir, "take.schema.json"), tmp)
            assertTrue("take.json violates the schema:\n" + errors.joinToString("\n"), errors.isEmpty())
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `conforms with issues recorded too`() {
        val json = TakeMetadata.toJson(facts(issues = listOf("thermal-throttle", "finalize-error-1")))
        val tmp = File.createTempFile("take", ".json").apply { writeText(json.toString(2)) }
        try {
            val errors = SchemaCheck.validate(File(protocolDir, "take.schema.json"), tmp)
            assertTrue(errors.joinToString("\n"), errors.isEmpty())
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `values survive the round trip`() {
        val obj = JSONObject(TakeMetadata.toJson(facts()).toString())
        assertEquals(1, obj.getInt("schemaVersion"))
        assertEquals("2026-12-27_1830_evensong", obj.getString("sessionId"))
        assertEquals("clip.mp4", obj.getString("file"))
        assertEquals(1920, obj.getJSONObject("video").getInt("width"))
        assertEquals(1080, obj.getJSONObject("video").getInt("height"))
        assertEquals(30, obj.getJSONObject("video").getInt("fps"))
        assertEquals(123_456_789_000L, obj.getJSONObject("clock").getLong("elapsedRealtimeNanosAtStart"))
        assertEquals(234_567_890_000L, obj.getJSONObject("clock").getLong("elapsedRealtimeNanosAtStop"))
        assertTrue(obj.getJSONObject("camera").getBoolean("wbLocked"))
        assertFalse(obj.getJSONObject("camera").getBoolean("exposureLocked"))
        assertFalse("issues must be omitted when empty", obj.has("issues"))
    }
}
