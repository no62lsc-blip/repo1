package kr.opsalert.classify

import kr.opsalert.classifier.BaselineStat
import kr.opsalert.classifier.Grouper
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.MonitorEngine
import kr.opsalert.classifier.MsgFacts
import kr.opsalert.classifier.Simulator
import kr.opsalert.classifier.VarDef
import kr.opsalert.classifier.VarStats
import kr.opsalert.classifier.VarType
import kr.opsalert.classifier.Variables

/** 변수 한 개 요약: 숫자면 number, 글자면 text */
data class VarSummary(val number: VarStats.NumberSummary?, val text: VarStats.TextSummary?)

/**
 * 태깅 화면의 변수 줄에 바로 보여 줄 통계와 미리보기.
 * 지금 편집 중인 패턴·변수 정의로 이 유형의 최근 문자에서 값을 다시 뽑아 계산한다 (저장 전에도 맞는 숫자).
 */
object VarInsight {
    private const val DAY = 86_400_000L

    private class Extracted(val at: Long, val body: String, val values: kr.opsalert.classifier.VarValues, val target: String)

    private fun extract(pattern: String, defs: List<VarDef>, samples: List<Pair<Long, String>>): List<Extracted> =
        samples.map { (at, body) ->
            val v = Variables.values(pattern, defs, body)
            Extracted(at, body, v, v.targetKey ?: "-")
        }

    fun summaries(pattern: String, defs: List<VarDef>, samples: List<Pair<Long, String>>): Map<String, VarSummary> {
        if (defs.isEmpty() || samples.isEmpty()) return emptyMap()
        val ex = extract(pattern, defs, samples)
        return defs.associate { d ->
            val ss = ex.map { VarStats.Sample(it.at, it.target, it.values.numbers[d.name], it.values.texts[d.name]) }
            d.slotKey to when (d.type) {
                VarType.NUMBER -> VarSummary(VarStats.numbers(ss), null)
                VarType.TEXT -> VarSummary(null, VarStats.texts(ss))
            }
        }
    }

    data class Preview(val fired: Int, val notified: Int, val days: Double) {
        val perDay: Double get() = notified / days
        fun describe(): String = if (fired == 0) {
            "지난 ${days.toInt()}일 문자로는 한 번도 맞지 않습니다."
        } else {
            "지난 ${days.toInt()}일 기준 하루 %.1f회 알림 (맞은 문자 %d건, 묶기 적용)".format(perDay, fired)
        }
    }

    /** 이 유형의 최근 문자에 조건 하나를 돌려 본다. 평소값도 같은 문자로 계산한다. */
    fun preview(
        name: String,
        condition: VarCondition,
        pattern: String,
        defs: List<VarDef>,
        samples: List<Pair<Long, String>>,
        grouper: Grouper = Grouper(),
        days: Int = 28,
    ): Preview? {
        if (!condition.active || samples.isEmpty()) return null
        val newest = samples.maxOf { it.first }
        val ex = extract(pattern, defs, samples.filter { it.first >= newest - days * DAY })
        val baselines = HashMap<String, BaselineStat>()
        ex.flatMap { e -> e.values.numbers.map { (n, x) -> "$n|${e.target}" to x } }
            .groupBy({ it.first }, { it.second })
            .forEach { (k, v) -> baselines[k] = BaselineStat.of(v) }
        val facts = ex.mapIndexed { i, e -> MsgFacts(i + 1L, e.at, 0, 0, emptySet(), e.values, e.target, e.body) }
        val spec = condition.spec(name, categoryId = null, id = 1)
        val r = Simulator(MonitorEngine(listOf(spec)), grouper) { _, n, k -> baselines["$n|$k"] }.run(facts) { Level.L }
        return Preview(r.firedByCondition[1] ?: 0, r.notifiedByCondition[1] ?: 0, r.days)
    }
}
