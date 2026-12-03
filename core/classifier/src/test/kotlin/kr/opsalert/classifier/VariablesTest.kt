package kr.opsalert.classifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VariablesTest {
    @Test
    fun maskDetailedJoinsToMaskOnSamples() {
        for (l in Samples.load()) {
            val d = Masker.maskDetailed(l.body)
            assertEquals(l.body, Masker.mask(l.body), Masker.join(d.tokens))
            assertEquals(Masker.normalize(l.body), Masker.join(d.raw))
        }
    }

    @Test
    fun keepsValuesBehindMasks() {
        val d = Masker.maskDetailed("[W][13:18:21] DOINDB TS_ANYFLOW_DN01 USAGE : 96.1% (FREE:147,170.2031MB) 2026-12-01 23:31")
        assertEquals(listOf("[W][<TS>]", "DOINDB", "TS_ANYFLOW_DN01", "USAGE", ":", "<NUM>", "(FREE:<NUM>)", "<TS>"), d.tokens)
        assertEquals(listOf(Masker.TS to "13:18:21"), d.values[0])
        assertEquals("96.1%", d.values[5].single().second)
        assertEquals("147,170.2031MB", d.values[6].single().second)
        assertEquals("2026-12-01 23:31", d.raw[7])
    }

    @Test
    fun manyMasksEncodeIndexBeyondTwenty() {
        val body = (1..45).joinToString(" ") { "$it" }
        val d = Masker.maskDetailed(body)
        assertEquals((1..45).map { "$it" }, d.raw)
    }

    @Test
    fun parsesNumbers() {
        assertEquals(147170.2031, Variables.parseNumber("147,170.2031MB")!!, 1e-9)
        assertEquals(96.1, Variables.parseNumber("96.1%")!!, 1e-9)
        assertEquals(-3.0, Variables.parseNumber("-3초")!!, 1e-9)
        assertNull(Variables.parseNumber("abc"))
    }

    @Test
    fun suggestsNamesForQueue() {
        val pattern = "[W][<TS>] [rnexia01] IRS QDepth <*> : <NUM> (FS Usage <NUM> %)"
        val body = "[Web발신] [W][13:32:28] [rnexia01] IRS QDepth DEID2 : 5765 (FS Usage 41 %)"
        val defs = Variables.suggest(pattern, body)
        assertEquals(listOf("대상", "큐길이", "FS사용률"), defs.map { it.name })
        assertEquals(listOf("T1", "N1", "N2"), defs.map { it.code })
        assertTrue(defs[0].isKey)
        val v = Variables.values(pattern, defs, body)
        assertEquals(5765.0, v.numbers["큐길이"]!!, 0.0)
        assertEquals("DEID2", v.targetKey)
        assertEquals("[W][<TS>] [rnexia01] IRS QDepth {T1} : {N1} (FS Usage {N2} %)", Variables.display(pattern, defs))
        assertEquals(v, VarValues.decode(v.encode(), v.targetKey))
    }

    @Test
    fun suggestsNamesForTablespaceAndQueueCount() {
        val ts = Variables.suggest(
            "[W][<TS>] DOSPR SPRM_DAT_TBS USAGE : <NUM> (FREE:<NUM>)",
            "[W][13:18:21] DOSPR SPRM_DAT_TBS USAGE : 96.1% (FREE:1,170MB)",
        )
        assertEquals(listOf("사용률", "여유공간"), ts.map { it.name })
        val q = Variables.suggest(
            "[W][<TS>] 뱅킹(bnexia01) 턱시도큐 알람 <*> 현재 <NUM> 건",
            "[W][13:18:21] 뱅킹(bnexia01) 턱시도큐 알람 txuzm01 현재 120 건",
        )
        assertEquals(listOf("서버", "큐길이"), q.map { it.name })
    }

    @Test
    fun similarMatchSkipsDifferentTokens() {
        // 템플릿 토큰과 모양이 다르면 그 자리 값은 뽑지 않는다
        val raw = Variables.extract("a <NUM> b:<NUM>", "a 1 c:2")
        assertEquals(mapOf("1:0" to "1"), raw)
    }
}
