package kr.opsalert.classify

import kr.opsalert.classifier.ClassifiedBy
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.LevelResolver
import kr.opsalert.classifier.LevelRuleRef
import kr.opsalert.classifier.Masker
import kr.opsalert.classifier.TagMatcher
import kr.opsalert.classifier.TagSuggester
import kr.opsalert.classifier.TagSuggestion
import kr.opsalert.classifier.TagTerms
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.MessageTagEntity
import kr.opsalert.data.db.TagEntity
import kr.opsalert.data.db.toRef
import javax.inject.Inject
import javax.inject.Singleton

/** 등급 결정: 카테고리 규칙·템플릿 지정·기본 등급으로 정한 뒤, 붙은 태그 중 더 높은 등급이 있으면 그것을 쓴다. */
object LevelPolicy {
    data class Result(val level: Level, val by: ClassifiedBy, val rule: LevelRuleRef?, val tag: TagEntity?)

    fun decide(
        body: String,
        category: CategoryEntity,
        rules: List<LevelRuleRef>,
        levelOverride: Level?,
        tags: Collection<TagEntity>,
    ): Result {
        val d = LevelResolver.resolve(body, rules, levelOverride, category.defaultLevel)
        val top = tags.filter { it.level != null }.maxByOrNull { it.level!! }
        if (top != null && top.level!! > d.level) return Result(top.level, ClassifiedBy.TAG, d.rule, top)
        val by = when {
            category.id == CategoryEntity.UNCLASSIFIED_ID -> ClassifiedBy.UNMATCHED
            d.rule != null -> ClassifiedBy.LEVEL_RULE
            else -> ClassifiedBy.TEMPLATE
        }
        return Result(d.level, by, d.rule, null)
    }
}

/** 태그 규칙 묶음 한 시점. 문자 여러 건에 태그를 붙일 때 한 번만 읽는다. */
class TagSnapshot(
    private val matcher: TagMatcher,
    private val templateTags: Map<Long, List<Long>>,
    val tags: Map<Long, TagEntity>,
) {
    fun tagIdsFor(body: String, templateId: Long?): Set<Long> =
        matcher.match(body) + (templateId?.let { templateTags[it] }.orEmpty())

    fun tagsFor(body: String, templateId: Long?): List<TagEntity> =
        tagIdsFor(body, templateId).mapNotNull { tags[it] }
}

@Singleton
class TagService @Inject constructor(private val db: AppDatabase) {
    private val dao get() = db.tagDao()

    suspend fun snapshot(): TagSnapshot = TagSnapshot(
        TagMatcher(dao.rules().map { it.toRef() }),
        dao.allTemplateTags().groupBy({ it.templateId }, { it.tagId }),
        dao.all().associateBy { it.id },
    )

    suspend fun saveMessageTags(messageId: Long, tagIds: Collection<Long>) {
        if (tagIds.isNotEmpty()) dao.insertMessageTags(tagIds.map { MessageTagEntity(messageId, it) })
    }

    /** 규칙이 바뀐 뒤 모든 문자의 태그를 다시 계산한다. 등급(과거 기록)은 바꾸지 않는다. */
    suspend fun rebuildAll() {
        val snap = snapshot()
        dao.clearAllMessageTags()
        var after = 0L
        while (true) {
            val page = db.messageDao().bodiesAfter(after, 1000)
            if (page.isEmpty()) break
            val links = page.flatMap { m -> snap.tagIdsFor(m.body, m.templateId).map { MessageTagEntity(m.id, it) } }
            if (links.isNotEmpty()) dao.insertMessageTags(links)
            after = page.last().id
        }
    }

    /** 템플릿 예시 문자로 태그 추천 */
    suspend fun suggest(body: String): List<TagSuggestion> {
        val tagsById = dao.all().associateBy { it.id }
        val learned = dao.rules().mapNotNull { r -> tagsById[r.tagId]?.let { r.toRef() to it.key } }
        val freq = HashMap<String, Int>()
        db.templateDao().allPatterns().forEach { p ->
            Masker.tokens(p).flatMap { tok -> TagTerms.extract(tok).map { it.text } }.toSet()
                .forEach { freq[it] = (freq[it] ?: 0) + 1 }
        }
        return TagSuggester(learned, dao.rejects().toSet()) { freq[it] ?: 0 }.suggest(body)
    }
}
