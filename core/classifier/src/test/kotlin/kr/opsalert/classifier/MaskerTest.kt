package kr.opsalert.classifier

import org.junit.Assert.assertEquals
import org.junit.Test

class MaskerTest {
    @Test
    fun stripsCarrierPrefixAndCollapsesWhitespace() {
        assertEquals("[W][<TS>] hello world", Masker.mask("[Web발신]\n[W][13:18:21]  hello\n world"))
    }

    @Test
    fun specExample() {
        assertEquals(
            "[DB] PRDDB01 tablespace USERS <NUM> used <TS>",
            Masker.mask("[DB] PRDDB01 tablespace USERS 92% used 2026-12-01 23:31"),
        )
    }

    @Test
    fun timestampsBeforeNumbers() {
        assertEquals("at <TS> and <TS> and <TS>", Masker.mask("at 2026-12-01 23:31:05 and 12/01 23:31 and 23:31"))
    }

    @Test
    fun ipAndIds() {
        assertEquals("<IP> <IP> <ID> <ID>", Masker.mask("10.20.30.40 10.0.0.1:8080 0x7f3a deadbeef01"))
    }

    @Test
    fun numbersWithUnits() {
        assertEquals(
            "USAGE : <NUM> (FREE:<NUM>) <NUM> <NUM> <NUM>",
            Masker.mask("USAGE : 96.1% (FREE:147,170.2031MB) 3.5 -12 30초"),
        )
    }

    @Test
    fun keepsDigitsInsideIdentifiers() {
        assertEquals(
            "(w)DUHFMP01.DUHFMP03.F001.LQ TS_HFU_DN01 saab03LongTran QDEPTH : <NUM>",
            Masker.mask("(w)DUHFMP01.DUHFMP03.F001.LQ TS_HFU_DN01 saab03LongTran QDEPTH : 576515"),
        )
    }

    @Test
    fun shapeIgnoresDigits() {
        assertEquals(Masker.shape("saab01"), Masker.shape("saab3"))
    }
}
