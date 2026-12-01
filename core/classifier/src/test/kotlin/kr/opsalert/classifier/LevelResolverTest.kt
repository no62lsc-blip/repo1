package kr.opsalert.classifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LevelResolverTest {
    private val critical = LevelRuleRef(1, MatchType.KEYWORD, "critical", Level.H, priority = 1)
    private val over95 = LevelRuleRef(2, MatchType.REGEX, "USAGE : (9[5-9]|100)(\\.\\d+)?%", Level.H, priority = 2)
    private val info = LevelRuleRef(3, MatchType.KEYWORD, "USAGE", Level.L, priority = 3)

    @Test
    fun firstMatchingRuleByPriorityWins() {
        val d = LevelResolver.resolve("[W] DB USAGE : 96.1%", listOf(info, over95, critical), Level.M, Level.M)
        assertEquals(Level.H, d.level)
        assertEquals(2L, d.rule?.id)
    }

    @Test
    fun keywordIsCaseInsensitive() {
        assertEquals(Level.H, LevelResolver.resolve("CRITICAL disk", listOf(critical), null, Level.L).level)
    }

    @Test
    fun templateOverrideBeforeCategoryDefault() {
        assertEquals(Level.L, LevelResolver.resolve("x", emptyList(), Level.L, Level.H).level)
        val d = LevelResolver.resolve("x", emptyList(), null, Level.H)
        assertEquals(Level.H, d.level)
        assertNull(d.rule)
    }

    @Test
    fun invalidRegexNeverMatches() {
        val bad = LevelRuleRef(9, MatchType.REGEX, "([", Level.H, 0)
        assertEquals(Level.M, LevelResolver.resolve("([", listOf(bad), null, Level.M).level)
    }

    @Test
    fun rulesSeeBodyWithoutCarrierPrefix() {
        val startsWith = LevelRuleRef(4, MatchType.REGEX, "^\\[W\\]", Level.H, 0)
        assertEquals(Level.H, LevelResolver.resolve("[Web발신]\n[W] x", listOf(startsWith), null, Level.L).level)
    }
}
