package kr.opsalert.classifier

import org.json.JSONArray
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * samples/raw/ 의 실제 문자 백업(JSON)으로 엔진을 평가한다. 파일이 없으면 건너뛴다.
 * 앞 절반 기간으로 템플릿을 뽑고, 뒤 절반 기간이 얼마나 자동 분류되는지 본다.
 */
class RealDataEvaluation {

    data class Sms(val id: Long, val sender: String, val body: String, val date: Long)

    private fun load(): List<Sms> {
        val dir = File(System.getProperty("samples.dir") ?: "samples", "raw")
        val files = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
        assumeTrue("samples/raw/*.json 없음", files.isNotEmpty())
        return files.flatMap { f ->
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { arr.getJSONObject(it) }
                .filter { it.optString("messageDirection") == "INCOMING" || it.optString("type") == "1" }
                .map {
                    Sms(
                        id = it.getString("_id").toLong(),
                        sender = SenderNormalizer.normalize(it.getString("address")),
                        body = it.getString("body"),
                        date = it.getString("date").toLong(),
                    )
                }
        }.sortedBy { it.date }
    }

    @Test
    fun evaluate() {
        val all = load()
        val half = all.size / 2
        val train = all.take(half)
        val test = all.drop(half)

        val threshold = System.getProperty("miner.threshold")?.toDouble() ?: TemplateMiner.DEFAULT_THRESHOLD
        val clusters = TemplateMiner(threshold).mine(train.map { TemplateMiner.Input(it.id, it.sender, it.body) })
        println("== 전체 ${all.size}건, 학습 ${train.size}건 -> 템플릿 ${clusters.size}개 (miner threshold $threshold)")
        val top = clusters.take(20).sumOf { it.count }
        println("   상위 20개 템플릿이 학습 데이터의 ${"%.1f".format(100.0 * top / train.size)}%")
        val singletons = clusters.count { it.count == 1 }
        println("   1건짜리 템플릿 ${singletons}개")
        clusters.take(40).forEach { println("   %5d  %s".format(it.count, it.pattern)) }

        val refs = clusters.mapIndexed { i, c -> TemplateRef(i.toLong() + 1, c.sender, c.pattern) }
        val matcher = TemplateMatcher(refs)
        val counts = mutableMapOf<MatchKind, Int>()
        val unmatchedExamples = linkedSetOf<String>()
        val similarExamples = mutableListOf<String>()
        for (m in test) {
            val r = matcher.match(m.sender, m.body)
            counts[r.kind] = (counts[r.kind] ?: 0) + 1
            if (r.kind == MatchKind.NONE && unmatchedExamples.size < 15) unmatchedExamples += Masker.mask(m.body)
            if (r.kind == MatchKind.SIMILAR && similarExamples.size < 8) {
                similarExamples += "%.2f  %s\n         <- %s".format(r.score, Masker.mask(m.body), r.template!!.pattern)
            }
        }
        println("== 검증 ${test.size}건 (뒤 절반 기간)")
        MatchKind.entries.forEach { k ->
            val n = counts[k] ?: 0
            println("   %-8s %6d  (%.2f%%)".format(k, n, 100.0 * n / test.size))
        }
        // 실시간 흐름 시뮬레이션: 학습 템플릿은 "태깅됨", 새로 생기는 템플릿은 "미분류"
        val tagged = refs.toMutableList()
        val unclassified = mutableListOf<TemplateRef>()
        var nextId = 100_000L
        var created = 0
        var absorbed = 0
        var hitUnclassified = 0
        for (m in test) {
            val all = tagged + unclassified
            val r = TemplateMatcher(all).match(m.sender, m.body)
            if (r.kind != MatchKind.NONE) {
                if (r.template in unclassified) hitUnclassified++
                continue
            }
            val sameSender = unclassified.filter { it.sender == m.sender }
            val a = TemplateMiner.absorbIntoUnclassified(sameSender, r.maskedTokens)
            if (a != null) {
                unclassified.remove(a.first)
                unclassified += TemplateRef(a.first.id, a.first.sender, a.second)
                absorbed++
            } else {
                unclassified += TemplateRef(nextId++, m.sender, Masker.join(r.maskedTokens))
                created++
            }
        }
        println("== 실시간 시뮬레이션: 새 미분류 템플릿 ${created}개 생성, ${absorbed}건 흡수(일반화), 미분류 템플릿 재매칭 ${hitUnclassified}건")
        println("-- 생성된 미분류 템플릿")
        unclassified.take(25).forEach { println("   ${it.pattern}") }

        println("-- 유사 일치 예")
        similarExamples.forEach { println("   $it") }
        println("-- 미분류 예")
        unmatchedExamples.forEach { println("   $it") }
    }
}
