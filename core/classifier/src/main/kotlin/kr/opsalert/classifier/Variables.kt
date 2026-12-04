package kr.opsalert.classifier

enum class VarType { NUMBER, TEXT }

/**
 * 템플릿 안의 값 자리. 숫자 자리는 <NUM>, 글자 자리는 <*> (또는 <IP>).
 * tokenIndex = 템플릿 토큰 위치, occ = 그 토큰 안에서 몇 번째 마스크인지.
 */
data class VarSlot(val tokenIndex: Int, val occ: Int, val type: VarType) {
    val key: String get() = "$tokenIndex:$occ"
}

/**
 * 사용자가 보는 변수. code 는 화면 표시용 {N1}/{T1}, name 은 조건에서 부르는 이름.
 * 같은 카테고리 안에서는 같은 이름이 같은 값이다 (템플릿이 달라도 "큐길이"는 하나로 본다).
 * isKey = 대상 구분. 켜진 글자 변수 값이 평소값·직전값을 따로 세는 기준이 된다.
 */
data class VarDef(
    val slotKey: String,
    val code: String,
    val name: String,
    val type: VarType,
    val isKey: Boolean,
)

/** 한 문자에서 뽑은 값 */
data class VarValues(
    val numbers: Map<String, Double>,
    val texts: Map<String, String>,
    /** 대상 구분 값을 이은 것. 대상 변수가 없으면 null (호출 측이 템플릿 id로 채운다) */
    val targetKey: String?,
) {
    val isEmpty: Boolean get() = numbers.isEmpty() && texts.isEmpty()

    /** 저장용 한 줄 표현: "N|큐길이|576515\nT|서버|DEID2" */
    fun encode(): String = buildString {
        numbers.forEach { (k, v) -> append("N|").append(k).append('|').append(fmt(v)).append('\n') }
        texts.forEach { (k, v) -> append("T|").append(k).append('|').append(v.replace('\n', ' ')).append('\n') }
    }.trimEnd('\n')

    companion object {
        val EMPTY = VarValues(emptyMap(), emptyMap(), null)

        fun decode(s: String?, targetKey: String? = null): VarValues {
            if (s.isNullOrBlank()) return EMPTY.copy(targetKey = targetKey)
            val n = LinkedHashMap<String, Double>()
            val t = LinkedHashMap<String, String>()
            for (line in s.split('\n')) {
                val parts = line.split('|', limit = 3)
                if (parts.size < 3) continue
                when (parts[0]) {
                    "N" -> parts[2].toDoubleOrNull()?.let { n[parts[1]] = it }
                    "T" -> t[parts[1]] = parts[2]
                }
            }
            return VarValues(n, t, targetKey)
        }

        fun fmt(v: Double): String =
            if (v == Math.floor(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
    }
}

object Variables {
    private val NUMBER = Regex("[-+]?\\d+(?:\\.\\d+)?")

    fun slots(pattern: String): List<VarSlot> {
        val out = ArrayList<VarSlot>()
        Masker.tokens(pattern).forEachIndexed { i, tok ->
            if (tok == Masker.WILDCARD) {
                out += VarSlot(i, 0, VarType.TEXT)
            } else {
                slotRegex(tok).findAll(tok).forEachIndexed { occ, m ->
                    when (m.value) {
                        Masker.NUM -> out += VarSlot(i, occ, VarType.NUMBER)
                        Masker.IP, Masker.WILDCARD -> out += VarSlot(i, occ, VarType.TEXT)
                    }
                }
            }
        }
        return out
    }

    /** 부분 변수 토큰이면 <*> 도 자리로 센다. 아니면 예전처럼 마스크만 (기존 slotKey 유지) */
    private fun slotRegex(tok: String): Regex = if (TokenPattern.isPartial(tok)) TokenPattern.SLOT else Masker.MASK_IN_TOKEN

    /** slotKey -> 원래 값. 템플릿과 토큰 수가 다르면 빈 맵. */
    fun extract(pattern: String, body: String): Map<String, String> =
        extract(Masker.tokens(pattern), Masker.maskDetailed(body))

    fun extract(patternTokens: List<String>, d: Masker.Detailed): Map<String, String> {
        if (patternTokens.size != d.tokens.size) return emptyMap()
        val out = LinkedHashMap<String, String>()
        patternTokens.forEachIndexed { i, tok ->
            if (tok == Masker.WILDCARD) {
                out["$i:0"] = d.raw[i]
            } else if (tok == d.tokens[i]) {
                d.values[i].forEachIndexed { occ, (_, v) -> out["$i:$occ"] = v }
            } else if (TokenPattern.isPartial(tok) && TokenPattern.matches(tok, d.tokens[i])) {
                TokenPattern.slotValues(tok, d.raw[i])?.forEachIndexed { occ, v -> out["$i:$occ"] = v }
            }
        }
        return out
    }

    /** "147,170.2031MB" -> 147170.2031, "96.1%" -> 96.1 */
    fun parseNumber(raw: String): Double? =
        NUMBER.find(raw.replace(",", ""))?.value?.toDoubleOrNull()

    /** 정의대로 값을 뽑는다. */
    fun values(pattern: String, defs: List<VarDef>, body: String): VarValues {
        val tokens = Masker.tokens(pattern)
        val d = Masker.maskDetailed(body)
        // 유사 일치로 들어와 고정 단어가 다른 자리(DUIP1 대신 DEID2)는 다른 대상으로 본다
        val diffs = if (tokens.size == d.tokens.size) {
            tokens.indices.filter { i -> !TokenPattern.matches(tokens[i], d.tokens[i]) }.map { d.raw[it] }
        } else {
            emptyList()
        }
        if (defs.isEmpty()) return VarValues.EMPTY.copy(targetKey = diffs.takeIf { it.isNotEmpty() }?.joinToString("|"))
        val raw = extract(tokens, d)
        val n = LinkedHashMap<String, Double>()
        val t = LinkedHashMap<String, String>()
        val keys = ArrayList<String>()
        for (d in defs) {
            val v = raw[d.slotKey] ?: continue
            when (d.type) {
                VarType.NUMBER -> parseNumber(v)?.let { n[d.name] = it }
                VarType.TEXT -> t[d.name] = v
            }
            if (d.isKey) keys += v
        }
        keys += diffs
        return VarValues(n, t, keys.takeIf { it.isNotEmpty() }?.joinToString("|"))
    }

    /** 템플릿을 {N1} {T1} 표기로 */
    fun display(pattern: String, defs: List<VarDef>): String {
        val byKey = defs.associateBy { it.slotKey }
        return Masker.tokens(pattern).mapIndexed { i, tok ->
            if (tok == Masker.WILDCARD) {
                byKey["$i:0"]?.let { "{${it.code}}" } ?: tok
            } else {
                var occ = -1
                slotRegex(tok).replace(tok) { m ->
                    occ++
                    byKey["$i:$occ"]?.let { "{${it.code}}" } ?: m.value
                }
            }
        }.joinToString(" ")
    }

    /**
     * 변수 이름 추천. 앞뒤 글자와 값 모양을 본다.
     * existing = 같은 카테고리에서 이미 쓰는 (slot 모양 무관) 이름. 같은 문맥이면 같은 이름이 나오므로 자연히 공유된다.
     */
    fun suggest(pattern: String, example: String, categoryName: String? = null): List<VarDef> {
        val tokens = Masker.tokens(pattern)
        val raw = extract(pattern, example)
        val used = HashMap<String, Int>()
        var nCount = 0
        var tCount = 0
        val body = Masker.normalize(example)
        val queueContext = (categoryName?.contains("큐") == true) || Regex("(?i)qdepth|큐").containsMatchIn(body)
        return slots(pattern).map { s ->
            val code = if (s.type == VarType.NUMBER) "N${++nCount}" else "T${++tCount}"
            val value = raw[s.key].orEmpty()
            val base = when (s.type) {
                VarType.NUMBER -> numberName(tokens, s, value, queueContext, body)
                VarType.TEXT -> textName(value)
            } ?: code
            val k = used.merge(base, 1, Int::plus)!!
            val name = if (k == 1) base else "$base$k"
            VarDef(s.key, code, name, s.type, isKey = s.type == VarType.TEXT && looksLikeTarget(value))
        }
    }

    private fun numberName(tokens: List<String>, s: VarSlot, value: String, queue: Boolean, body: String): String? {
        val tok = tokens[s.tokenIndex]
        // 같은 토큰 안의 마스크 앞 글자 (usage:<NUM>, (FREE:<NUM>)
        val inside = Masker.MASK_IN_TOKEN.split(tok).getOrNull(s.occ).orEmpty()
        // 가까운 글자부터 본다
        val near = buildList {
            add(inside)
            var j = s.tokenIndex - 1
            while (j >= 0 && size < 4) {
                val t = tokens[j]
                if (t.any { it.isLetter() } && !Masker.MASK_IN_TOKEN.containsMatchIn(t) && t != Masker.WILDCARD) add(t)
                j--
            }
        }.map { it.lowercase() }
        val after = tokens.getOrNull(s.tokenIndex + 1).orEmpty().lowercase()
        val unit = value.replace(Regex("[-+\\d.,]"), "").lowercase()
        when {
            queue && (after.startsWith("건") || unit == "건") -> return "큐길이"
            unit == "초" || after.startsWith("초") -> return "수행시간"
            unit == "분" || after.startsWith("분") -> return if ("지연" in body) "지연분" else "분"
            unit == "대" || after.startsWith("대") -> return "대수"
            unit == "시" || (after.startsWith("시") && !after.startsWith("시간")) -> return "시각"
        }
        near.forEachIndexed { i, w ->
            when {
                "depth" in w -> return "큐길이"
                "usable" in w -> return "가용량"
                "free" in w -> return "여유공간"
                "total" in w -> return "전체용량"
                "usage" in w || "사용률" in w ->
                    return if ("fs" in w || near.getOrNull(i + 1)?.contains("fs") == true) "FS사용률" else "사용률"
            }
        }
        keyBefore(tokens, s, inside)?.let { return it }
        return when {
            unit == "%" || after.startsWith("%") -> "사용률"
            unit == "건" || after.startsWith("건") -> "건수"
            else -> null
        }
    }

    /** key=value, key: value 모양이면 key 를 이름으로 (host_time = 0.0131 -> host_time) */
    private fun keyBefore(tokens: List<String>, s: VarSlot, inside: String): String? {
        val sep = Regex("[=:]\\s*$")
        if (sep.containsMatchIn(inside)) {
            val k = inside.replace(sep, "").takeLastWhile { it.isLetterOrDigit() || it == '_' || it == '.' }
            if (k.any { it.isLetter() }) return k
        }
        val prev = tokens.getOrNull(s.tokenIndex - 1) ?: return null
        val key = when {
            prev == "=" || prev == ":" -> tokens.getOrNull(s.tokenIndex - 2)
            prev.endsWith("=") || prev.endsWith(":") -> prev.dropLast(1)
            else -> null
        } ?: return null
        val k = key.trim { !(it.isLetterOrDigit() || it == '_') }
        return k.takeIf { it.isNotEmpty() && it.any { c -> c.isLetter() } && !Masker.MASK_IN_TOKEN.containsMatchIn(it) && it != Masker.WILDCARD }
    }

    /** 대상 구분으로 쓸 만한 글자 값: 영문·숫자 이름 (괄호 같은 기호로 시작하지 않음) */
    private val IDENT = Regex("[A-Za-z0-9가-힣][A-Za-z0-9가-힣_.\\-]*")

    /** 대상 구분으로 쓸 값: 숫자·밑줄이 들어가거나 대문자 이름 (DUIP1, rnexia01, TS_A, DEID). 평범한 단어(Usage)는 아님 */
    fun looksLikeTarget(value: String): Boolean =
        IDENT.matches(value) && (value.any { it.isDigit() } || '_' in value || (value.length >= 3 && value.all { it.isUpperCase() || it.isDigit() }))

    private fun textName(value: String): String = when {
        !IDENT.matches(value) -> "글자"
        value.all { it.isDigit() } -> "번호"
        TagSuggester.HOST_LIKE.matches(value) && value.any { it.isLowerCase() } -> "서버"
        TagSuggester.DB_LIKE.matches(value) -> "대상"
        else -> "대상"
    }
}

/** 템플릿에 저장하는 변수 정의 직렬화: 줄마다 "slotKey|code|name|type|key" */
object VarDefCodec {
    fun encode(defs: List<VarDef>): String =
        defs.joinToString("\n") { "${it.slotKey}|${it.code}|${it.name.replace("|", "/").replace("\n", " ")}|${it.type}|${if (it.isKey) 1 else 0}" }

    fun decode(s: String?): List<VarDef>? {
        if (s == null) return null
        if (s.isBlank()) return emptyList()
        return s.split('\n').mapNotNull { line ->
            val p = line.split('|')
            if (p.size < 5) return@mapNotNull null
            VarDef(p[0], p[1], p[2], runCatching { VarType.valueOf(p[3]) }.getOrDefault(VarType.TEXT), p[4] == "1")
        }
    }

    /** 저장된 정의가 이 템플릿 자리와 맞으면 그대로, 아니면(템플릿이 넓어짐) 추천 */
    fun resolve(stored: String?, pattern: String, example: String, categoryName: String?): List<VarDef> {
        val slots = Variables.slots(pattern).map { it.key }.toSet()
        val defs = decode(stored)
        return if (defs != null && defs.all { it.slotKey in slots }) defs else Variables.suggest(pattern, example, categoryName)
    }
}
