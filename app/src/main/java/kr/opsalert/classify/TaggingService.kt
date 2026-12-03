package kr.opsalert.classify

import androidx.room.withTransaction
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.Masker
import kr.opsalert.classifier.MatchType
import kr.opsalert.classifier.TagKey
import kr.opsalert.classifier.TagKind
import kr.opsalert.classifier.TagRuleMode
import kr.opsalert.classifier.TagSuggestion
import kr.opsalert.classifier.TemplateMatcher
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.LevelRuleEntity
import kr.opsalert.data.db.TagEntity
import kr.opsalert.data.db.TagRejectEntity
import kr.opsalert.data.db.TagRuleEntity
import kr.opsalert.data.db.TemplateEntity
import kr.opsalert.data.db.TemplateTagEntity
import kr.opsalert.data.db.toRef
import javax.inject.Inject
import javax.inject.Singleton

/** 태깅 화면이 처음 열릴 때 필요한 것 */
data class TaggingDraft(
    val template: TemplateEntity,
    val category: CategoryEntity,
    /** 최근 문자 (최대 3건) */
    val examples: List<String>,
    val messageCount: Int,
    val suggestions: List<TagSuggestion>,
    /** 템플릿에 직접 붙인 사용자 태그 */
    val customTags: List<String>,
)

data class TaggingRequest(
    val templateId: Long,
    val pattern: String,
    /** null = 미분류 */
    val category: CategoryChoice?,
    val levelOverride: Level?,
    val accepted: List<TagSuggestion>,
    val rejected: List<TagSuggestion>,
    val customTags: List<String>,
    /** 같은 발신번호의 미분류 문자 중 새 패턴에 맞는 것도 이 유형으로 옮긴다 */
    val moveMatching: Boolean,
)

data class TaggingResult(val templateId: Long, val moved: Int, val merged: Boolean)

/** 3단계: 미분류 템플릿 태깅, 카테고리 이동, 카테고리·태그 관리. */
@Singleton
class TaggingService @Inject constructor(
    private val db: AppDatabase,
    private val tagService: TagService,
) {
    private val templateDao get() = db.templateDao()
    private val messageDao get() = db.messageDao()
    private val categoryDao get() = db.categoryDao()
    private val tagDao get() = db.tagDao()

    suspend fun load(templateId: Long): TaggingDraft? {
        val t = templateDao.get(templateId) ?: return null
        val examples = messageDao.latestForTemplate(templateId, 3).map { it.body }
        val category = categoryDao.get(t.categoryId) ?: categoryDao.get(CategoryEntity.UNCLASSIFIED_ID)!!
        val suggestions = examples.firstOrNull()?.let { tagService.suggest(it) }.orEmpty()
        return TaggingDraft(
            template = t,
            category = category,
            examples = examples,
            messageCount = messageDao.forTemplate(templateId).size,
            suggestions = suggestions,
            customTags = tagDao.templateTags(templateId).filter { it.kind == TagKind.CUSTOM }.map { it.name },
        )
    }

    /** 패턴을 바꾸면 같은 발신번호의 미분류 문자 몇 건이 더 맞는지 */
    suspend fun preview(templateId: Long, pattern: String): Int {
        val t = templateDao.get(templateId) ?: return 0
        val tokens = Masker.tokens(pattern)
        return messageDao.forSenderInCategory(t.sender, CategoryEntity.UNCLASSIFIED_ID)
            .count { it.templateId != templateId && TemplateMatcher.exact(tokens, Masker.maskTokens(it.body)) }
    }

    suspend fun save(req: TaggingRequest): TaggingResult = db.withTransaction {
        val t = templateDao.get(req.templateId) ?: error("template ${req.templateId} not found")
        val categoryId = resolveCategory(req.category)
        var target = t
        var merged = false

        // 1) 패턴 변경. 같은 패턴의 템플릿이 이미 있으면 그쪽으로 합친다.
        if (req.pattern != t.pattern) {
            val existing = templateDao.find(t.sender, req.pattern)
            if (existing != null && existing.id != t.id) {
                absorbTemplate(from = t, into = existing)
                target = existing
                merged = true
            } else {
                target = t.copy(pattern = req.pattern)
            }
        }
        target = target.copy(categoryId = categoryId, levelOverride = req.levelOverride, enabled = true)
        templateDao.update(target)

        // 2) 태그 학습
        var rulesChanged = false
        for (s in req.accepted) {
            if (s.knownTagId != null) continue
            val tagId = upsertTag(s.key)
            if (tagDao.insertRule(TagRuleEntity(tagId = tagId, mode = s.mode, value = s.ruleValue)) > 0) rulesChanged = true
            tagDao.deleteReject(s.key.storageKey)
        }
        for (s in req.rejected) {
            if (s.knownTagId == null) tagDao.insertReject(TagRejectEntity(s.key.storageKey))
        }
        tagDao.clearTemplateTags(target.id)
        req.customTags.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { name ->
            tagDao.insertTemplateTag(TemplateTagEntity(target.id, upsertTag(TagKey(TagKind.CUSTOM, name))))
        }

        // 3) 맞는 미분류 문자 옮기기
        var moved = 0
        if (req.moveMatching) {
            val tokens = Masker.tokens(target.pattern)
            templateDao.forSenderInCategory(t.sender, CategoryEntity.UNCLASSIFIED_ID)
                .filter { it.id != target.id && TemplateMatcher.exact(tokens, Masker.tokens(it.pattern)) }
                .forEach { other ->
                    moved += messageDao.forTemplate(other.id).size
                    absorbTemplate(from = other, into = target)
                }
            messageDao.forSenderInCategory(t.sender, CategoryEntity.UNCLASSIFIED_ID)
                .filter { it.templateId != target.id && TemplateMatcher.exact(tokens, Masker.maskTokens(it.body)) }
                .forEach {
                    messageDao.reclassify(it.id, target.id, it.categoryId, it.level, it.classifiedBy)
                    moved++
                }
        }

        // 4) 이 유형의 문자 전부 다시 판정 (카테고리·등급·태그)
        if (rulesChanged) tagService.rebuildAll()
        reevaluateTemplate(target.id)
        TaggingResult(target.id, moved, merged)
    }

    /** 여러 템플릿을 한 카테고리로. movePast = 지난 문자도 옮기고 등급을 다시 판정 */
    suspend fun moveTemplates(templateIds: Collection<Long>, choice: CategoryChoice?, movePast: Boolean) =
        db.withTransaction {
            val categoryId = resolveCategory(choice)
            templateIds.forEach { id ->
                val t = templateDao.get(id) ?: return@forEach
                templateDao.update(t.copy(categoryId = categoryId))
                if (movePast) reevaluateTemplate(id)
            }
        }

    suspend fun setTemplateEnabled(id: Long, enabled: Boolean) = templateDao.setEnabled(id, enabled)

    // ---- 카테고리 ----

    suspend fun updateCategory(category: CategoryEntity) = categoryDao.update(category)

    /** 템플릿이 남아 있으면 지울 수 없다. 남은 문자는 미분류로. */
    suspend fun deleteCategory(id: Long): Boolean = db.withTransaction {
        val c = categoryDao.get(id) ?: return@withTransaction false
        if (c.isSystem || templateDao.countInCategory(id) > 0) return@withTransaction false
        messageDao.releaseCategory(id)
        categoryDao.delete(c)
        true
    }

    /** @return 정규식이 잘못되면 false */
    suspend fun addLevelRule(categoryId: Long, type: MatchType, expression: String, level: Level): Boolean {
        val expr = expression.trim()
        if (expr.isEmpty()) return false
        if (type == MatchType.REGEX && runCatching { Regex(expr) }.isFailure) return false
        val priority = (db.levelRuleDao().forCategory(categoryId).maxOfOrNull { it.priority } ?: 0) + 1
        db.levelRuleDao().insert(LevelRuleEntity(categoryId = categoryId, matchType = type, expression = expr, level = level, priority = priority))
        return true
    }

    suspend fun deleteLevelRule(id: Long) = db.levelRuleDao().delete(id)

    // ---- 태그 ----

    suspend fun setTagLevel(tagId: Long, level: Level?) {
        val t = tagDao.get(tagId) ?: return
        tagDao.update(t.copy(level = level))
    }

    suspend fun deleteTag(tagId: Long) = db.withTransaction {
        val t = tagDao.get(tagId) ?: return@withTransaction
        tagDao.delete(tagId)
        // 다시 자동 추천되지 않도록 거절 목록에 넣는다
        tagDao.insertReject(TagRejectEntity(t.key.storageKey))
    }

    suspend fun deleteTagRule(ruleId: Long) = db.withTransaction {
        tagDao.deleteRule(ruleId)
        tagService.rebuildAll()
    }

    /** 사용자 키워드 태그: 본문에 키워드가 있으면 붙는다 */
    suspend fun addKeywordTag(name: String, keyword: String): Boolean = db.withTransaction {
        val n = name.trim()
        val k = keyword.trim()
        if (n.isEmpty() || k.isEmpty()) return@withTransaction false
        val id = upsertTag(TagKey(TagKind.CUSTOM, n))
        tagDao.insertRule(TagRuleEntity(tagId = id, mode = TagRuleMode.KEYWORD, value = "(?i)" + Regex.escape(k)))
        tagService.rebuildAll()
        true
    }

    suspend fun clearRejects() = tagDao.clearRejects()

    // ---- 내부 ----

    private suspend fun resolveCategory(choice: CategoryChoice?): Long = when (choice) {
        null -> CategoryEntity.UNCLASSIFIED_ID
        is CategoryChoice.Existing -> choice.categoryId
        is CategoryChoice.New -> {
            val name = choice.name.trim()
            categoryDao.findByName(name)?.id ?: categoryDao.insert(
                CategoryEntity(name = name, color = CategoryPalette.next(categoryDao.all().size), defaultLevel = choice.level),
            )
        }
    }

    private suspend fun upsertTag(key: TagKey): Long =
        tagDao.find(key.kind, key.name)?.id ?: tagDao.insert(TagEntity(kind = key.kind, name = key.name)).let { id ->
            if (id > 0) id else tagDao.find(key.kind, key.name)!!.id
        }

    /** from 템플릿의 문자·적중 수·사용자 태그를 into 로 옮기고 from 을 지운다 */
    private suspend fun absorbTemplate(from: TemplateEntity, into: TemplateEntity) {
        messageDao.forTemplate(from.id).forEach {
            messageDao.reclassify(it.id, into.id, it.categoryId, it.level, it.classifiedBy)
        }
        tagDao.templateTags(from.id).forEach { tagDao.insertTemplateTag(TemplateTagEntity(into.id, it.id)) }
        templateDao.hit(into.id, from.lastSeen, from.hitCount.toInt(), from.firstSeen)
        templateDao.delete(from.id)
    }

    private suspend fun reevaluateTemplate(templateId: Long) {
        val t = templateDao.get(templateId) ?: return
        val category = categoryDao.get(t.categoryId) ?: categoryDao.get(CategoryEntity.UNCLASSIFIED_ID)!!
        val rules = db.levelRuleDao().forCategory(category.id).map { it.toRef() }
        val snap = tagService.snapshot()
        messageDao.forTemplate(templateId).forEach { m ->
            val tags = snap.tagsFor(m.body, t.id)
            val d = LevelPolicy.decide(m.body, category, rules, t.levelOverride, tags)
            messageDao.reclassify(m.id, t.id, category.id, d.level, d.by)
            tagDao.clearMessageTags(m.id)
            tagService.saveMessageTags(m.id, tags.map { it.id })
        }
    }
}
