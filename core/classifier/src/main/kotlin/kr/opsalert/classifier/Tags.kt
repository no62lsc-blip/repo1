package kr.opsalert.classifier

/** 태그 종류. 이름 앞에 붙는 표시 이름(label)으로 화면에 보인다. */
enum class TagKind(val label: String) {
    HOST("서버"),
    HOST_GROUP("서버군"),
    DB("DB"),
    TARGET("대상"),
    CUSTOM("태그"),
}

data class TagKey(val kind: TagKind, val name: String) {
    val display: String get() = "${kind.label}:$name"

    /** 거절 목록 저장용 키 */
    val storageKey: String get() = "${kind.name}|$name"
}

/**
 * 태그가 문자에 붙는 방식.
 * - EXACT: 본문의 식별자 단어가 값과 같을 때 (예: DOSPR)
 * - FAMILY: 숫자만 다른 이름 묶음. 값은 숫자를 #으로 바꾼 모양 (예: rnexia#)
 * - KEYWORD: 정규식이 본문 어딘가에 맞을 때 (현상 태그, 사용자 키워드)
 */
enum class TagRuleMode { EXACT, FAMILY, KEYWORD }

data class TagRuleRef(val tagId: Long, val mode: TagRuleMode, val value: String)

data class TagSuggestion(
    val key: TagKey,
    val mode: TagRuleMode,
    val ruleValue: String,
    /** 처음부터 체크된 상태로 보여줄지 */
    val preselected: Boolean,
    val reason: String,
    /** 이미 학습된 태그면 그 id */
    val knownTagId: Long? = null,
)

/** 본문에서 식별자 단어를 뽑는다. 태그 매칭과 추천이 같은 기준을 쓴다. */
object TagTerms {
    data class Term(val text: String, val bracketed: Boolean, val index: Int)

    private val termRegex = Regex("[A-Za-z][A-Za-z0-9_]*")
    private val CAMEL_HOST = Regex("([A-Za-z][a-z]*\\d+)([A-Z][A-Za-z]+)")

    // 시각 표기 [W][10:00:00] 같은 머리는 건너뛴다
    private val headRegex = Regex("^(?:\\[[A-Za-z]]\\s*)?(?:\\[[\\d:./ -]+]\\s*)?")

    fun extract(body: String): List<Term> {
        val s = Masker.normalize(body)
        val head = headRegex.find(s)?.value?.length ?: 0
        val text = s.substring(head)
        return termRegex.findAll(text).flatMap { m ->
            val before = text.getOrNull(m.range.first - 1)
            val beforeBracket = text.getOrNull(m.range.first - 2)
            val after = text.getOrNull(m.range.last + 1)
            // "func(arg)" 처럼 이름에 바로 붙은 괄호는 서버 표기가 아니다
            val bracketed = (before == '[' || before == '(') &&
                (beforeBracket == null || !(beforeBracket.isLetterOrDigit() && beforeBracket.code < 128 || beforeBracket == '_')) &&
                (after == null || after in "])_ ")
            val word = m.value.trimEnd('_')
            // saab03LongTran -> saab03 + LongTran
            val camel = CAMEL_HOST.matchEntire(word)
            if (camel != null) {
                sequenceOf(camel.groupValues[1] to bracketed, camel.groupValues[2] to false)
            } else {
                sequenceOf(word to bracketed)
            }
        }.filter { it.first.length >= 2 }
            .mapIndexed { i, (w, b) -> Term(w, b, i) }
            .toList()
    }
}

/** 저장된 규칙으로 문자에 붙을 태그를 고른다. */
class TagMatcher(rules: List<TagRuleRef>) {
    private val exact = rules.filter { it.mode == TagRuleMode.EXACT }.groupBy({ it.value }, { it.tagId })
    private val family = rules.filter { it.mode == TagRuleMode.FAMILY }.groupBy({ it.value }, { it.tagId })
    private val keywords = rules.filter { it.mode == TagRuleMode.KEYWORD }
        .mapNotNull { r -> runCatching { Regex(r.value) }.getOrNull()?.let { it to r.tagId } }

    fun match(body: String): Set<Long> {
        val out = LinkedHashSet<Long>()
        if (exact.isNotEmpty() || family.isNotEmpty()) {
            for (t in TagTerms.extract(body)) {
                exact[t.text]?.let { out += it }
                if (Masker.hasDigit(t.text)) family[TagSuggester.familyOf(t.text)]?.let { out += it }
            }
        }
        if (keywords.isNotEmpty()) {
            val normalized = Masker.normalize(body)
            for ((regex, id) in keywords) if (regex.containsMatchIn(normalized)) out += id
        }
        return out
    }

    val isEmpty: Boolean get() = exact.isEmpty() && family.isEmpty() && keywords.isEmpty()
}

/**
 * 처음 보는 유형에 붙일 태그를 추천한다. 세 가지 근거를 쓴다.
 * 1. 학습: 전에 수락한 태그 규칙에 맞으면 체크된 상태로 추천
 * 2. 글자 모양: 괄호 안 영문+숫자 = 서버, 대문자 단어 = DB, _ 들어간 이름 = 대상
 *    (무슨 일인지(현상)는 태그가 아니라 카테고리로 본다: CategoryHints)
 * 3. 통계: 여러 템플릿에 반복되는 대문자 단어는 DB일 가능성이 높아 체크
 * 거절한 태그는 다시 추천하지 않는다.
 */
class TagSuggester(
    private val learned: List<Pair<TagRuleRef, TagKey>> = emptyList(),
    private val rejected: Set<String> = emptySet(),
    /** 이 단어가 들어간 서로 다른 템플릿 수 */
    private val templateFrequency: (String) -> Int = { 0 },
) {
    fun suggest(body: String): List<TagSuggestion> {
        val out = LinkedHashMap<TagKey, TagSuggestion>()
        fun add(s: TagSuggestion) {
            if (s.key in out) return
            if (s.knownTagId == null && s.key.storageKey in rejected) return
            out[s.key] = s
        }

        // 1) 학습된 규칙
        val matcher = TagMatcher(learned.map { it.first })
        val keyOf = learned.associate { it.first.tagId to it.second }
        matcher.match(body).forEach { id ->
            val key = keyOf.getValue(id)
            val rule = learned.first { it.first.tagId == id }.first
            add(TagSuggestion(key, rule.mode, rule.value, preselected = true, reason = "전에 붙인 태그", knownTagId = id))
        }
        val learnedTerms = learned.filter { it.first.mode == TagRuleMode.EXACT }.map { it.first.value }.toSet()

        // 2) 글자 모양
        val terms = TagTerms.extract(body)
        val firstTerm = terms.firstOrNull()
        for (t in terms) {
            val w = t.text
            if (w.lowercase() in STOP_WORDS || w in learnedTerms) continue
            when {
                HOST_LIKE.matches(w) && (t.bracketed || t === firstTerm) -> {
                    val why = if (t.bracketed) "괄호 안 이름" else "문자 맨 앞 이름"
                    add(TagSuggestion(TagKey(TagKind.HOST, w), TagRuleMode.EXACT, w, true, why))
                    val family = familyOf(w)
                    add(
                        TagSuggestion(
                            TagKey(TagKind.HOST_GROUP, family.replace("#", "*")),
                            TagRuleMode.FAMILY, family, true, "숫자만 다른 서버를 묶음",
                        ),
                    )
                }
                DB_LIKE.matches(w) -> {
                    val freq = templateFrequency(w)
                    val sure = freq >= 2 || t === firstTerm
                    add(
                        TagSuggestion(
                            TagKey(TagKind.DB, w), TagRuleMode.EXACT, w,
                            preselected = sure,
                            reason = when {
                                freq >= 2 -> "유형 ${freq}개에 반복"
                                t === firstTerm -> "문자 맨 앞 이름"
                                else -> "대문자 이름"
                            },
                        ),
                    )
                }
                w.contains('_') && w.length >= 5 || LOWER_ID.matches(w) ->
                    add(TagSuggestion(TagKey(TagKind.TARGET, w), TagRuleMode.EXACT, w, false, "개체 이름"))
            }
        }

        val order = listOf(TagKind.HOST, TagKind.HOST_GROUP, TagKind.DB, TagKind.TARGET, TagKind.CUSTOM)
        return out.values.sortedWith(
            compareBy<TagSuggestion> { if (it.knownTagId != null) 0 else 1 }.thenBy { order.indexOf(it.key.kind) },
        )
    }

    companion object {
        /** 영문 뒤에 숫자가 붙은 이름: saab01, rnexia01, Dolp01, RNEXIA01, meg6011p */
        val HOST_LIKE = Regex("[A-Za-z]+\\d+[A-Za-z]?")

        /** 소문자 영문+숫자 개체 이름 (대상 후보) */
        private val LOWER_ID = Regex("[a-z]+\\d+[a-z]?")

        /** 서버군 규칙 값: 소문자로 바꾸고 숫자를 #으로. RNEXIA01 과 rnexia02 는 같은 묶음이다. */
        fun familyOf(term: String): String = Masker.shape(term.lowercase())

        /** 대문자 3~10자 (끝에 숫자 허용): DOSPR, DOINDB, BIELO001 */
        val DB_LIKE = Regex("[A-Z]{3,10}\\d*")

        val STOP_WORDS = setOf(
            "usage", "free", "total", "active", "database", "count", "process", "check", "db", "irs",
            "err", "error", "severe", "warning", "warni", "summury", "summary", "dump", "min", "avg", "max",
            "mb", "gb", "kb", "fs", "usable", "data", "fail", "oserror", "and", "ora", "unable", "extend",
            "to", "in", "of", "the", "for", "by", "id", "trace", "ping", "detected", "deadlock", "down",
            "qdepth", "longtran", "tablespace", "host_time", "batch", "job", "w", "cpu", "sql", "uow",
            "status", "dynamic", "lq", "info", "event", "rows", "user", "wait", "sec", "locks", "held",
            "mem", "long", "es", "is", "on", "temp", "segment", "file", "details", "resolved",
        )
    }
}

/**
 * 카테고리 = 무슨 일(현상). 본문 키워드로 카테고리를 추천하고, 처음 만들 때의 기본 등급을 정한다.
 * 테이블스페이스는 무시 가능(L), 큐적체는 평소엔 L이되 급증·평소초과 조건으로 H (MonitorPresets).
 */
object CategoryHints {
    data class Hint(val name: String, val regex: Regex, val defaultLevel: Level)

    val ALL: List<Hint> = listOf(
        Hint("테이블스페이스", Regex("(?i)tablespace|\\w+_TBS\\b|\\bTS_\\w+ USAGE|\\bTS_\\w+ usage"), Level.L),
        Hint("큐적체", Regex("(?i)qdepth|큐"), Level.L),
        Hint("프로세스다운", Regex("(?i)\\bdown\\b"), Level.H),
        Hint("데드락", Regex("(?i)deadlock"), Level.H),
        Hint("오라클오류", Regex("\\bORA-\\d+"), Level.H),
        Hint("처리지연", Regex("지연"), Level.M),
        Hint("장기수행", Regex("(?i)수행중|longtran|long UOW"), Level.M),
        Hint("디스크그룹", Regex("(?i)usable"), Level.M),
        Hint("오류", Regex("(?i)\\b(?:severe|error)\\b"), Level.M),
    )

    /** 본문에 맞는 카테고리 이름 (앞쪽이 더 구체적) */
    fun suggest(body: String): List<Hint> {
        val s = Masker.normalize(body)
        return ALL.filter { it.regex.containsMatchIn(s) }
    }

    fun defaultLevelFor(name: String): Level? = ALL.firstOrNull { it.name == name.trim() }?.defaultLevel
}
