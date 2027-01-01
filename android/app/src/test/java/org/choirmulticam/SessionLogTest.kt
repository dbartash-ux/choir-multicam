package org.choirmulticam

import org.choirmulticam.session.SessionLog
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class SessionLogTest {

    @Test
    fun `writes timestamped lines into the stream`() {
        val out = ByteArrayOutputStream()
        val log = SessionLog.toStream(out) { 1_234L }

        log.log("ARM model=SM-S908B")
        log.log("START")

        assertEquals("1234 ARM model=SM-S908B\n1234 START\n", out.toString("UTF-8"))
    }

    @Test
    fun `timestamps advance with the injected clock`() {
        val out = ByteArrayOutputStream()
        var now = 100L
        val log = SessionLog.toStream(out) { now }

        log.log("a")
        now = 250L
        log.log("b")

        assertEquals("100 a\n250 b\n", out.toString("UTF-8"))
    }

    @Test
    fun `close is idempotent and later lines are dropped`() {
        val out = ByteArrayOutputStream()
        val log = SessionLog.toStream(out) { 7L }

        log.log("before")
        log.close()
        log.close()
        log.log("after")

        assertEquals("7 before\n", out.toString("UTF-8"))
    }

    @Test
    fun `the noop log never throws`() {
        val log = SessionLog.noop()
        log.log("whatever")
        log.close()
    }
}
