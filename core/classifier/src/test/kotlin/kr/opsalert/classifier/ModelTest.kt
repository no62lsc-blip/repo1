package kr.opsalert.classifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ModelTest {
    @Test
    fun normalizesSender() {
        assertEquals("15441544", SenderNormalizer.normalize("1544-1544"))
        assertEquals("01012345678", SenderNormalizer.normalize("+82 10-1234-5678"))
    }

    @Test
    fun dedupKeyIgnoresLineEndingsAndSenderFormat() {
        val a = DedupKey.of("1544-1544", 1000L, "[Web발신]\r\nhello")
        val b = DedupKey.of("15441544", 1000L, "[Web발신]\nhello ")
        assertEquals(a, b)
        assertNotEquals(a, DedupKey.of("15441544", 1001L, "[Web발신]\nhello"))
    }
}
