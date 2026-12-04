package kr.opsalert.classifier

/** 매칭에 쓰는 템플릿 정보 (DB 엔티티와 독립) */
data class TemplateRef(
    val id: Long,
    val sender: String,
    val pattern: String,
) {
    val tokens: List<String> = Masker.tokens(pattern)
    val literalCount: Int = tokens.count { it != Masker.WILDCARD }
    /** 같은 고정 토큰 수면 부분 변수가 적은(더 구체적인) 쪽 */
    val partialCount: Int = tokens.count { TokenPattern.isPartial(it) }
}

enum class MatchKind { EXACT, SIMILAR, NONE }

data class MatchResult(
    val kind: MatchKind,
    val template: TemplateRef?,
    /** 와일드카드를 뺀 고정 토큰 중 일치한 비율 */
    val score: Double,
    /** 메시지의 마스킹 결과 */
    val maskedTokens: List<String>,
) {
    /** 유사 일치일 때, 서로 다른 토큰 자리를 <*>로 바꾼 일반화 제안. 자동 적용하지 않는다. */
    val generalization: String?
        get() = if (kind == MatchKind.SIMILAR && template != null) {
            Masker.join(TemplateMatcher.generalize(template.tokens, maskedTokens))
        } else {
            null
        }
}

/**
 * 2단계: 템플릿 매칭.
 * 1) 정확 일치: 고정 토큰이 모두 같다 (<*> 자리는 아무 토큰이나).
 * 2) 유사 일치: 같은 발신번호, 같은 토큰 수 템플릿과 토큰 단위로 비교해 일치율이 임계치 이상.
 *    숫자만 다른 토큰(saab01/saab02)은 반쯤 일치로 본다.
 * 3) 둘 다 실패하면 NONE (호출 측이 새 템플릿을 만들어 미분류에 넣는다).
 */
class TemplateMatcher(
    templates: Collection<TemplateRef>,
    private val similarityThreshold: Double = DEFAULT_THRESHOLD,
) {
    private val index: Map<Pair<String, Int>, List<TemplateRef>> =
        templates.groupBy { it.sender to it.tokens.size }

    fun match(sender: String, body: String): MatchResult =
        matchTokens(sender, Masker.maskTokens(body))

    fun matchTokens(sender: String, tokens: List<String>): MatchResult {
        val candidates = index[sender to tokens.size].orEmpty()
        if (candidates.isEmpty()) return MatchResult(MatchKind.NONE, null, 0.0, tokens)

        // 정확 일치가 여럿이면 가장 구체적인 것(고정 토큰이 많은 것)
        candidates
            .filter { exact(it.tokens, tokens) }
            .maxWithOrNull(compareBy<TemplateRef> { it.literalCount }.thenBy { -it.partialCount }.thenBy { -it.id })
            ?.let { return MatchResult(MatchKind.EXACT, it, 1.0, tokens) }

        var best: TemplateRef? = null
        var bestScore = -1.0
        for (t in candidates) {
            val s = similarity(t.tokens, tokens)
            if (s > bestScore || (s == bestScore && best != null && t.literalCount > best.literalCount)) {
                best = t
                bestScore = s
            }
        }
        return if (best != null && bestScore >= similarityThreshold) {
            MatchResult(MatchKind.SIMILAR, best, bestScore, tokens)
        } else {
            MatchResult(MatchKind.NONE, null, bestScore.coerceAtLeast(0.0), tokens)
        }
    }

    companion object {
        const val DEFAULT_THRESHOLD = 0.8

        fun exact(template: List<String>, tokens: List<String>): Boolean {
            if (template.size != tokens.size) return false
            for (i in template.indices) {
                if (!TokenPattern.matches(template[i], tokens[i])) return false
            }
            return true
        }

        /**
         * 고정 토큰 기준 일치율. 같으면 1, 숫자만 다르면(모양이 같으면) 0.5, 다르면 0.
         * 고정 토큰이 하나도 없는 템플릿은 무엇과도 유사하지 않다고 본다.
         */
        fun similarity(template: List<String>, tokens: List<String>): Double {
            if (template.size != tokens.size) return 0.0
            var literal = 0
            var hit = 0.0
            for (i in template.indices) {
                val t = template[i]
                if (t == Masker.WILDCARD) continue
                literal++
                val m = tokens[i]
                hit += when {
                    TokenPattern.matches(t, m) -> 1.0
                    Masker.hasDigit(t) && Masker.shape(t) == Masker.shape(m) -> 0.5
                    else -> 0.0
                }
            }
            return if (literal == 0) 0.0 else hit / literal
        }

        /** 다른 자리를 <*>로 바꾼다. 단어 앞뒤가 같으면 바뀌는 조각만 (saab01LongTran/saab02LongTran -> saab<*>LongTran) */
        fun generalize(template: List<String>, tokens: List<String>): List<String> =
            template.mapIndexed { i, t ->
                val m = tokens.getOrNull(i)
                if (m == null) Masker.WILDCARD else TokenPattern.generalize(t, m)
            }
    }
}
