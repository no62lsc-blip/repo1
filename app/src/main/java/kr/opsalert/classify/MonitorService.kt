package kr.opsalert.classify

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kr.opsalert.classifier.AlertState
import kr.opsalert.classifier.BaselineStat
import kr.opsalert.classifier.BlackoutSpec
import kr.opsalert.classifier.ClassifiedBy
import kr.opsalert.classifier.CondKind
import kr.opsalert.classifier.ConditionSpec
import kr.opsalert.classifier.Grouper
import kr.opsalert.classifier.History
import kr.opsalert.classifier.IncidentState
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.MonitorEngine
import kr.opsalert.classifier.MonitorPresets
import kr.opsalert.classifier.MsgFacts
import kr.opsalert.classifier.Simulator
import kr.opsalert.classifier.Tier
import kr.opsalert.classifier.TimeSpec
import kr.opsalert.classifier.ValueRule
import kr.opsalert.classifier.VarValues
import kr.opsalert.classifier.VolumeRule
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.BaselineEntity
import kr.opsalert.data.db.BaselineMode
import kr.opsalert.data.db.BlackoutEntity
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.ConditionEntity
import kr.opsalert.data.db.ConditionValueEntity
import kr.opsalert.data.db.ConditionWithValues
import kr.opsalert.data.db.IncidentEntity
import kr.opsalert.data.db.MessageFactsRow
import kr.opsalert.data.repo.SettingsRepository
import javax.inject.Inject
import javax.inject.Singleton

/** 조건 엔티티 <-> 엔진 사양 */
object ConditionMapper {
    fun toSpec(c: ConditionWithValues): ConditionSpec {
        val e = c.condition
        return ConditionSpec(
            id = e.id,
            name = e.name,
            kind = e.kind,
            tier = e.tier,
            categoryId = e.categoryId,
            tagIds = parseIds(e.tagIds),
            time = TimeSpec(e.days, e.startMinute, e.endMinute, e.until),
            useValue = e.useValue,
            valueRules = c.values.sortedBy { it.position }.map { ValueRule(it.varName, it.op, it.number, it.text, it.percentile) },
            valueMatch = e.valueMatch,
            volume = e.volumeMode?.let { VolumeRule(it, e.volumeMinutes, e.volumeCount, e.volumePerTarget) },
            combine = e.combine,
            level = e.level,
            allowH = e.allowH,
            suppressVolume = e.suppressVolume,
            enabled = e.enabled,
        )
    }

    fun toEntity(s: ConditionSpec, createdAt: Long): ConditionEntity = ConditionEntity(
        id = s.id,
        name = s.name,
        kind = s.kind,
        tier = s.tier,
        categoryId = s.categoryId,
        tagIds = s.tagIds.joinToString(","),
        days = s.time.days,
        startMinute = s.time.startMinute,
        endMinute = s.time.endMinute,
        until = s.time.until,
        useValue = s.useValue,
        valueMatch = s.valueMatch,
        volumeMode = s.volume?.mode,
        volumeMinutes = s.volume?.minutes ?: 1,
        volumeCount = s.volume?.count ?: 10,
        volumePerTarget = s.volume?.perTarget ?: false,
        combine = s.combine,
        level = s.level,
        allowH = s.allowH,
        suppressVolume = s.suppressVolume,
        enabled = s.enabled,
        createdAt = createdAt,
    )

    fun values(s: ConditionSpec, id: Long): List<ConditionValueEntity> = s.valueRules.mapIndexed { i, r ->
        ConditionValueEntity(conditionId = id, position = i, varName = r.varName, op = r.op, number = r.number, text = r.text, percentile = r.percentile)
    }

    fun parseIds(s: String): Set<Long> = s.split(',').mapNotNull { it.trim().toLongOrNull() }.toSet()

    fun toSpec(b: BlackoutEntity) = BlackoutSpec(
        b.id, b.name, TimeSpec(b.days, b.startMinute, b.endMinute, b.until), parseIds(b.categoryIds), b.muteH, b.enabled,
    )
}

/** 판정 결과 (문자에 저장하는 것) */
data class Judgement(
    val level: Level,
    val by: ClassifiedBy,
    val state: AlertState,
    val note: String,
    val incidentKey: String?,
)

/**
 * 사용자 지정 조건으로 문자 한 건의 최종 등급과 알림 여부를 정한다.
 * 카테고리 기본 등급(템플릿 지정 포함) + 조건 -> 억제 -> 발생량 -> 반복 묶기.
 */
@Singleton
class MonitorService @Inject constructor(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
) {
    private val mutex = Mutex()

    suspend fun specs(): List<ConditionSpec> = db.conditionDao().all().map { ConditionMapper.toSpec(it) }

    suspend fun blackouts(): List<BlackoutSpec> = db.blackoutDao().all().map { ConditionMapper.toSpec(it) }

    suspend fun engine(conditions: List<ConditionSpec>? = null) =
        MonitorEngine(conditions ?: specs(), blackouts = blackouts())

    suspend fun grouper(): Grouper {
        val g = settings.monitorSettings()
        return Grouper(g.groupWindowMin * MonitorEngine.MINUTE, g.remindMin * MonitorEngine.MINUTE)
    }

    /** 저장된 문자 한 건을 판정하고 결과를 기록한다 (실시간 수신: 묶기·알림 상태까지) */
    suspend fun judge(messageId: Long, baseLevel: Level, baseBy: ClassifiedBy, baseName: String): Judgement =
        evaluate(messageId, baseLevel, baseBy, baseName, live = true)

    /** 지난 문자 다시 판정: 등급·메모만 바꾸고 알림 상태와 묶기는 그대로 둔다 */
    suspend fun rejudge(messageId: Long, baseLevel: Level, baseBy: ClassifiedBy, baseName: String): Judgement =
        evaluate(messageId, baseLevel, baseBy, baseName, live = false)

    private suspend fun evaluate(
        messageId: Long,
        baseLevel: Level,
        baseBy: ClassifiedBy,
        baseName: String,
        live: Boolean,
    ): Judgement = mutex.withLock {
        val m = db.messageDao().get(messageId) ?: return@withLock Judgement(baseLevel, baseBy, AlertState.NONE, "", null)
        val engine = engine()
        val tags = db.tagDao().tagsForMessage(messageId).map { it.id }.toSet()
        val facts = MsgFacts(
            m.id, m.receivedAt, m.categoryId, m.templateId, tags,
            VarValues.decode(m.vars, m.targetKey), m.targetKey ?: "t${m.templateId}", m.body,
        )
        val history = MemHistory(
            loadFacts(m.receivedAt - engine.lookbackMillis).filter { it.id != m.id && it.at <= m.receivedAt },
            baselineMap(),
        )
        val e = engine.evaluate(facts, baseLevel, history, baseName)
        if (!live) {
            val by = when {
                m.categoryId == CategoryEntity.UNCLASSIFIED_ID -> ClassifiedBy.UNMATCHED
                e.byCondition -> ClassifiedBy.CONDITION
                else -> baseBy
            }
            val note = e.note() + "\n(다시 판정함. 알림 상태는 받았을 때 그대로)"
            db.messageDao().setDecision(m.id, e.level, by, m.alertState, note, m.incidentKey)
            return@withLock Judgement(e.level, by, m.alertState, note, m.incidentKey)
        }
        val prev = e.incidentKey?.let { db.incidentDao().get(it) }?.toState()
        val d = grouper().decide(e, m.receivedAt, prev)
        d.incident?.let { db.incidentDao().upsert(it.toEntity()) }
        val by = when {
            m.categoryId == CategoryEntity.UNCLASSIFIED_ID -> ClassifiedBy.UNMATCHED
            e.byCondition -> ClassifiedBy.CONDITION
            else -> baseBy
        }
        val note = buildString {
            append(e.note())
            if (d.reason.isNotEmpty()) append("\n묶기: ").append(d.reason)
        }
        db.messageDao().setDecision(m.id, e.level, by, d.state, note, e.incidentKey)
        Judgement(e.level, by, d.state, note, e.incidentKey)
    }

    /** 미리보기: 이 조건만 지난 N일 문자에 돌려 하루 몇 번 울리는지 */
    suspend fun preview(spec: ConditionSpec, days: Int = 28, now: Long = System.currentTimeMillis()): Preview {
        val since = now - days * 86_400_000L
        val facts = loadFacts(since)
        if (facts.isEmpty()) return Preview(0, 0.0, 0.0, days)
        val baselines = baselineMap()
        val engine = engine(listOf(spec.copy(enabled = true)))
        val r = Simulator(engine, grouper()) { c, n, k -> baselines["$c|$n|$k"] }.run(facts) { Level.L }
        val span = ((now - facts.first().at) / 86_400_000.0).coerceIn(1.0, days.toDouble())
        val fired = r.firedByCondition[spec.id] ?: 0
        val notified = if (spec.kind == CondKind.ALERT) r.notifiedByCondition[spec.id] ?: 0 else fired
        return Preview(fired, fired / span, notified / span, span.toInt().coerceAtLeast(1))
    }

    data class Preview(val fired: Int, val firedPerDay: Double, val notifiedPerDay: Double, val days: Int)

    suspend fun loadFacts(since: Long): List<MsgFacts> {
        val links = db.messageDao().tagLinksSince(since).groupBy({ it.messageId }, { it.tagId })
        return db.messageDao().factsSince(since).map { it.toFacts(links[it.id].orEmpty().toSet()) }
    }

    suspend fun baselineMap(): Map<String, BaselineStat> =
        db.baselineDao().all().associate { "${it.categoryId}|${it.varName}|${it.targetKey}" to it.toStat() }

    /** 카테고리를 새로 만들 때: 큐 카테고리면 큐 급증 조건을 함께 넣는다 */
    suspend fun onCategoryCreated(categoryId: Long, name: String) {
        if (!name.contains("큐")) return
        if (db.conditionDao().countNamed(categoryId, MonitorPresets.QUEUE_NAME) > 0) return
        save(MonitorPresets.queue(categoryId))
    }

    suspend fun save(spec: ConditionSpec): Long {
        val dao = db.conditionDao()
        return if (spec.id == 0L) {
            val id = dao.insert(ConditionMapper.toEntity(spec, System.currentTimeMillis()))
            dao.insertValues(ConditionMapper.values(spec, id))
            id
        } else {
            val old = dao.get(spec.id)
            dao.update(ConditionMapper.toEntity(spec, old?.condition?.createdAt ?: System.currentTimeMillis()))
            dao.clearValues(spec.id)
            dao.insertValues(ConditionMapper.values(spec, spec.id))
            spec.id
        }
    }

    private class MemHistory(private val facts: List<MsgFacts>, private val baselines: Map<String, BaselineStat>) : History {
        override fun recent(since: Long): List<MsgFacts> = facts.filter { it.at >= since }
        override fun baseline(categoryId: Long, varName: String, targetKey: String) = baselines["$categoryId|$varName|$targetKey"]
    }
}

fun MessageFactsRow.toFacts(tags: Set<Long>) = MsgFacts(
    id, receivedAt, categoryId, templateId, tags, VarValues.decode(vars, targetKey), targetKey ?: "t$templateId", body,
)

fun BaselineEntity.toStat() = BaselineStat(
    count, p50, p90, p95, p99,
    manual = if (mode == BaselineMode.MANUAL) manual else null,
    p5 = p5, p10 = p10, mean = mean, min = min, max = max,
)

fun IncidentEntity.toState() = IncidentState(key, firstAt, lastAt, lastNotifiedAt, level, notifiedValue, count)
fun IncidentState.toEntity() = IncidentEntity(key, firstAt, lastAt, lastNotifiedAt, level, notifiedValue, count)

/**
 * 평소값 관리. (카테고리, 변수, 대상)마다 지난 N일 값으로 백분위를 계산한다.
 * AUTO 만 다시 계산하고, FROZEN(고정)·MANUAL(직접 입력)은 그대로 둔다.
 */
@Singleton
class BaselineService @Inject constructor(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
) {
    suspend fun recompute(now: Long = System.currentTimeMillis()): Int {
        val days = settings.monitorSettings().baselineDays
        val rows = db.messageDao().varsSince(now - days * 86_400_000L)
        val groups = HashMap<Triple<Long, String, String>, MutableList<Double>>()
        for (r in rows) {
            val v = VarValues.decode(r.vars)
            val target = r.targetKey ?: continue
            v.numbers.forEach { (name, x) -> groups.getOrPut(Triple(r.categoryId, name, target)) { ArrayList() } += x }
        }
        val existing = db.baselineDao().all().associateBy { Triple(it.categoryId, it.varName, it.targetKey) }
        val out = groups.mapNotNull { (k, values) ->
            val old = existing[k]
            if (old != null && old.mode != BaselineMode.AUTO) return@mapNotNull null
            val s = BaselineStat.of(values)
            BaselineEntity(
                k.first, k.second, k.third, s.count, s.p50, s.p90, s.p95, s.p99, now,
                p5 = s.p5, p10 = s.p10, mean = s.mean, min = s.min, max = s.max,
            )
        }
        out.chunked(200).forEach { db.baselineDao().upsert(it) }
        db.incidentDao().prune(now - 2 * 86_400_000L)
        db.blackoutDao().pruneExpired(now - 86_400_000L)
        return out.size
    }

    suspend fun setMode(b: BaselineEntity, mode: BaselineMode, manual: Double? = b.manual) {
        db.baselineDao().upsert(listOf(b.copy(mode = mode, manual = manual)))
    }

    /** 초기화: 고정·직접 입력을 풀고 다시 계산 */
    suspend fun reset(b: BaselineEntity) {
        db.baselineDao().delete(b.categoryId, b.varName, b.targetKey)
        recompute()
    }
}

/** 조건 기본 설명 (목록 한 줄) */
fun ConditionSpec.summary(categoryName: (Long) -> String?, tagName: (Long) -> String?): String {
    val scope = when (tier) {
        Tier.ALL -> "모든 문자"
        Tier.USER_TAG -> tagIds.mapNotNull(tagName).joinToString(", ").ifEmpty { "(태그 없음)" }
        Tier.CATEGORY -> listOfNotNull(
            categoryId?.let { categoryName(it) ?: "?" } ?: "모든 카테고리",
            tagIds.mapNotNull(tagName).takeIf { it.isNotEmpty() }?.joinToString(" + "),
        ).joinToString(" + ")
    }
    val action = if (kind == CondKind.ALERT) "→ $level" else "→ 억제" + (if (allowH) " (H 제외)" else "") + (if (suppressVolume) " (발생량 포함)" else "")
    return "$scope · ${time.describe()} · ${describeTrigger()} $action"
}

/** 블랙아웃(알림 끄기) 일정 */
@Singleton
class BlackoutService @Inject constructor(private val db: AppDatabase) {
    val observeAll get() = db.blackoutDao().observeAll()

    suspend fun save(b: BlackoutEntity): Long =
        if (b.id == 0L) db.blackoutDao().insert(b.copy(createdAt = System.currentTimeMillis())) else b.id.also { db.blackoutDao().update(b) }

    /** "지금부터 N분": 일회성 일정 */
    suspend fun startNow(name: String, minutes: Int, categoryIds: Set<Long>, muteH: Boolean, now: Long = System.currentTimeMillis()): Long =
        save(BlackoutEntity(name = name, until = now + minutes * 60_000L, categoryIds = categoryIds.joinToString(","), muteH = muteH))

    /** 일회성은 지금 끝내고, 반복 일정은 끈다 */
    suspend fun stop(b: BlackoutEntity, now: Long = System.currentTimeMillis()) {
        if (b.startMinute == null && b.until != null) db.blackoutDao().update(b.copy(until = now)) else db.blackoutDao().setEnabled(b.id, false)
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) = db.blackoutDao().setEnabled(id, enabled)
    suspend fun delete(id: Long) = db.blackoutDao().delete(id)
    suspend fun get(id: Long) = db.blackoutDao().get(id)
}
