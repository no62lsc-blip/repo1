package kr.opsalert.classifier

/**
 * 1단계: 본문 정리와 변수 마스킹.
 *
 * 순서가 중요하다. 날짜를 먼저 바꾸지 않으면 날짜 안의 숫자가 <NUM>으로 쪼개진다.
 * 숫자는 "독립된 숫자"만 바꾼다. 호스트명·객체명 안의 숫자(DUHFMP01, TS_HFU_DN01)는
 * 건드리지 않는다. 그런 글자 변수는 템플릿 단계의 <*>가 처리한다.
 */
object Masker {
    const val TS = "<TS>"
    const val IP = "<IP>"
    const val ID = "<ID>"
    const val NUM = "<NUM>"
    const val WILDCARD = "<*>"

    /** 통신사·발송 시스템이 붙이는 머리말. 분류에 의미가 없으므로 뗀다. */
    private val prefixes = listOf("[Web발신]", "[web발신]", "[국외발신]", "[국제발신]", "(광고)")

    // 앞뒤가 영숫자·밑줄이 아니어야 독립된 값으로 본다
    private const val L = "(?<![A-Za-z0-9_])"
    private const val R = "(?![A-Za-z0-9_])"

    private val rules: List<Pair<Regex, String>> = listOf(
        // 1. 날짜·시각
        Regex("$L\\d{4}[-./]\\d{1,2}[-./]\\d{1,2}(?:[ T]\\d{1,2}:\\d{2}(?::\\d{2})?(?:\\.\\d+)?)?$R") to TS,
        Regex("$L\\d{1,2}/\\d{1,2} \\d{1,2}:\\d{2}(?::\\d{2})?$R") to TS,
        Regex("$L\\d{1,2}:\\d{2}:\\d{2}(?:\\.\\d+)?$R") to TS,
        Regex("$L\\d{1,2}:\\d{2}$R") to TS,
        // 2. IP 주소 (포트 포함)
        Regex("$L\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d{1,5})?$R") to IP,
        // 3. 16진수·긴 ID (숫자를 하나 이상 포함한 8자 이상 16진수)
        Regex("${L}0x[0-9A-Fa-f]+$R") to ID,
        Regex("$L(?=[0-9A-Fa-f]*\\d)(?=[0-9A-Fa-f]*[A-Fa-f])[0-9A-Fa-f]{8,}$R") to ID,
        // 4. 숫자 (부호, 천 단위 쉼표, 소수, 단위 포함)
        Regex("$L(?<!\\.)[-+]?\\d[\\d,]*(?:\\.\\d+)?(?:%|[KMGT]i?B|[KMGT]|ms|s|초|분|시간|건|회|개|대|명)?$R(?!\\.\\d)") to NUM,
    )

    /** 머리말 제거, 줄바꿈·연속 공백을 공백 하나로. */
    fun normalize(body: String): String {
        var s = body.trim()
        var changed = true
        while (changed) {
            changed = false
            for (p in prefixes) {
                if (s.startsWith(p)) {
                    s = s.removePrefix(p).trimStart()
                    changed = true
                }
            }
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    /** 정리 + 마스킹한 문자열 */
    fun mask(body: String): String {
        var s = normalize(body)
        for ((regex, token) in rules) s = regex.replace(s, token)
        return s
    }

    fun tokens(masked: String): List<String> =
        if (masked.isEmpty()) emptyList() else masked.split(' ')

    fun maskTokens(body: String): List<String> = tokens(mask(body))

    fun join(tokens: List<String>): String = tokens.joinToString(" ")

    /** 숫자를 #으로 바꾼 토큰 모양. saab01 과 saab02 는 같은 모양이다. */
    fun shape(token: String): String = token.replace(Regex("\\d+"), "#")

    fun hasDigit(token: String): Boolean = token.any { it.isDigit() }
}
