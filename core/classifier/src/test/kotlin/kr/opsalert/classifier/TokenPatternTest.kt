package kr.opsalert.classifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenPatternTest {
    @Test
    fun segments() {
        assertEquals(listOf("saab", "03", "Long", "Tran"), TokenPattern.segments("saab03LongTran"))
        assertEquals(listOf("(", "FREE", ":", "<NUM>", ")"), TokenPattern.segments("(FREE:<NUM>)"))
        assertEquals(listOf("txuzm", "0001", "(", "uzm", "0206", "p", ")"), TokenPattern.segments("txuzm0001(uzm0206p)"))
        assertEquals(listOf("A", "|", "|", "B"), TokenPattern.segments("A||B"))
        assertEquals(listOf("Sync", "Ext", "Load"), TokenPattern.segments("SyncExtLoad"))
        assertEquals(listOf("saab", "<*>", "Long", "Tran"), TokenPattern.segments("saab<*>LongTran"))
        assertEquals(listOf("XML", "Parser"), TokenPattern.segments("XMLParser"))
    }

    @Test
    fun partialMatch() {
        assertTrue(TokenPattern.matches("saab<*>LongTran", "saab07LongTran"))
        assertFalse(TokenPattern.matches("saab<*>LongTran", "foo07LongTran"))
        assertFalse(TokenPattern.matches("saab<*>LongTran", "saabLongTran"))
        assertTrue(TokenPattern.matches("<*>", "anything"))
        assertTrue(TokenPattern.matches("<*>||<*>", "DOWN||STALE"))
        assertEquals(listOf("DOWN", "STALE"), TokenPattern.slotValues("<*>||<*>", "DOWN||STALE"))
        assertEquals(listOf("03", "53,965.1"), TokenPattern.slotValues("s<*>(FREE:<NUM>)", "s03(FREE:53,965.1)"))
        assertNull(TokenPattern.slotValues("saab<*>LongTran", "x"))
    }

    @Test
    fun generalize() {
        assertEquals("saab<*>LongTran", TokenPattern.generalize("saab03LongTran", "saab02LongTran"))
        assertEquals("saab<*>LongTran", TokenPattern.generalize("saab<*>LongTran", "saab32LongTran"))
        assertEquals("tem<*>b", TokenPattern.generalize("tem1101b", "tem1005b"))
        assertEquals("<*>", TokenPattern.generalize("DUIP1", "DEID2"))
        // 공통이 숫자뿐이면 의미 없는 부분 변수 대신 전체
        assertEquals("<*>", TokenPattern.generalize("x1", "y1"))
        assertEquals("<*>||STALE", TokenPattern.generalize("DOWN||STALE", "UP||STALE"))
        assertEquals("saab<*>LongTran", TokenPattern.infer(listOf("saab03LongTran", "saab02LongTran", "saab32LongTran")))
        assertEquals("DOSPR", TokenPattern.infer(listOf("DOSPR", "DOSPR")))
    }

    @Test
    fun wildcardRange() {
        assertEquals("<*>LongTran", TokenPattern.wildcardRange("saab03LongTran", 0, 1))
        assertEquals("saab<*>LongTran", TokenPattern.wildcardRange("saab03LongTran", 1, 1))
        assertEquals("<*>", TokenPattern.wildcardRange("saab03LongTran", 0, 3))
        assertEquals("<*>LongTran", TokenPattern.wildcardRange("saab<*>LongTran", 0, 0))
    }

    @Test
    fun partialVariables() {
        val pattern = "[W][<TS>] saab<*>LongTran : FTE_APP <*> <NUM> 초"
        val body = "[W][08:27:06] saab03LongTran : FTE_APP tem1101b 0.589 초"
        val defs = Variables.suggest(pattern, body)
        val byName = defs.associateBy { it.name }
        assertEquals(VarType.TEXT, byName.getValue("번호").type)
        assertTrue(byName.getValue("번호").isKey)
        val v = Variables.values(pattern, defs, body)
        assertEquals("03", v.texts["번호"])
        assertEquals(0.589, v.numbers["수행시간"]!!, 1e-9)
        assertTrue(Variables.display(pattern, defs).contains("saab{T1}LongTran"))
        // 다른 서버 번호는 다른 대상
        val v2 = Variables.values(pattern, defs, "[W][08:27:06] saab02LongTran : FTE_APP tem1101b 0.5 초")
        assertTrue(v.targetKey != v2.targetKey)
        // 부분 패턴은 매칭에도 쓰인다
        val m = TemplateMatcher(listOf(TemplateRef(1, "s", pattern))).match("s", "[W][09:00:00] saab32LongTran : FTE_APP x 1.2 초")
        assertEquals(MatchKind.EXACT, m.kind)
    }

    @Test
    fun keyValueNames() {
        val pattern = "[W][<TS>] meg6011p <NUM> 시 평균 host_time = <NUM>"
        val defs = Variables.suggest(pattern, "[W][13:00:00] meg6011p 13 시 평균 host_time = 0.0131")
        assertEquals(listOf("시각", "host_time"), defs.map { it.name })
    }

    @Test
    fun minerSplitsInsideWords() {
        val miner = TemplateMiner()
        val c = miner.mine(
            listOf(
                TemplateMiner.Input(1, "s", "[W][08:27:06] saab03LongTran : FTE_APP tem1101b 0.589 초"),
                TemplateMiner.Input(2, "s", "[W][08:28:06] saab02LongTran : FTE_APP tem1101b 0.9 초"),
            ),
        )
        assertEquals(1, c.size)
        assertEquals("[W][<TS>] saab<*>LongTran : FTE_APP tem1101b <NUM> 초", c[0].pattern)
    }
}
