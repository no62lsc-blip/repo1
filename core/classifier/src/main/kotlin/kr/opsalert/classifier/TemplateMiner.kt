package kr.opsalert.classifier

/**
 * 초기 일괄 분류: 기존 문자들에서 템플릿 묶음을 뽑는다 (Drain 방식 단순화).
 *
 * 발신번호별, 마스킹 결과의 토큰 수별로 나눈 뒤, 묶음 안에서 일치율이 임계치 이상인
 * 클러스터에 넣는다. 들어갈 때 값이 다른 토큰 자리는 <*>로 바꾼다.
 */
class TemplateMiner(
    private val threshold: Double = DEFAULT_THRESHOLD,
    private val maxExamples: Int = 3,
    /** 합친 결과에서 고정 토큰이 이 비율보다 적어지면 합치지 않는다 (거의 <*>뿐인 템플릿 방지) */
    private val minLiteralRatio: Double = DEFAULT_MIN_LITERAL_RATIO,
) {
    data class Input(val key: Long, val sender: String, val body: String)

    class Cluster internal constructor(
        val sender: String,
        tokens: List<String>,
    ) {
        var tokens: List<String> = tokens
            internal set
        val memberKeys = mutableListOf<Long>()
        val examples = mutableListOf<String>()
        val pattern: String get() = Masker.join(tokens)
        val count: Int get() = memberKeys.size
    }

    fun mine(inputs: Sequence<Input>): List<Cluster> {
        val groups = HashMap<Pair<String, Int>, MutableList<Cluster>>()
        for (input in inputs) {
            val tokens = Masker.maskTokens(input.body)
            val bucket = groups.getOrPut(input.sender to tokens.size) { mutableListOf() }

            var target: Cluster? = bucket.firstOrNull { TemplateMatcher.exact(it.tokens, tokens) }
            if (target == null) {
                var bestScore = -1.0
                var bestMerged: List<String>? = null
                for (c in bucket) {
                    val s = clusterSimilarity(c.tokens, tokens)
                    if (s < threshold || s <= bestScore) continue
                    val merged = TemplateMatcher.generalize(c.tokens, tokens)
                    if (literalRatio(merged) < minLiteralRatio) continue
                    target = c; bestScore = s; bestMerged = merged
                }
                if (target != null && bestMerged != null) target.tokens = bestMerged
            }
            val cluster = target ?: Cluster(input.sender, tokens).also { bucket += it }
            cluster.memberKeys += input.key
            if (cluster.examples.size < maxExamples && input.body !in cluster.examples) {
                cluster.examples += input.body
            }
        }
        return groups.values.flatten().sortedByDescending { it.count }
    }

    fun mine(inputs: List<Input>): List<Cluster> = mine(inputs.asSequence())

    companion object {
        const val DEFAULT_THRESHOLD = 0.75
        const val DEFAULT_MIN_LITERAL_RATIO = 0.5

        /**
         * 실시간 수신에서 어떤 템플릿에도 맞지 않은 문자를, 아직 태깅하지 않은 "미분류" 템플릿 중
         * 비슷한 것에 흡수시킬지 정한다. 흡수할 템플릿과 일반화된 패턴을 돌려준다. 없으면 null.
         * 카테고리가 정해진 템플릿은 절대 자동으로 넓히지 않는다 (엉뚱한 문자가 묶이는 것 방지).
         */
        fun absorbIntoUnclassified(
            unclassified: Collection<TemplateRef>,
            tokens: List<String>,
            threshold: Double = DEFAULT_THRESHOLD,
            minLiteralRatio: Double = DEFAULT_MIN_LITERAL_RATIO,
        ): Pair<TemplateRef, String>? {
            var best: Pair<TemplateRef, String>? = null
            var bestScore = -1.0
            for (t in unclassified) {
                if (t.tokens.size != tokens.size) continue
                val s = clusterSimilarity(t.tokens, tokens)
                if (s < threshold || s <= bestScore) continue
                val merged = TemplateMatcher.generalize(t.tokens, tokens)
                if (literalRatio(merged) < minLiteralRatio) continue
                best = t to Masker.join(merged)
                bestScore = s
            }
            return best
        }

        fun literalRatio(tokens: List<String>): Double =
            if (tokens.isEmpty()) 0.0 else tokens.count { it != Masker.WILDCARD }.toDouble() / tokens.size

        /**
         * 클러스터용 일치율 (Drain 방식). 전체 토큰 수가 분모이고 <*> 자리는 일치로 치지 않는다.
         * 와일드카드가 늘수록 새 문자를 덜 끌어들여, 묶음이 연쇄적으로 커지는 것을 막는다.
         */
        fun clusterSimilarity(cluster: List<String>, tokens: List<String>): Double {
            if (cluster.size != tokens.size || cluster.isEmpty()) return 0.0
            var hit = 0.0
            for (i in cluster.indices) {
                val t = cluster[i]
                val m = tokens[i]
                hit += when {
                    t == Masker.WILDCARD -> 0.0
                    t == m -> 1.0
                    // 부분 변수(saab<*>LongTran)도 변수 자리: <*> 처럼 일치로 치지 않아 연쇄 병합을 막는다
                    TokenPattern.isPartial(t) -> 0.0
                    // 숫자만 다른 토큰(호스트명 saab01/saab02)은 같은 자리의 변수로 본다
                    Masker.hasDigit(t) && Masker.shape(t) == Masker.shape(m) -> 1.0
                    else -> 0.0
                }
            }
            return hit / cluster.size
        }
    }
}
