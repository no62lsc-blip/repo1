package kr.opsalert.classify

import kr.opsalert.classifier.ClassifiedBy
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.Masker
import kr.opsalert.classifier.TagMatcher
import kr.opsalert.classifier.TagSuggester
import kr.opsalert.classifier.TagSuggestion
import kr.opsalert.classifier.TagTerms
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.MessageTagEntity
import kr.opsalert.data.db.TagEntity
import kr.opsalert.data.db.TemplateEntity
import kr.opsalert.classifier.VarDef
import kr.opsalert.classifier.VarDefCodec
import kr.opsalert.classifier.Variables
import kr.opsalert.data.db.toRef
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 기본 등급: 템플릿 지정 > 카테고리 기본. 미분류는 항상 H.
 * 그 위에 사용자 지정 조건(MonitorService)이 등급·억제·발생량을 더한다.
 */
object LevelPolicy {
    data class Result(val level: Level, val by: ClassifiedBy)

    fun base(category: CategoryEntity, levelOverride: Level?): Result =
        if (category.id == CategoryEntity.UNCLASSIFIED_ID) {
            Result(Level.H, ClassifiedBy.UNMATCHED)
        } else {
            Result(levelOverride ?: category.defaultLevel, ClassifiedBy.TEMPLATE)
        }
}

/** 템플릿 변수 정의와 값 뽑기 */
@Singleton
class VariableService @Inject constructor(private val db: AppDatabase) {
    /** 저장된 정의 (없거나 템플릿이 바뀌었으면 추천해서 저장) */
    suspend fun defsFor(t: TemplateEntity, categoryName: String?, example: String): List<VarDef> {
        val defs = VarDefCodec.resolve(t.varDefs, t.pattern, example, categoryName)
        val enc = VarDefCodec.encode(defs)
        if (enc != t.varDefs) db.templateDao().setVarDefs(t.id, enc)
        return defs
    }

    fun values(t: TemplateEntity, defs: List<VarDef>, body: String): Pair<String?, String> {
        val v = Variables.values(t.pattern, defs, body)
        return v.encode().ifEmpty { null } to (v.targetKey ?: "t${t.id}")
    }

    /** 정의가 바뀐 뒤 이 템플릿 문자의 값을 다시 뽑는다 */
    suspend fun reextract(templateId: Long) {
        val t = db.templateDao().get(templateId) ?: return
        val defs = VarDefCodec.decode(t.varDefs) ?: return
        db.messageDao().forTemplate(templateId).forEach { m ->
            val (vars, key) = values(t, defs, m.body)
            db.messageDao().setVars(m.id, vars, key)
        }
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
