package kr.opsalert.classifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateMinerTest {
    private val samples = Samples.load()
    private val clusters = TemplateMiner().mine(samples.map { TemplateMiner.Input(it.index, it.sender, it.body) })
    private val patterns = clusters.map { it.pattern }

    @Test
    fun everyMessageLandsInExactlyOneCluster() {
        assertEquals(samples.size, clusters.sumOf { it.count })
        assertEquals(samples.size, clusters.flatMap { it.memberKeys }.toSet().size)
    }

    @Test
    fun hostNameDifferencesBecomeWildcards() {
        // 단어 안에서 바뀌는 조각만 변수가 된다
        assertTrue(patterns.toString(), "[W][<TS>] (collector<*>) 로그컬렉터 프로세스 Down: agent<*>" in patterns)
        assertTrue(patterns.toString(), "[W][<TS>] app<*>LongTran : BATCH job<*>x <NUM> 초" in patterns)
    }

    @Test
    fun severityWordsStaySeparate() {
        assertTrue(patterns.toString(), patterns.any { "Error ]" in it })
        assertTrue(patterns.toString(), patterns.any { "Severe ]" in it })
        assertTrue(patterns.none { it.contains("Error") && it.contains("Severe") })
    }

    @Test
    fun clustersAreSplitBySender() {
        assertTrue(clusters.any { it.sender == "15990000" })
        assertTrue(clusters.filter { it.sender == "15990000" }.all { it.count == 1 })
    }

    @Test
    fun clusterKeepsUpToThreeExamples() {
        assertTrue(clusters.all { it.examples.size in 1..3 })
    }

    @Test
    fun minedTemplatesMatchTheirOwnMessagesExactly() {
        val refs = clusters.mapIndexed { i, c -> TemplateRef(i.toLong(), c.sender, c.pattern) }
        val matcher = TemplateMatcher(refs)
        samples.forEach { s ->
            assertEquals(s.body, MatchKind.EXACT, matcher.match(s.sender, s.body).kind)
        }
    }

    @Test
    fun neverMergesIntoMostlyWildcardTemplates() {
        clusters.forEach { assertTrue(it.pattern, TemplateMiner.literalRatio(it.tokens) >= 0.5) }
    }

    @Test
    fun absorbsNewVariantIntoUnclassifiedOnly() {
        val unclassified = listOf(TemplateRef(10, "15880000", "[W][<TS>] (collector01) 로그컬렉터 프로세스 Down: agent10"))
        val tokens = Masker.maskTokens("[W][01:02:03] (collector07) 로그컬렉터 프로세스 Down: agent99")
        val absorbed = TemplateMiner.absorbIntoUnclassified(unclassified, tokens)
        assertNotNull(absorbed)
        assertEquals("[W][<TS>] (collector<*>) 로그컬렉터 프로세스 Down: agent<*>", absorbed!!.second)

        val unrelated = Masker.maskTokens("[W][01:02:03] 전혀 다른 문자 입니다 오늘 끝")
        assertNull(TemplateMiner.absorbIntoUnclassified(unclassified, unrelated))
    }
}
