package org.choirmulticam

import org.choirmulticam.core.Ids
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class IdsTest {

    private val schemaPattern =
        Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{4}(_[A-Za-z0-9-]+)?$")

    @Test
    fun `session id matches the schema pattern with and without a label`() {
        val when1 = LocalDateTime.of(2026, 12, 27, 18, 30)
        val plain = Ids.newSessionId(when1)
        val labelled = Ids.newSessionId(when1, "Evensong")

        assertEquals("2026-12-27_1830", plain)
        assertEquals("2026-12-27_1830_evensong", labelled)
        assertTrue(plain, schemaPattern.matches(plain))
        assertTrue(labelled, schemaPattern.matches(labelled))
    }

    @Test
    fun `session label is slugified so the id always stays schema-valid`() {
        val id = Ids.newSessionId(LocalDateTime.of(2026, 1, 2, 9, 5), "  Choir: Loft / Left!  ")
        assertEquals("2026-01-02_0905_choir-loft-left", id)
        assertTrue(schemaPattern.matches(id))
    }

    @Test
    fun `blank label produces no trailing underscore`() {
        val id = Ids.newSessionId(LocalDateTime.of(2026, 1, 2, 9, 5), "   ")
        assertEquals("2026-01-02_0905", id)
    }

    @Test
    fun `take id has the expected shape and varies`() {
        val a = Ids.newTakeId()
        val b = Ids.newTakeId()
        assertTrue(a, Regex("^t-[0-9a-f]{8}$").matches(a))
        assertTrue("take ids should differ: $a == $b", a != b)
    }

    @Test
    fun `device label is safe as a storage path segment`() {
        assertEquals("pixel-7-loft-left", Ids.sanitiseLabel("Pixel 7 (loft-left)"))
        assertEquals("centre-wide", Ids.sanitiseLabel("  Centre Wide "))
    }

    @Test
    fun `two phones of the same model do not share a folder`() {
        // Same Build.MODEL, different ANDROID_IDs.
        val a = Ids.deviceDir("a1b2c3d4e5f60718", "Pixel 7")
        val b = Ids.deviceDir("ffffeeeeddddcccc", "Pixel 7")

        assertEquals("a1b2c3d4-pixel-7", a)
        assertEquals("ffffeeee-pixel-7", b)
        assertTrue("device dirs must differ: $a == $b", a != b)
    }

    @Test
    fun `device dir survives hostile input`() {
        assertEquals("nodevice-phone", Ids.deviceDir("", ""))
        assertEquals("a1b2c3d4-phone", Ids.deviceDir("a1b2c3d4", "  "))
    }
}
