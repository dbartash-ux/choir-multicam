package org.choirmulticam

import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the app <-> editor contract: the sample payloads in protocol/samples
 * must satisfy the schemas in protocol/, and the schema files must be
 * parseable JSON. If this test fails, either the schema or the sample drifted
 * - fix it before writing code against it.
 */
class SessionContractTest {

    private val protocolDir: File = File(
        System.getProperty("repoRoot")
            ?: error("repoRoot system property not set (see testOptions in app/build.gradle.kts)"),
        "protocol",
    )

    @Test
    fun `schemas are valid json`() {
        for (name in listOf("take.schema.json", "manifest.schema.json")) {
            val file = File(protocolDir, name)
            assertTrue("$name is missing at ${file.path}", file.isFile)
            val parsed = JSONObject(file.readText())
            assertTrue("$name has no 'type'", parsed.has("type"))
            assertTrue("$name has no 'required'", parsed.has("required"))
        }
    }

    @Test
    fun `take sample conforms to take schema`() {
        assertConforms("take.schema.json", "samples/take.sample.json")
    }

    @Test
    fun `manifest sample conforms to manifest schema`() {
        assertConforms("manifest.schema.json", "samples/manifest.sample.json")
    }

    @Test
    fun `sample session ids agree`() {
        val take = JSONObject(File(protocolDir, "samples/take.sample.json").readText())
        val manifest = JSONObject(File(protocolDir, "samples/manifest.sample.json").readText())
        val takeSession = take.getString("sessionId")
        assertTrue(
            "manifest.json must describe the same session as the take sample",
            manifest.getString("sessionId") == takeSession,
        )
    }

    private fun assertConforms(schemaName: String, sampleName: String) {
        val schema = File(protocolDir, schemaName)
        val sample = File(protocolDir, sampleName)
        assertTrue("$schemaName is missing", schema.isFile)
        assertTrue("$sampleName is missing", sample.isFile)
        val errors = SchemaCheck.validate(schema, sample)
        assertTrue(
            "$sampleName violates $schemaName:\n" + errors.joinToString(separator = "\n") { "  - $it" },
            errors.isEmpty(),
        )
    }
}
