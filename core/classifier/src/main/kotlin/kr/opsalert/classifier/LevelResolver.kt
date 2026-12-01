package kr.opsalert.classifier

data class LevelRuleRef(
    val id: Long,
    val matchType: MatchType,
    val expression: String,
    val level: Level,
    val priority: Int,
) {
    private val regex: Regex? = when (matchType) {
        MatchType.REGEX -> runCatching { Regex(expression) }.getOrNull()
        MatchType.KEYWORD -> null
    }

    fun matches(body: String): Boolean = when (matchType) {
        MatchType.KEYWORD -> expression.isNotEmpty() && body.contains(expression, ignoreCase = true)
        MatchType.REGEX -> regex?.containsMatchIn(body) ?: false
    }
}

data class LevelDecision(val level: Level, val rule: LevelRuleRef?)

/**
 * 3단계: 등급 결정. 위에서부터 처음 해당하는 값을 쓴다.
 * 1) 카테고리의 LevelRule 중 조건에 맞는 것 (priority 순)
 * 2) Template.levelOverride
 * 3) Category.defaultLevel
 */
object LevelResolver {
    fun resolve(
        body: String,
        rules: List<LevelRuleRef>,
        templateOverride: Level?,
        categoryDefault: Level,
    ): LevelDecision {
        val normalized = Masker.normalize(body)
        rules.sortedWith(compareBy<LevelRuleRef> { it.priority }.thenBy { it.id })
            .firstOrNull { it.matches(normalized) }
            ?.let { return LevelDecision(it.level, it) }
        return LevelDecision(templateOverride ?: categoryDefault, null)
    }
}
