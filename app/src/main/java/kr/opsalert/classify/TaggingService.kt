package kr.opsalert.classify

import androidx.room.withTransaction
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.Masker
import kr.opsalert.classifier.CategoryHints
import kr.opsalert.classifier.ConditionSpec
import kr.opsalert.classifier.Tier
import kr.opsalert.classifier.ValueOp
import kr.opsalert.classifier.VolumeRule
import kr.opsalert.classifier.ValueRule
import kr.opsalert.classifier.VarDef
import kr.opsalert.classifier.VarDefCodec
import kr.opsalert.classifier.Variables
import kr.opsalert.classifier.TagKey
import kr.opsalert.classifier.TagKind
import kr.opsalert.classifier.TagRuleMode
import kr.opsalert.classifier.TagSuggestion
import kr.opsalert.classifier.TemplateMatcher
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.TagEntity
import kr.opsalert.data.db.TagRejectEntity
import kr.opsalert.data.db.TagRuleEntity
import kr.opsalert.data.db.TemplateEntity
import kr.opsalert.data.db.TemplateTagEntity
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
    /** 본문으로 추천한 카테고리(현상) */
    val categoryHints: List<CategoryHints.Hint>,
    /** 변수 정의 (저장된 것 또는 추천) */
    val varDefs: List<VarDef>,
    /** 이 카테고리에 이미 걸린 변수 조건 */
    val varConditions: Map<String, VarCondition>,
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
    /** 변수 정의. null = 자동 추천 */
    val varDefs: List<VarDef>? = null,
    /** 변수 이름 -> 값 조건 (카테고리 조건으로 저장) */
    val varConditions: Map<String, VarCondition> = emptyMap(),
)

/** 태깅 화면의 변수 줄에서 바로 거는 값 조건. op = null 이면 조건 없음 */
data class VarCondition(
    val op: ValueOp?,
    val number: Double? = null,
    val percentile: Int = 95,
    val level: Level = Level.H,
    /** TEXT_IN / TEXT_NOT_IN 값 목록 (줄마다 하나) */
    val text: String? = null,
    /** 반복 발생 (같은 대상 N분 안에 M회) */
    val repeat: VolumeRule? = null,
) {
    val active: Boolean get() = op != null || repeat != null

    fun rule(name: String): ValueRule? = op?.let { ValueRule(name, it, number, text, percentile) }

    fun spec(name: String, categoryId: Long?, id: Long = 0, enabled: Boolean = true) = ConditionSpec(
        id = id, name = conditionName(name), tier = Tier.CATEGORY, categoryId = categoryId,
        useValue = op != null, valueRules = listOfNotNull(rule(name)),
        volume = repeat, combine = kr.opsalert.classifier.Combine.OR, level = level, enabled = enabled,
    )

    companion object {
        fun conditionName(varName: String) = "$varName 조건"
    }
}

data class TaggingResult(val templateId: Long, val moved: Int, val merged: Boolean)

/** 3단계: 미분류 템플릿 태깅, 카테고리 이동, 카테고리·태그 관리. */
@Singleton
class TaggingService @Inject constructor(
    private val db: AppDatabase,
    private val tagService: TagService,
    private val variables: VariableService,
    private val monitor: MonitorService,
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
        val defs = examples.firstOrNull()?.let {
            VarDefCodec.resolve(t.varDefs, t.pattern, it, category.name.takeIf { category.id != CategoryEntity.UNCLASSIFIED_ID })
        }.orEmpty()
        return TaggingDraft(
            template = t,
            category = category,
            examples = examples,
            messageCount = messageDao.forTemplate(templateId).size,
            suggestions = suggestions,
            customTags = tagDao.templateTags(templateId).filter { it.kind == TagKind.CUSTOM }.map { it.name },
            categoryHints = examples.firstOrNull()?.let { CategoryHints.suggest(it) }.orEmpty(),
            varDefs = defs,
            varConditions = varConditions(category.id, defs.map { it.name }),
        )
    }

    suspend fun varConditions(categoryId: Long, names: List<String>): Map<String, VarCondition> {
        if (categoryId == CategoryEntity.UNCLASSIFIED_ID) return emptyMap()
        return names.mapNotNull { n ->
            val c = db.conditionDao().findNamed(categoryId, VarCondition.conditionName(n)) ?: return@mapNotNull null
            val spec = ConditionMapper.toSpec(c)
            val v = spec.valueRules.firstOrNull()
            if (v == null && spec.volume == null) return@mapNotNull null
            n to VarCondition(v?.op, v?.number, v?.percentile ?: 95, spec.level, v?.text, spec.volume)
        }.toMap()
    }

    /** 변수 통계·미리보기용 최근 문자 (받은 시각, 본문) */
    suspend fun samples(templateId: Long, limit: Int = 1500): List<Pair<Long, String>> =
        messageDao.latestForTemplate(templateId, limit).map { it.receivedAt to it.body }

    /** 패턴을 바꿨을 때의 변수 추천 */
    fun suggestVars(pattern: String, example: String, categoryName: String?): List<VarDef> =
        Variables.suggest(pattern, example, categoryName)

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
        val example = messageDao.latestForTemplate(t.id, 1).firstOrNull()?.body
        val defs = req.varDefs ?: example?.let { Variables.suggest(target.pattern, it, categoryDao.get(categoryId)?.name) }
        target = target.copy(
            categoryId = categoryId, levelOverride = req.levelOverride, enabled = true,
            varDefs = defs?.let { VarDefCodec.encode(it) } ?: target.varDefs,
        )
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

        // 4) 변수 값 조건 -> 카테고리 조건 "이름 조건"
        if (categoryId != CategoryEntity.UNCLASSIFIED_ID) {
            for ((name, vc) in req.varConditions) {
                val cname = VarCondition.conditionName(name)
                val existing = db.conditionDao().findNamed(categoryId, cname)
                if (!vc.active) {
                    existing?.let { db.conditionDao().delete(it.condition.id) }
                    continue
                }
                monitor.save(vc.spec(name, categoryId, existing?.condition?.id ?: 0, existing?.condition?.enabled ?: true))
            }
        }

        // 5) 이 유형의 문자 전부 다시 판정 (카테고리·등급·태그·변수·조건)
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

    // ---- 변수·평소값 ----

    suspend fun saveVarDefs(templateId: Long, defs: List<VarDef>) {
        templateDao.setVarDefs(templateId, VarDefCodec.encode(defs))
        variables.reextract(templateId)
    }

    // ---- 태그 ----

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
            ).also { monitor.onCategoryCreated(it, name) }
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

    /**
     * 이 유형의 지난 문자를 다시 판정한다: 카테고리·기본 등급·태그·변수, 그리고 조건(알림 상태는 바꾸지 않음).
     */
    private suspend fun reevaluateTemplate(templateId: Long) {
        val t = templateDao.get(templateId) ?: return
        val category = categoryDao.get(t.categoryId) ?: categoryDao.get(CategoryEntity.UNCLASSIFIED_ID)!!
        val snap = tagService.snapshot()
        val messages = messageDao.forTemplate(templateId)
        val defs = messages.firstOrNull()?.let { variables.defsFor(t, category.name, it.body) }.orEmpty()
        val d = LevelPolicy.base(category, t.levelOverride)
        messages.forEach { m ->
            val tags = snap.tagIdsFor(m.body, t.id)
            messageDao.reclassify(m.id, t.id, category.id, d.level, d.by)
            val (vars, key) = variables.values(t, defs, m.body)
            messageDao.setVars(m.id, vars, key)
            tagDao.clearMessageTags(m.id)
            tagService.saveMessageTags(m.id, tags)
        }
        messages.sortedBy { it.receivedAt }.forEach { monitor.rejudge(it.id, d.level, d.by, category.name) }
    }
}
