package kr.opsalert.classifier

import java.time.Instant
import java.time.ZoneId

/** 알림 조건 / 억제 조건 */
enum class CondKind(val label: String) { ALERT("알림"), SUPPRESS("억제") }

/**
 * 범위 단계. 숫자가 작을수록 위 단계.
 * 억제는 자기 단계와 그 아래 단계만 막는다. ① 전체는 억제할 수 없다.
 */
enum class Tier(val rank: Int, val label: String) {
    ALL(1, "① 전체"),
    USER_TAG(2, "② 사용자 태그"),
    CATEGORY(3, "③ 카테고리+자동태그"),
}

enum class Combine(val label: String) { OR("하나라도"), AND("모두") }

enum class ValueOp(val label: String) {
    GE("이상"),
    LE("이하"),
    PREV_RATIO("직전 대비 배"),
    BASELINE("평소 상위"),
    KEYWORD("단어 포함"),
    REGEX("정규식"),
    /** 직전 값의 number 배 이하로 떨어짐 (급감) */
    PREV_DROP("직전 대비 급감"),
    /** 평소 하위 percentile 미만 (percentile = 5 -> p5 미만) */
    BASELINE_LOW("평소 하위"),
    /** 평소 평균의 number 배 이상 */
    MEAN_RATIO("평균 대비 배"),
    /** 글자 변수 값이 text(줄마다 하나) 중 하나 */
    TEXT_IN("값이 다음 중"),
    /** 글자 변수 값이 text 목록에 없음 (처음 보는 값) */
    TEXT_NOT_IN("값이 다음 외"),
}

enum class VolumeMode { COUNT, CONTINUOUS }

/**
 * 시간 조건. 요일(비트: 월=1 .. 일=64), 시간대(분, 자정을 넘어도 됨), 기한(이 시각까지).
 * 아무것도 안 정하면 항상.
 */
data class TimeSpec(
    val days: Int = ALL_DAYS,
    val startMinute: Int? = null,
    val endMinute: Int? = null,
    val until: Long? = null,
) {
    val isAlways: Boolean get() = days == ALL_DAYS && startMinute == null && until == null

    fun active(at: Long, zone: ZoneId): Boolean {
        if (until != null && at > until) return false
        val t = Instant.ofEpochMilli(at).atZone(zone)
        val minute = t.hour * 60 + t.minute
        val s = startMinute
        val e = endMinute
        // 자정을 넘는 시간대(22:00~06:00)의 새벽 쪽은 전날 요일로 본다
        var dow = t.dayOfWeek.value // 1=월
        val inWindow = when {
            s == null || e == null -> true
            s <= e -> minute in s until e
            minute >= s -> true
            minute < e -> {
                dow = if (dow == 1) 7 else dow - 1
                true
            }
            else -> false
        }
        if (!inWindow) return false
        return days and (1 shl (dow - 1)) != 0
    }

    fun describe(): String {
        if (isAlways) return "항상"
        val parts = ArrayList<String>()
        if (days != ALL_DAYS) {
            parts += if (days == WEEKDAYS) "평일" else if (days == WEEKEND) "주말" else
                DAY_NAMES.filterIndexed { i, _ -> days and (1 shl i) != 0 }.joinToString("")
        }
        if (startMinute != null && endMinute != null) parts += "${hm(startMinute)}~${hm(endMinute)}"
        if (until != null) {
            val t = Instant.ofEpochMilli(until).atZone(ZoneId.systemDefault())
            parts += "%d/%d %02d:%02d까지".format(t.monthValue, t.dayOfMonth, t.hour, t.minute)
        }
        return parts.joinToString(" ")
    }

    companion object {
        const val ALL_DAYS = 127
        const val WEEKDAYS = 31
        const val WEEKEND = 96
        val DAY_NAMES = listOf("월", "화", "수", "목", "금", "토", "일")
        fun hm(m: Int) = "%02d:%02d".format(m / 60, m % 60)
    }
}

/**
 * 값 조건 한 줄.
 * - GE/LE: number = 고정값
 * - PREV_RATIO: number = 배수. 같은 대상의 직전 값(15분 안)과 비교
 * - BASELINE: percentile = 평소 상위 몇 %의 경계 (95 -> p95 초과), number = 학습 중일 때 쓸 고정값(없어도 됨)
 * - KEYWORD/REGEX: text 가 본문에 있으면
 */
data class ValueRule(
    val varName: String,
    val op: ValueOp,
    val number: Double? = null,
    val text: String? = null,
    val percentile: Int = 95,
) {
    fun describe(): String = when (op) {
        ValueOp.GE -> "$varName ≥ ${num(number)}"
        ValueOp.LE -> "$varName ≤ ${num(number)}"
        ValueOp.PREV_RATIO -> "$varName 직전 대비 ${num(number)}배↑"
        ValueOp.BASELINE -> "$varName 평소 p$percentile 초과" + (number?.let { " (학습 중엔 ≥ ${num(it)})" } ?: "")
        ValueOp.KEYWORD -> "'${text.orEmpty()}' 포함"
        ValueOp.REGEX -> "/${text.orEmpty()}/"
        ValueOp.PREV_DROP -> "$varName 직전 대비 ${num(number)}배 이하로↓"
        ValueOp.BASELINE_LOW -> "$varName 평소 p$percentile 미만" + (number?.let { " (학습 중엔 ≤ ${num(it)})" } ?: "")
        ValueOp.MEAN_RATIO -> "$varName 평균의 ${num(number)}배↑"
        ValueOp.TEXT_IN -> "$varName ∈ {${textList.joinToString(", ")}}"
        ValueOp.TEXT_NOT_IN -> "$varName ∉ {${textList.joinToString(", ")}}"
    }

    /** TEXT_IN/TEXT_NOT_IN 의 값 목록 */
    val textList: List<String> get() = text.orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }

    private fun num(v: Double?) = v?.let { VarValues.fmt(it) } ?: "?"
}

/** 발생량 조건: N분 안에 M건 / N분 이상 계속 */
/** perTarget = 같은 대상(대상 구분 값)끼리만 센다: "같은 서버에서 반복" */
data class VolumeRule(val mode: VolumeMode, val minutes: Int, val count: Int = 0, val perTarget: Boolean = false) {
    fun describe(): String = (if (perTarget) "같은 대상 " else "") + when (mode) {
        VolumeMode.COUNT -> "${minutes}분 안에 ${count}건 이상"
        VolumeMode.CONTINUOUS -> "${minutes}분 이상 계속"
    }
}

/**
 * 블랙아웃(알림 끄기) 일정. 시간 안에 들어온 대상 카테고리 문자는 울리지 않고 "억제"로 남긴다.
 * categoryIds 가 비면 모든 카테고리(미분류 포함). muteH = H도 끈다 (작업 시간처럼 전부 끌 때).
 */
data class BlackoutSpec(
    val id: Long,
    val name: String,
    val time: TimeSpec,
    val categoryIds: Set<Long> = emptySet(),
    val muteH: Boolean = false,
    val enabled: Boolean = true,
) {
    fun covers(categoryId: Long, at: Long, zone: ZoneId): Boolean =
        enabled && (categoryIds.isEmpty() || categoryId in categoryIds) && time.active(at, zone)

    /** 지금 이후에도 다시 켜질 일이 있는지 (기한이 지난 일회성 일정은 끝난 것) */
    fun expired(now: Long): Boolean = time.until != null && now > time.until
}

/**
 * 사용자 지정 조건.
 * 범위: ALL = 모든 문자, USER_TAG = tagIds 중 하나라도 붙은 문자, CATEGORY = categoryId(없으면 전부) 이면서 tagIds 가 모두 붙은 문자.
 * 발동: 값 조건(valueRules, valueMatch) / 발생량 조건(volume), 둘 다 켜면 combine. 둘 다 없으면 발생 즉시.
 */
data class ConditionSpec(
    val id: Long,
    val name: String,
    val kind: CondKind = CondKind.ALERT,
    val tier: Tier = Tier.CATEGORY,
    val categoryId: Long? = null,
    val tagIds: Set<Long> = emptySet(),
    val time: TimeSpec = TimeSpec(),
    val useValue: Boolean = false,
    val valueRules: List<ValueRule> = emptyList(),
    val valueMatch: Combine = Combine.OR,
    val volume: VolumeRule? = null,
    val combine: Combine = Combine.OR,
    val level: Level = Level.H,
    /** 억제 조건: H는 억제하지 않음 */
    val allowH: Boolean = true,
    /** 억제 조건: 발생량 알림도 억제 */
    val suppressVolume: Boolean = false,
    val enabled: Boolean = true,
) {
    fun describeTrigger(): String {
        val v = if (useValue && valueRules.isNotEmpty()) {
            valueRules.joinToString(if (valueMatch == Combine.OR) " 또는 " else " 그리고 ") { it.describe() }
        } else {
            null
        }
        val vol = volume?.describe()
        return when {
            v == null && vol == null -> "발생 즉시"
            v != null && vol != null -> "($v) ${if (combine == Combine.OR) "또는" else "그리고"} ($vol)"
            else -> v ?: vol!!
        }
    }
}

/** 판정에 필요한 문자 정보 */
data class MsgFacts(
    val id: Long,
    val at: Long,
    val categoryId: Long,
    val templateId: Long?,
    val tagIds: Set<Long>,
    val values: VarValues,
    val targetKey: String,
    val body: String,
)

data class BaselineStat(
    val count: Int,
    val p50: Double?,
    val p90: Double?,
    val p95: Double?,
    val p99: Double?,
    /** 사용자가 직접 넣은 기준값. 있으면 백분위 대신 쓴다 */
    val manual: Double? = null,
    val p5: Double? = null,
    val p10: Double? = null,
    val mean: Double? = null,
    val min: Double? = null,
    val max: Double? = null,
) {
    /** 평소 하위 경계 (급감·저하 판정) */
    fun lowThreshold(percentile: Int): Double? {
        if (manual != null) return manual
        if (count < MIN_SAMPLES) return null
        return if (percentile <= 5) p5 else p10
    }

    val ready: Boolean get() = manual != null || count >= MIN_SAMPLES

    fun threshold(percentile: Int): Double? {
        if (manual != null) return manual
        if (count < MIN_SAMPLES) return null
        return when {
            percentile <= 50 -> p50
            percentile <= 90 -> p90
            percentile <= 95 -> p95
            else -> p99
        }
    }

    companion object {
        const val MIN_SAMPLES = 20

        fun of(values: List<Double>): BaselineStat {
            val s = values.sorted()
            fun p(q: Double): Double? {
                if (s.isEmpty()) return null
                val pos = q * (s.size - 1)
                val lo = pos.toInt()
                val hi = minOf(lo + 1, s.size - 1)
                return s[lo] + (s[hi] - s[lo]) * (pos - lo)
            }
            return BaselineStat(
                s.size, p(0.5), p(0.9), p(0.95), p(0.99),
                p5 = p(0.05), p10 = p(0.1), mean = if (s.isEmpty()) null else s.average(),
                min = s.firstOrNull(), max = s.lastOrNull(),
            )
        }
    }
}

/** 판정에 쓰는 과거 정보. 앱은 DB에서, 시뮬레이터는 메모리에서 준다. */
interface History {
    /** since 이후(포함)에 들어온, 지금 문자 이전 문자들 */
    fun recent(since: Long): List<MsgFacts>

    fun baseline(categoryId: Long, varName: String, targetKey: String): BaselineStat?
}

data class Hit(
    val conditionId: Long?,
    val name: String,
    val tier: Tier,
    val level: Level,
    val byVolume: Boolean,
    val reason: String,
    /** 비교에 쓴 대표 값 (악화 판단용) */
    val value: Double? = null,
)

data class Evaluation(
    val level: Level,
    val tier: Tier?,
    val hits: List<Hit>,
    val suppressed: List<Hit>,
    val suppressors: List<String>,
    val warnings: List<String>,
    /** 묶기 키. 알림이 없으면 null */
    val incidentKey: String?,
    val value: Double?,
    /** 조건(카테고리 기본값 말고)이 등급을 정했는지 */
    val byCondition: Boolean,
) {
    val isSuppressed: Boolean get() = level == Level.L && suppressed.any { it.level > Level.L }

    /** 메시지 상세에 보여줄 판정 메모 */
    fun note(): String = buildString {
        val main = hits.filter { it.level > Level.L }
        if (main.isEmpty() && suppressed.isEmpty()) append("알림 조건 없음 (L)")
        main.sortedWith(compareBy<Hit> { it.tier.rank }.thenByDescending { it.level }).forEach {
            appendLine("${it.tier.label} ${it.name} → ${it.level}: ${it.reason}")
        }
        suppressed.forEach { appendLine("억제됨: ${it.name} (${it.level})") }
        suppressors.forEach { appendLine("억제 조건: $it") }
        warnings.forEach { appendLine("주의: $it") }
    }.trimEnd()
}

/**
 * 조건 판정. 순서: 등급(값·즉시 조건) -> 억제 -> 발생량.
 * - 단계마다 따로 판정하고, 단계 안에서는 높은 등급.
 * - 동시에 울리면 가장 위 단계로 합치고 등급은 가장 높은 것.
 * - 억제는 자기 단계 이하만, ①은 억제 불가, H는 기본으로 억제하지 않음, 발생량 알림은 기본으로 억제하지 않음.
 * - 미분류는 항상 H, 억제 불가.
 */
class MonitorEngine(
    conditions: List<ConditionSpec>,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val unclassifiedCategoryId: Long = 1L,
    blackouts: List<BlackoutSpec> = emptyList(),
) {
    private val blackouts = blackouts.filter { it.enabled }
    private val active = conditions.filter { it.enabled }
    private val regexCache = HashMap<String, Regex?>()

    /** 과거를 얼마나 봐야 하는지 (ms) */
    val lookbackMillis: Long = (
        active.mapNotNull { c ->
            c.volume?.let { v ->
                when (v.mode) {
                    VolumeMode.COUNT -> v.minutes * MINUTE
                    VolumeMode.CONTINUOUS -> v.minutes * MINUTE + CONTINUOUS_GAP
                }
            }
        } + PREV_WINDOW
        ).max()

    fun evaluate(m: MsgFacts, base: Level, history: History, baseName: String = "카테고리 기본"): Evaluation {
        val recent by lazy(LazyThreadSafetyMode.NONE) { history.recent(m.at - lookbackMillis) }
        val warnings = ArrayList<String>()
        val alerts = ArrayList<Hit>()
        val suppressors = ArrayList<ConditionSpec>()

        if (m.categoryId == unclassifiedCategoryId) {
            alerts += Hit(null, "미분류", Tier.ALL, Level.H, false, "분류되지 않은 문자는 항상 H")
        } else if (base > Level.L) {
            alerts += Hit(null, baseName, Tier.CATEGORY, base, false, "기본 등급 $base")
        }

        for (c in active) {
            if (!inScope(c, m) || !c.time.active(m.at, zone)) continue
            val r = trigger(c, m, history) { recent } ?: continue
            r.warning?.let { warnings += "${c.name}: $it" }
            if (!r.fired) continue
            when (c.kind) {
                CondKind.ALERT -> alerts += Hit(c.id, c.name, c.tier, c.level, r.byVolume, r.reason, r.value)
                CondKind.SUPPRESS -> suppressors += c
            }
        }

        val kept = ArrayList<Hit>()
        val suppressed = ArrayList<Hit>()
        val usedSuppressors = LinkedHashSet<String>()
        for (h in alerts) {
            val by = suppressors.firstOrNull { s -> blocks(s, h) }
            if (by == null || h.level == Level.L) {
                kept += h
            } else {
                suppressed += h
                usedSuppressors += "${by.name} (${by.tier.label}, ${by.time.describe()})"
            }
        }
        // 블랙아웃: 시간 안의 대상 카테고리는 단계와 상관없이 끈다 (H는 muteH 일 때만)
        val effective = ArrayList<Hit>()
        val blackout = blackouts.firstOrNull { it.covers(m.categoryId, m.at, zone) }
        for (h in kept) {
            if (blackout != null && h.level > Level.L && (h.level < Level.H || blackout.muteH)) {
                suppressed += h
                usedSuppressors += "블랙아웃 ${blackout.name} (${blackout.time.describe()})"
            } else {
                effective += h
            }
        }
        val loud = effective.filter { it.level > Level.L }
        if (loud.isEmpty()) {
            return Evaluation(Level.L, null, effective, suppressed, usedSuppressors.toList(), warnings, null, null, false)
        }
        val level = loud.maxOf { it.level }
        val tier = loud.minByOrNull { it.tier.rank }!!.tier
        val lead = loud.filter { it.level == level }.minByOrNull { it.tier.rank }!!
        val perTargetVolume = active.firstOrNull { it.id == lead.conditionId }?.volume?.perTarget == true
        val key = when {
            lead.byVolume && lead.conditionId != null && !perTargetVolume -> "cond:${lead.conditionId}"
            else -> "tpl:${m.templateId ?: 0}|${m.targetKey}"
        }
        val value = lead.value ?: m.values.numbers.values.firstOrNull()
        return Evaluation(
            level, tier, effective, suppressed, usedSuppressors.toList(), warnings, key, value,
            byCondition = lead.conditionId != null,
        )
    }

    private fun blocks(s: ConditionSpec, h: Hit): Boolean {
        if (h.tier == Tier.ALL) return false
        if (s.tier == Tier.ALL) return false
        if (s.tier.rank > h.tier.rank) return false
        if (s.allowH && h.level == Level.H) return false
        if (h.byVolume && !s.suppressVolume) return false
        return true
    }

    fun inScope(c: ConditionSpec, m: MsgFacts): Boolean = when (c.tier) {
        Tier.ALL -> true
        Tier.USER_TAG -> c.tagIds.isNotEmpty() && c.tagIds.any { it in m.tagIds }
        Tier.CATEGORY -> (c.categoryId == null || c.categoryId == m.categoryId) && m.tagIds.containsAll(c.tagIds)
    }

    private class TriggerResult(
        val fired: Boolean,
        val byVolume: Boolean,
        val reason: String,
        val value: Double?,
        val warning: String?,
    )

    private class ValueResult(val ok: Boolean, val reason: String, val value: Double?, val warning: String?)

    private fun trigger(c: ConditionSpec, m: MsgFacts, history: History, recent: () -> List<MsgFacts>): TriggerResult? {
        val v = if (c.useValue && c.valueRules.isNotEmpty()) values(c, m, history, recent) else null
        val vol = c.volume?.let { volume(c, it, m, recent()) }
        val warning = v?.warning
        return when {
            v == null && vol == null -> TriggerResult(true, false, "발생 즉시", null, null)
            v != null && vol == null -> TriggerResult(v.ok, false, v.reason, v.value, warning)
            v == null -> TriggerResult(vol!!.first, true, vol.second, null, null)
            c.combine == Combine.OR -> when {
                v.ok -> TriggerResult(true, false, v.reason, v.value, warning)
                vol!!.first -> TriggerResult(true, true, vol.second, null, warning)
                else -> TriggerResult(false, false, "", null, warning)
            }
            else -> TriggerResult(v.ok && vol!!.first, true, "${v.reason}, ${vol!!.second}", v.value, warning)
        }
    }

    private fun values(c: ConditionSpec, m: MsgFacts, history: History, recent: () -> List<MsgFacts>): ValueResult {
        val results = c.valueRules.map { rule(it, c, m, history, recent) }
        val warning = results.mapNotNull { it.warning }.firstOrNull()
        return if (c.valueMatch == Combine.OR) {
            val hit = results.firstOrNull { it.ok }
            ValueResult(hit != null, hit?.reason.orEmpty(), hit?.value, warning)
        } else {
            val ok = results.all { it.ok }
            ValueResult(ok, results.joinToString(", ") { it.reason }, results.firstNotNullOfOrNull { it.value }, warning)
        }
    }

    private fun rule(r: ValueRule, c: ConditionSpec, m: MsgFacts, history: History, recent: () -> List<MsgFacts>): ValueResult {
        val x = m.values.numbers[r.varName]
        fun f(v: Double) = VarValues.fmt(v)
        return when (r.op) {
            ValueOp.GE -> if (x != null && r.number != null && x >= r.number) {
                ValueResult(true, "${r.varName} ${f(x)} ≥ ${f(r.number)}", x, null)
            } else {
                no()
            }
            ValueOp.LE -> if (x != null && r.number != null && x <= r.number) {
                ValueResult(true, "${r.varName} ${f(x)} ≤ ${f(r.number)}", x, null)
            } else {
                no()
            }
            ValueOp.PREV_RATIO -> {
                if (x == null || r.number == null) return no()
                val prev = previous(r.varName, m, recent)
                if (prev != null && prev > 0 && x >= prev * r.number) {
                    ValueResult(true, "${r.varName} ${f(prev)} → ${f(x)} (${"%.1f".format(x / prev)}배)", x, null)
                } else {
                    no()
                }
            }
            ValueOp.BASELINE -> {
                if (x == null) return no()
                val stat = history.baseline(m.categoryId, r.varName, m.targetKey)
                val th = stat?.threshold(r.percentile)
                when {
                    th != null -> if (x > th) {
                        ValueResult(true, "${r.varName} ${f(x)} > 평소 p${r.percentile} ${f(th)}", x, null)
                    } else {
                        no()
                    }
                    r.number != null -> {
                        val w = "평소값 학습 중 (${stat?.count ?: 0}건), 고정값 ${f(r.number)} 사용"
                        if (x >= r.number) ValueResult(true, "${r.varName} ${f(x)} ≥ ${f(r.number)} (학습 중)", x, w) else no(w)
                    }
                    else -> no("평소값 학습 중 (${stat?.count ?: 0}건), 고정값이 없어 판정 안 함")
                }
            }
            ValueOp.PREV_DROP -> {
                if (x == null || r.number == null) return no()
                val prev = previous(r.varName, m, recent) ?: return no()
                if (prev > 0 && x <= prev * r.number) {
                    ValueResult(true, "${r.varName} ${f(prev)} → ${f(x)} (${"%.2f".format(x / prev)}배로 감소)", x, null)
                } else {
                    no()
                }
            }
            ValueOp.BASELINE_LOW -> {
                if (x == null) return no()
                val stat = history.baseline(m.categoryId, r.varName, m.targetKey)
                val th = stat?.lowThreshold(r.percentile)
                when {
                    th != null -> if (x < th) {
                        ValueResult(true, "${r.varName} ${f(x)} < 평소 p${r.percentile} ${f(th)}", x, null)
                    } else {
                        no()
                    }
                    r.number != null -> {
                        val w = "평소값 학습 중 (${stat?.count ?: 0}건), 고정값 ${f(r.number)} 사용"
                        if (x <= r.number) ValueResult(true, "${r.varName} ${f(x)} ≤ ${f(r.number)} (학습 중)", x, w) else no(w)
                    }
                    else -> no("평소값 학습 중 (${stat?.count ?: 0}건), 고정값이 없어 판정 안 함")
                }
            }
            ValueOp.MEAN_RATIO -> {
                if (x == null || r.number == null) return no()
                val stat = history.baseline(m.categoryId, r.varName, m.targetKey)
                val mean = stat?.mean?.takeIf { stat.count >= BaselineStat.MIN_SAMPLES }
                    ?: return no("평소값 학습 중 (${stat?.count ?: 0}건)")
                if (mean > 0 && x >= mean * r.number) {
                    ValueResult(true, "${r.varName} ${f(x)} ≥ 평균 ${f(mean)}×${f(r.number)}", x, null)
                } else {
                    no()
                }
            }
            ValueOp.TEXT_IN, ValueOp.TEXT_NOT_IN -> {
                val t = m.values.texts[r.varName] ?: return no()
                val listed = r.textList.any { it.equals(t, ignoreCase = true) }
                val ok = if (r.op == ValueOp.TEXT_IN) listed else !listed
                if (ok) ValueResult(true, "${r.varName} = $t" + if (r.op == ValueOp.TEXT_NOT_IN) " (목록에 없는 값)" else "", null, null) else no()
            }
            ValueOp.KEYWORD -> {
                val t = r.text.orEmpty()
                if (t.isNotEmpty() && m.body.contains(t, ignoreCase = true)) ValueResult(true, "'$t' 포함", null, null) else no()
            }
            ValueOp.REGEX -> {
                val re = regexCache.getOrPut(r.text.orEmpty()) { runCatching { Regex(r.text.orEmpty()) }.getOrNull() }
                if (re != null && r.text.orEmpty().isNotEmpty() && re.containsMatchIn(m.body)) {
                    ValueResult(true, "/${r.text}/ 일치", null, null)
                } else {
                    no()
                }
            }
        }
    }

    private fun no(warning: String? = null) = ValueResult(false, "", null, warning)

    /** 같은 대상의 15분 안 직전 값 */
    private fun previous(varName: String, m: MsgFacts, recent: () -> List<MsgFacts>): Double? = recent()
        .filter { it.at >= m.at - PREV_WINDOW && it.id != m.id && it.categoryId == m.categoryId && it.targetKey == m.targetKey && it.values.numbers.containsKey(varName) }
        .maxByOrNull { it.at }
        ?.values?.numbers?.get(varName)

    private fun sameTarget(v: VolumeRule, a: MsgFacts, m: MsgFacts) =
        !v.perTarget || (a.categoryId == m.categoryId && a.targetKey == m.targetKey)

    /** (발동 여부, 이유) */
    private fun volume(c: ConditionSpec, v: VolumeRule, m: MsgFacts, recent: List<MsgFacts>): Pair<Boolean, String> {
        val window = v.minutes * MINUTE
        return when (v.mode) {
            VolumeMode.COUNT -> {
                val n = 1 + recent.count { it.at > m.at - window && it.at <= m.at && it.id != m.id && inScope(c, it) && sameTarget(v, it, m) }
                (n >= v.count) to "${v.minutes}분 안에 ${n}건"
            }
            VolumeMode.CONTINUOUS -> {
                var cursor = m.at
                for (f in recent.filter { it.id != m.id && it.at <= m.at && inScope(c, it) && sameTarget(v, it, m) }.sortedByDescending { it.at }) {
                    if (cursor - f.at > CONTINUOUS_GAP) break
                    cursor = f.at
                }
                val lasted = m.at - cursor
                (lasted >= window) to "${lasted / MINUTE}분째 계속"
            }
        }
    }

    companion object {
        const val MINUTE = 60_000L
        const val PREV_WINDOW = 15 * MINUTE
        /** "계속"으로 보는 문자 사이 최대 간격 */
        const val CONTINUOUS_GAP = 10 * MINUTE
    }
}

enum class AlertState(val label: String) {
    NONE("알림 없음"),
    NOTIFIED("알림"),
    GROUPED("묶음"),
    SUPPRESSED("억제"),
}

/** 같은 묶기 키의 진행 상태 */
data class IncidentState(
    val key: String,
    val firstAt: Long,
    val lastAt: Long,
    val lastNotifiedAt: Long,
    val level: Level,
    val notifiedValue: Double?,
    val count: Int,
)

data class GroupDecision(val state: AlertState, val incident: IncidentState?, val reason: String)

/**
 * 반복 묶기. 같은 유형·같은 대상은 하나의 사건으로 보고, 다음 때만 다시 알린다.
 * - 등급이 올라감
 * - 값이 알린 때보다 worsenRatio 배 이상 나빠짐
 * - 마지막 알림 뒤 remind 시간이 지남
 * groupWindow 동안 같은 키 문자가 없으면 사건이 끝난 것으로 본다.
 */
class Grouper(
    private val groupWindowMillis: Long = 120 * MonitorEngine.MINUTE,
    private val remindMillis: Long = 240 * MonitorEngine.MINUTE,
    private val worsenRatio: Double = 1.5,
) {
    fun decide(e: Evaluation, at: Long, prev: IncidentState?): GroupDecision {
        if (e.level == Level.L || e.incidentKey == null) {
            return GroupDecision(if (e.isSuppressed) AlertState.SUPPRESSED else AlertState.NONE, null, "")
        }
        val open = prev != null && at - prev.lastAt <= groupWindowMillis
        if (!open) {
            return GroupDecision(
                AlertState.NOTIFIED,
                IncidentState(e.incidentKey, at, at, at, e.level, e.value, 1),
                "새 사건",
            )
        }
        prev!!
        val reason = when {
            e.level > prev.level -> "등급 상승 ${prev.level}→${e.level}"
            e.value != null && prev.notifiedValue != null && prev.notifiedValue > 0 &&
                e.value >= prev.notifiedValue * worsenRatio -> "값 악화 ${VarValues.fmt(prev.notifiedValue)}→${VarValues.fmt(e.value)}"
            at - prev.lastNotifiedAt >= remindMillis -> "다시 알림 (${(at - prev.lastNotifiedAt) / MonitorEngine.MINUTE}분 지남)"
            else -> null
        }
        return if (reason != null) {
            GroupDecision(
                AlertState.NOTIFIED,
                prev.copy(lastAt = at, lastNotifiedAt = at, level = maxOf(prev.level, e.level), notifiedValue = e.value ?: prev.notifiedValue, count = prev.count + 1),
                reason,
            )
        } else {
            GroupDecision(
                AlertState.GROUPED,
                prev.copy(lastAt = at, count = prev.count + 1),
                "같은 사건 ${prev.count + 1}번째",
            )
        }
    }
}

/** 과거 문자로 조건을 돌려 본다. 미리보기("지난 4주 기준 하루 N회")와 기본 설정 평가에 쓴다. */
class Simulator(
    private val engine: MonitorEngine,
    private val grouper: Grouper = Grouper(),
    private val baselines: (Long, String, String) -> BaselineStat? = { _, _, _ -> null },
) {
    data class Result(
        val messages: Int,
        val days: Double,
        val notified: Int,
        val grouped: Int,
        val suppressed: Int,
        val byLevel: Map<Level, Int>,
        /** 알림을 일으킨 이름(조건/카테고리 기본/미분류)별 알림 수 */
        val byName: Map<String, Int>,
        /** 이 조건 id 가 결과에 들어간(발동한) 문자 수 */
        val firedByCondition: Map<Long, Int>,
        val notifiedByCondition: Map<Long, Int>,
    ) {
        val perDay: Double get() = if (days <= 0) notified.toDouble() else notified / days
    }

    fun run(
        messages: List<MsgFacts>,
        baseName: (MsgFacts) -> String = { "카테고리 기본" },
        base: (MsgFacts) -> Level,
    ): Result {
        val sorted = messages.sortedWith(compareBy<MsgFacts> { it.at }.thenBy { it.id })
        val window = ArrayDeque<MsgFacts>()
        val incidents = HashMap<String, IncidentState>()
        var notified = 0
        var grouped = 0
        var suppressed = 0
        val byLevel = HashMap<Level, Int>()
        val byName = HashMap<String, Int>()
        val fired = HashMap<Long, Int>()
        val notifiedBy = HashMap<Long, Int>()
        val history = object : History {
            override fun recent(since: Long): List<MsgFacts> = window.filter { it.at >= since }
            override fun baseline(categoryId: Long, varName: String, targetKey: String) = baselines(categoryId, varName, targetKey)
        }
        for (m in sorted) {
            while (window.isNotEmpty() && window.first().at < m.at - engine.lookbackMillis) window.removeFirst()
            val e = engine.evaluate(m, base(m), history, baseName(m))
            (e.hits + e.suppressed).mapNotNull { it.conditionId }.toSet().forEach { fired.merge(it, 1, Int::plus) }
            val d = grouper.decide(e, m.at, e.incidentKey?.let { incidents[it] })
            d.incident?.let { incidents[it.key] = it }
            when (d.state) {
                AlertState.NOTIFIED -> {
                    notified++
                    byLevel.merge(e.level, 1, Int::plus)
                    val lead = e.hits.filter { it.level == e.level }.minByOrNull { it.tier.rank }
                    byName.merge(lead?.name ?: "?", 1, Int::plus)
                    e.hits.filter { it.level > Level.L }.mapNotNull { it.conditionId }.toSet()
                        .forEach { notifiedBy.merge(it, 1, Int::plus) }
                }
                AlertState.GROUPED -> grouped++
                AlertState.SUPPRESSED -> suppressed++
                AlertState.NONE -> Unit
            }
            window.addLast(m)
        }
        val days = if (sorted.size < 2) 1.0 else ((sorted.last().at - sorted.first().at) / 86_400_000.0).coerceAtLeast(1.0)
        return Result(sorted.size, days, notified, grouped, suppressed, byLevel, byName, fired, notifiedBy)
    }
}

/** 처음 설치할 때 넣는 기본 조건 */
object MonitorPresets {
    const val BURST_NAME = "전체 대량 발생"
    const val QUEUE_NAME = "큐 급증"
    const val QUEUE_VAR = "큐길이"

    /** ① 전체: 1분 안에 10건 이상이면 H */
    fun burst(id: Long = 0) = ConditionSpec(
        id = id, name = BURST_NAME, tier = Tier.ALL,
        volume = VolumeRule(VolumeMode.COUNT, 1, 10), level = Level.H,
    )

    /** ③ 큐적체: 큐길이가 평소 p95 초과 또는 15분 안 직전 값의 2배 이상이면 H */
    fun queue(categoryId: Long, id: Long = 0) = ConditionSpec(
        id = id, name = QUEUE_NAME, tier = Tier.CATEGORY, categoryId = categoryId,
        useValue = true,
        valueRules = listOf(
            ValueRule(QUEUE_VAR, ValueOp.BASELINE, percentile = 95),
            ValueRule(QUEUE_VAR, ValueOp.PREV_RATIO, number = 2.0),
        ),
        valueMatch = Combine.OR, level = Level.H,
    )
}
