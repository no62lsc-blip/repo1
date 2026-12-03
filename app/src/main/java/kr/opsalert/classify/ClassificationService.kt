package kr.opsalert.classify

import android.database.sqlite.SQLiteConstraintException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kr.opsalert.classifier.ClassifiedBy
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.Masker
import kr.opsalert.classifier.MatchKind
import kr.opsalert.classifier.TemplateMatcher
import kr.opsalert.classifier.TemplateMiner
import kr.opsalert.classifier.TemplateRef
import kr.opsalert.data.db.CategoryDao
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.TemplateDao
import kr.opsalert.data.db.TemplateEntity
import kr.opsalert.data.repo.SettingsRepository
import javax.inject.Inject
import javax.inject.Singleton

data class Classification(
    val templateId: Long,
    val categoryId: Long,
    val level: Level,
    val classifiedBy: ClassifiedBy,
    val matchKind: MatchKind,
    /** 유사 일치일 때 템플릿 일반화 제안 (3단계 UI에서 사용) */
    val generalization: String? = null,
    val tagIds: Set<Long> = emptySet(),
    val vars: String? = null,
    val targetKey: String? = null,
    val categoryName: String = "",
)

/**
 * 실시간 수신 문자 한 건을 분류한다: 마스킹 -> 템플릿 매칭 -> 등급 결정.
 * 어떤 템플릿에도 맞지 않으면 미분류 템플릿에 흡수하거나 새 미분류 템플릿을 만든다.
 */
@Singleton
class ClassificationService @Inject constructor(
    private val templateDao: TemplateDao,
    private val categoryDao: CategoryDao,
    private val settings: SettingsRepository,
    private val tagService: TagService,
    private val variables: VariableService,
) {
    // 같은 새 유형이 동시에 두 건 와도 템플릿을 하나만 만들도록 직렬화
    private val mutex = Mutex()

    suspend fun classify(sender: String, body: String, at: Long): Classification = mutex.withLock {
        val templates = templateDao.forSender(sender)
        val byId = templates.associateBy { it.id }
        val refs = templates.map { TemplateRef(it.id, it.sender, it.pattern) }
        val result = TemplateMatcher(refs, settings.currentSimilarityThreshold()).match(sender, body)

        if (result.kind != MatchKind.NONE) {
            var t = byId.getValue(result.template!!.id)
            val generalized = result.generalization
            if (result.kind == MatchKind.SIMILAR &&
                t.categoryId == CategoryEntity.UNCLASSIFIED_ID &&
                generalized != null &&
                TemplateMiner.literalRatio(Masker.tokens(generalized)) >= TemplateMiner.DEFAULT_MIN_LITERAL_RATIO &&
                tryGeneralize(t.id, generalized, at)
            ) {
                // 아직 태깅하지 않은 미분류 템플릿은 유사 일치 시 바로 넓혀 미분류함을 깔끔하게 유지
                t = t.copy(pattern = generalized)
            } else {
                templateDao.hit(t.id, at)
            }
            return@withLock decide(t, body, result.kind, result.generalization)
        }

        // 아직 태깅하지 않은 미분류 템플릿 중 비슷한 것이 있으면 흡수 (카테고리가 정해진 템플릿은 건드리지 않음)
        val unclassified = refs.filter { byId.getValue(it.id).categoryId == CategoryEntity.UNCLASSIFIED_ID }
        TemplateMiner.absorbIntoUnclassified(unclassified, result.maskedTokens)?.let { (ref, pattern) ->
            if (tryGeneralize(ref.id, pattern, at)) {
                return@withLock decide(byId.getValue(ref.id).copy(pattern = pattern), body, MatchKind.NONE, null)
            }
        }

        val pattern = Masker.join(result.maskedTokens)
        val newTemplate = TemplateEntity(
            sender = sender,
            pattern = pattern,
            categoryId = CategoryEntity.UNCLASSIFIED_ID,
            hitCount = 1,
            firstSeen = at,
            lastSeen = at,
        )
        val id = templateDao.insert(newTemplate).takeIf { it > 0 }
            ?: templateDao.find(sender, pattern)!!.also { templateDao.hit(it.id, at) }.id
        decide(newTemplate.copy(id = id), body, MatchKind.NONE, null)
    }

    /** 패턴이 다른 템플릿과 겹치면(UNIQUE 위반) 넓히지 않고 false */
    private suspend fun tryGeneralize(id: Long, pattern: String, at: Long): Boolean = try {
        templateDao.generalizeAndHit(id, pattern, at)
        true
    } catch (e: SQLiteConstraintException) {
        false
    }

    private suspend fun decide(
        template: TemplateEntity,
        body: String,
        kind: MatchKind,
        generalization: String?,
    ): Classification {
        val category = categoryDao.get(template.categoryId)
            ?: categoryDao.get(CategoryEntity.UNCLASSIFIED_ID)!!
        val tags = tagService.snapshot().tagsFor(body, template.id)
        val d = LevelPolicy.base(category, template.levelOverride)
        val defs = variables.defsFor(template, category.name, body)
        val (vars, key) = variables.values(template, defs, body)
        return Classification(
            template.id, category.id, d.level, d.by, kind, generalization, tags.map { it.id }.toSet(),
            vars, key, category.name,
        )
    }
}
