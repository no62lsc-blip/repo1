package kr.opsalert.classifier

/** 중요도. L = 알람 없음, M = 알람 1회, H = 확인할 때까지 반복. */
enum class Level { L, M, H }

/** 분류 근거. LEVEL_RULE·TAG 는 3단계 이전 기록용(3.5부터는 CONDITION). */
enum class ClassifiedBy { TEMPLATE, LEVEL_RULE, MANUAL, UNMATCHED, TAG, CONDITION }

/** LevelRule 매칭 방식. */
enum class MatchType { KEYWORD, REGEX }

/**
 * 발신번호 정규화. 숫자만 남긴다.
 * 국내 번호의 +82 표기는 0으로 바꾼다 (+821012345678 -> 01012345678).
 */
object SenderNormalizer {
    fun normalize(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return if (raw.trim().startsWith("+82") && digits.startsWith("82")) {
            "0" + digits.removePrefix("82")
        } else {
            digits
        }
    }
}

/** 중복 판별 키: 발신번호 + 발신 시각 + 본문 해시. SMS/MMS, 실시간/가져오기 모두 같은 키를 쓴다. */
object DedupKey {
    fun of(sender: String, sentAtMillis: Long, body: String): String {
        val normalizedBody = body.replace("\r\n", "\n").trim()
        val md = java.security.MessageDigest.getInstance("SHA-1")
        val hash = md.digest(normalizedBody.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)
        return "${SenderNormalizer.normalize(sender)}|$sentAtMillis|$hash"
    }
}
