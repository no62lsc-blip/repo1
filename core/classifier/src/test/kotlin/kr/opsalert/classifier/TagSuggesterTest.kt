package kr.opsalert.classifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagSuggesterTest {
    private fun keys(list: List<TagSuggestion>) = list.map { it.key.display }
    private fun checked(list: List<TagSuggestion>) = list.filter { it.preselected }.map { it.key.display }

    @Test
    fun `괄호 안 이름은 서버와 서버군으로 체크된 채 추천`() {
        val s = TagSuggester().suggest("[Web발신]\n[W][10:20:33] (collector01) 로그컬렉터 프로세스 Down: agent10")
        assertTrue(checked(s).containsAll(listOf("서버:collector01", "서버군:collector*")))
        // 현상은 태그가 아니라 카테고리 추천
        assertEquals("프로세스다운", CategoryHints.suggest("[W][10:20:33] (collector01) 프로세스 Down: agent10").first().name)
        // 시각 머리말과 Down 같은 흔한 단어는 태그가 아님
        assertFalse(keys(s).any { it.contains("Down") || it.contains(":W") })
        // 서버군 규칙은 숫자 모양
        assertEquals("collector#", s.first { it.key.kind == TagKind.HOST_GROUP }.ruleValue)
    }

    @Test
    fun `대문자 이름은 맨 앞이거나 여러 유형에 반복될 때만 체크`() {
        val lead = TagSuggester().suggest("[W][10:00:20] DBBETA TS_ORDER_D01 USAGE : 90.0% (FREE:1,024.5MB)")
        assertTrue("DB:DBBETA" in checked(lead))
        val body = "[W][10:00:20] TS_ORDER_D01 of DBBETA tablespace USAGE : 90.0% (FREE:1,024.5MB)"
        val once = TagSuggester(templateFrequency = { 1 }).suggest(body)
        val db = once.first { it.key == TagKey(TagKind.DB, "DBBETA") }
        assertFalse(db.preselected)
        val many = TagSuggester(templateFrequency = { if (it == "DBBETA") 3 else 0 }).suggest(body)
        assertTrue(many.first { it.key == TagKey(TagKind.DB, "DBBETA") }.preselected)
        // 밑줄 이름은 대상, 체크 안 됨. 테이블스페이스는 카테고리 추천(L)
        val target = many.first { it.key.kind == TagKind.TARGET }
        assertEquals("TS_ORDER_D01", target.key.name)
        assertFalse(target.preselected)
        assertEquals(Level.L, CategoryHints.suggest(body).first().defaultLevel)
        assertEquals("테이블스페이스", CategoryHints.suggest(body).first().name)
        assertFalse(keys(many).any { it.endsWith(":USAGE") || it.endsWith(":FREE") })
    }

    @Test
    fun `거절한 태그는 다시 추천하지 않음`() {
        val body = "[W][20:30:11] [dbhost01_ Error ] sqlFunc0 ( 3 )"
        val first = TagSuggester().suggest(body)
        assertTrue("서버:dbhost01" in checked(first))
        val again = TagSuggester(rejected = setOf(TagKey(TagKind.HOST, "dbhost01").storageKey)).suggest(body)
        assertFalse("서버:dbhost01" in keys(again))
        assertTrue("서버군:dbhost*" in keys(again))
    }

    @Test
    fun `학습한 규칙은 다른 문자에서도 맨 앞에 체크`() {
        val learned = listOf(
            TagRuleRef(7, TagRuleMode.FAMILY, "dbhost#") to TagKey(TagKind.HOST_GROUP, "dbhost*"),
            TagRuleRef(8, TagRuleMode.EXACT, "DBALPHA") to TagKey(TagKind.DB, "DBALPHA"),
        )
        val s = TagSuggester(learned).suggest("[W][23:33:05] DB ERR-dbhost09 ORA-00060: deadlock detected")
        assertEquals("서버군:dbhost*", s.first().key.display)
        assertEquals(7L, s.first().knownTagId)
        assertEquals(listOf("데드락", "오라클오류"), CategoryHints.suggest("ORA-00060: deadlock detected").map { it.name })
        assertFalse("DB:DBALPHA" in keys(s))
    }

    @Test
    fun `태그 매처는 정확·숫자묶음·키워드 규칙을 모두 적용`() {
        val m = TagMatcher(
            listOf(
                TagRuleRef(1, TagRuleMode.EXACT, "DBALPHA"),
                TagRuleRef(2, TagRuleMode.FAMILY, "dbhost#"),
                TagRuleRef(3, TagRuleMode.KEYWORD, "(?i)deadlock"),
                TagRuleRef(4, TagRuleMode.KEYWORD, "[잘못된"),
            ),
        )
        assertEquals(setOf(1L), m.match("[W][13:03:23] DBALPHA TS_ORDER_I01 USAGE : 93.3%"))
        assertEquals(setOf(2L, 3L), m.match("[W][23:33:05] DB ERR-dbhost12 ORA-00060: deadlock detected"))
        assertEquals(emptySet<Long>(), m.match("[W][13:03:23] DBALPHAX 정상"))
    }

    @Test
    fun `샘플 전체에서 추천이 비지 않고 시각 머리말을 태그로 쓰지 않음`() {
        val suggester = TagSuggester()
        Samples.load().forEach { line ->
            val s = suggester.suggest(line.body)
            assertFalse(line.body, s.any { it.key.name == "W" || it.key.name.contains(":") })
        }
    }
}
