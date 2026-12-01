package kr.opsalert.classifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TemplateMatcherTest {
    private val usage = TemplateRef(1, "15880000", "[W][<TS>] DBALPHA <*> USAGE : <NUM> (FREE:<NUM>)")
    private val queue = TemplateRef(2, "15880000", "[W][<TS>] 큐 알람 <*> 현재 <NUM> 건")
    private val queueSpecific = TemplateRef(3, "15880000", "[W][<TS>] 큐 알람 queue0x 현재 <NUM> 건")
    private val matcher = TemplateMatcher(listOf(usage, queue, queueSpecific))

    @Test
    fun exactMatchWithWildcard() {
        val r = matcher.match("15880000", "[Web발신]\n[W][10:00:20] DBALPHA TS_X USAGE : 90% (FREE:1MB)")
        assertEquals(MatchKind.EXACT, r.kind)
        assertEquals(1L, r.template?.id)
    }

    @Test
    fun exactPrefersMostSpecificTemplate() {
        val r = matcher.match("15880000", "[W][00:00:00] 큐 알람 queue0x 현재 100 건")
        assertEquals(MatchKind.EXACT, r.kind)
        assertEquals(3L, r.template?.id)
    }

    @Test
    fun similarMatchSuggestsGeneralization() {
        // DB 이름만 다름: 고정 토큰 6개 중 5개 일치 = 0.83
        val r = matcher.match("15880000", "[W][10:00:20] DBBETA TS_X USAGE : 90% (FREE:1MB)")
        assertEquals(MatchKind.SIMILAR, r.kind)
        assertEquals(1L, r.template?.id)
        assertEquals("[W][<TS>] <*> <*> USAGE : <NUM> (FREE:<NUM>)", r.generalization)
    }

    @Test
    fun belowThresholdIsUnmatched() {
        val r = matcher.match("15880000", "[W][10:00:20] DBBETA TS_X CPU : 90% (FREE:1MB)")
        assertEquals(MatchKind.NONE, r.kind)
        assertNull(r.template)
    }

    @Test
    fun otherSenderNeverMatches() {
        val r = matcher.match("15990000", "[W][10:00:20] DBALPHA TS_X USAGE : 90% (FREE:1MB)")
        assertEquals(MatchKind.NONE, r.kind)
    }

    @Test
    fun thresholdIsConfigurable() {
        val strict = TemplateMatcher(listOf(usage), similarityThreshold = 0.9)
        assertEquals(
            MatchKind.NONE,
            strict.match("15880000", "[W][10:00:20] DBBETA TS_X USAGE : 90% (FREE:1MB)").kind,
        )
    }
}
