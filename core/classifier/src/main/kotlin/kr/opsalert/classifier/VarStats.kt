package kr.opsalert.classifier

/**
 * 변수 한 개의 지난 값 요약. 태깅·카테고리 화면에서 임계치를 정할 때 바로 보여 준다.
 */
object VarStats {
    data class Sample(val at: Long, val target: String, val number: Double?, val text: String?)

    data class NumberSummary(
        val stat: BaselineStat,
        val last: Double?,
        val previous: Double?,
        /** 최근 값 (오래된 것부터, 최대 40개) */
        val trend: List<Double>,
        /** 대상별 (건수 많은 순, 최대 5개) */
        val byTarget: List<Pair<String, BaselineStat>>,
        val lastByTarget: Map<String, Double>,
    )

    data class TextSummary(
        /** 값 -> 건수 (많은 순) */
        val counts: List<Pair<String, Int>>,
        val total: Int,
    )

    /** 한 번 눌러 고르는 임계치 추천 */
    data class Quick(val label: String, val rule: ValueRule)

    fun numbers(samples: List<Sample>): NumberSummary? {
        val xs = samples.filter { it.number != null }.sortedBy { it.at }
        if (xs.isEmpty()) return null
        val byTarget = xs.groupBy { it.target }
        return NumberSummary(
            stat = BaselineStat.of(xs.map { it.number!! }),
            last = xs.last().number,
            previous = xs.getOrNull(xs.size - 2)?.number,
            trend = xs.takeLast(40).map { it.number!! },
            byTarget = if (byTarget.size <= 1) emptyList() else byTarget.entries
                .sortedByDescending { it.value.size }
                .take(5)
                .map { (k, v) -> k to BaselineStat.of(v.map { it.number!! }) },
            lastByTarget = byTarget.mapValues { it.value.last().number!! },
        )
    }

    fun texts(samples: List<Sample>): TextSummary {
        val ts = samples.mapNotNull { it.text }
        return TextSummary(ts.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value }, ts.size)
    }

    /** 숫자 변수 임계치 추천 (값이 클수록 나쁜 경우와 작을수록 나쁜 경우 모두) */
    fun quickNumber(name: String, s: NumberSummary?): List<Quick> {
        val out = ArrayList<Quick>()
        out += Quick("평소범위 넘으면 (p95)", ValueRule(name, ValueOp.BASELINE, percentile = 95, number = s?.stat?.p95?.let(::round)))
        out += Quick("평소범위 밑돌면 (p5)", ValueRule(name, ValueOp.BASELINE_LOW, percentile = 5, number = s?.stat?.p5?.let(::round)))
        out += Quick("직전의 2배 이상", ValueRule(name, ValueOp.PREV_RATIO, number = 2.0))
        out += Quick("직전의 절반 이하", ValueRule(name, ValueOp.PREV_DROP, number = 0.5))
        out += Quick("평균의 1.5배 이상", ValueRule(name, ValueOp.MEAN_RATIO, number = 1.5))
        return out
    }

    /** 사람이 읽기 좋은 자리수로 */
    fun round(v: Double): Double {
        val a = kotlin.math.abs(v)
        val digits = when {
            a >= 1000 -> 0
            a >= 10 -> 1
            a >= 1 -> 2
            else -> 4
        }
        val f = Math.pow(10.0, digits.toDouble())
        return Math.round(v * f) / f
    }
}
