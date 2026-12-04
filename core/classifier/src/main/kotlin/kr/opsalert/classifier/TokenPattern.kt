package kr.opsalert.classifier

import java.util.concurrent.ConcurrentHashMap

/**
 * 단어(공백으로 나눈 토큰) 안쪽을 다루는 도구.
 *
 * - 조각 나누기: 글자↔숫자, 소문자→대문자, 괄호·기호(: = , / | 등)를 경계로 자른다.
 *   saab03LongTran -> saab | 03 | Long | Tran,  (FREE:<NUM>) -> ( | FREE | : | <NUM> | )
 * - 부분 변수: 단어 일부만 <*> 로 둔 패턴 토큰. saab<*>LongTran 은 saab07LongTran 에 맞고 foo07LongTran 에는 안 맞는다.
 */
object TokenPattern {
    /** 토큰 안의 자리 표시 (마스크 + <*>) */
    val SLOT = Regex("<(?:TS|IP|ID|NUM|\\*)>")

    private val maskedCache = ConcurrentHashMap<String, Regex>()
    private val rawCache = ConcurrentHashMap<String, Regex>()

    /** 단어 전체가 아니라 일부에 <*> 가 있는 토큰 */
    fun isPartial(token: String): Boolean = token != Masker.WILDCARD && token.contains(Masker.WILDCARD)

    /** 패턴 토큰이 (마스킹된) 문자 토큰에 맞는지 */
    fun matches(pattern: String, maskedToken: String): Boolean {
        if (pattern == Masker.WILDCARD || pattern == maskedToken) return true
        if (!isPartial(pattern)) return false
        return maskedRegex(pattern).matches(maskedToken)
    }

    private fun maskedRegex(pattern: String): Regex = maskedCache.getOrPut(pattern) {
        Regex(pattern.split(Masker.WILDCARD).joinToString("(.+?)") { Regex.escape(it) })
    }

    /**
     * 부분 변수 토큰에서 자리 값을 순서대로 뽑는다 (원래 글자 기준). <*>, <NUM> 등 모든 자리.
     * 안 맞으면 null.
     */
    fun slotValues(pattern: String, rawToken: String): List<String>? {
        val re = rawCache.getOrPut(pattern) {
            val sb = StringBuilder()
            var last = 0
            for (m in SLOT.findAll(pattern)) {
                if (m.range.first > last) sb.append(Regex.escape(pattern.substring(last, m.range.first)))
                sb.append("(.+?)")
                last = m.range.last + 1
            }
            if (last < pattern.length) sb.append(Regex.escape(pattern.substring(last)))
            Regex(sb.toString())
        }
        val m = re.matchEntire(rawToken) ?: return null
        return m.groupValues.drop(1)
    }

    private enum class Cls { LOWER, UPPER, LETTER, DIGIT, OTHER }

    private fun cls(c: Char): Cls = when {
        c.isDigit() -> Cls.DIGIT
        c in 'a'..'z' -> Cls.LOWER
        c in 'A'..'Z' -> Cls.UPPER
        c.isLetter() -> Cls.LETTER
        else -> Cls.OTHER
    }

    /** 단어를 조각으로. 자리 표시(<NUM>, <*>)는 한 조각. */
    fun segments(token: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var prev: Cls? = null
        fun flush() {
            if (cur.isNotEmpty()) out += cur.toString()
            cur.clear()
        }
        var i = 0
        while (i < token.length) {
            if (token[i] == '<') {
                val m = SLOT.matchAt(token, i)
                if (m != null) {
                    flush()
                    out += m.value
                    prev = null
                    i = m.range.last + 1
                    continue
                }
            }
            val c = token[i]
            val k = cls(c)
            val boundary = when {
                prev == null -> false
                k == Cls.OTHER || prev == Cls.OTHER -> true
                (k == Cls.DIGIT) != (prev == Cls.DIGIT) -> true
                // 소문자 다음 대문자: camelCase 경계 (LongTran -> Long | Tran)
                prev == Cls.LOWER && k == Cls.UPPER -> true
                // 대문자 연속 뒤 대문자+소문자: XMLParser -> XML | Parser
                prev == Cls.UPPER && k == Cls.UPPER && i + 1 < token.length && cls(token[i + 1]) == Cls.LOWER && cur.length > 1 -> true
                else -> false
            }
            if (boundary) flush()
            cur.append(c)
            prev = k
            i++
        }
        flush()
        return out
    }

    /**
     * 두 단어를 합친 패턴 토큰. 같으면 그대로, 앞뒤 공통 조각이 있으면 가운데만 <*>, 없으면 <*>.
     * 공통 부분에 글자(문자)가 하나도 없으면 (x1/y1 -> <*>1 같은) 의미 없는 부분 변수 대신 <*>.
     */
    fun generalize(pattern: String, token: String): String {
        if (pattern == Masker.WILDCARD) return Masker.WILDCARD
        if (matches(pattern, token)) return pattern
        val a = segments(pattern)
        val b = segments(token)
        val n = minOf(a.size, b.size)
        var pre = 0
        while (pre < n && a[pre] == b[pre] && a[pre] != Masker.WILDCARD) pre++
        var suf = 0
        while (suf < n - pre && a[a.size - 1 - suf] == b[b.size - 1 - suf] && a[a.size - 1 - suf] != Masker.WILDCARD) suf++
        if (pre + suf == 0) return Masker.WILDCARD
        val head = a.subList(0, pre)
        val tail = a.subList(a.size - suf, a.size)
        val literal = (head + tail).filter { !SLOT.matches(it) }
        if (literal.none { s -> s.any { it.isLetter() } }) return Masker.WILDCARD
        return head.joinToString("") + Masker.WILDCARD + tail.joinToString("")
    }

    /**
     * 여러 값에서 바뀌는 조각만 <*> 로 둔 패턴 토큰을 추정한다 (자동 추정).
     * 값이 모두 같으면 그 값, 공통 앞뒤가 없으면 <*>.
     */
    fun infer(values: Collection<String>): String {
        val distinct = values.toSet()
        if (distinct.isEmpty()) return Masker.WILDCARD
        var p = distinct.first()
        for (v in distinct) {
            p = generalize(p, v)
            if (p == Masker.WILDCARD) break
        }
        return p
    }

    /**
     * 사용자가 단어 조각 [from, to] (조각 번호, 포함) 을 바뀌는 부분으로 고른 결과.
     * 이미 있던 <*> 는 유지한다. 조각 전체를 고르면 <*>.
     */
    fun wildcardRange(token: String, from: Int, to: Int): String {
        val segs = segments(token)
        if (segs.isEmpty()) return Masker.WILDCARD
        val lo = from.coerceIn(0, segs.lastIndex)
        val hi = to.coerceIn(lo, segs.lastIndex)
        if (lo == 0 && hi == segs.lastIndex) return Masker.WILDCARD
        val out = segs.subList(0, lo) + Masker.WILDCARD + segs.subList(hi + 1, segs.size)
        // 이웃한 <*> 는 하나로
        val merged = ArrayList<String>()
        for (s in out) if (!(s == Masker.WILDCARD && merged.lastOrNull() == Masker.WILDCARD)) merged += s
        return merged.joinToString("")
    }
}
