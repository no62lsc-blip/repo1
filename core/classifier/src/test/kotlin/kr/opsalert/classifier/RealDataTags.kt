package kr.opsalert.classifier

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** samples/raw 실제 데이터로 태그 추천 결과를 눈으로 확인한다 (커밋되지 않는 데이터, 없으면 건너뜀). */
class RealDataTags {
    @Test
    fun printSuggestions() {
        val dir = File(System.getProperty("samples.dir") ?: "samples", "raw")
        assumeTrue(dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().isNotEmpty())
        val all = RealDataEvaluation().load()
        val clusters = TemplateMiner().mine(all.map { TemplateMiner.Input(it.id, it.sender, it.body) })
        val freq = HashMap<String, Int>()
        clusters.forEach { c -> Masker.tokens(c.pattern).flatMap { tok -> TagTerms.extract(tok).map { it.text } }.toSet().forEach { freq[it] = (freq[it] ?: 0) + 1 } }
        val suggester = TagSuggester(templateFrequency = { freq[it] ?: 0 })
        var total = 0
        var checkedTotal = 0
        clusters.take(40).forEach { c ->
            val s = suggester.suggest(c.examples.first())
            total += s.size
            checkedTotal += s.count { it.preselected }
            println("%5d %s".format(c.count, c.pattern))
            println("      " + s.joinToString("  ") { (if (it.preselected) "[v]" else "[ ]") + it.key.display })
        }
        println("== 상위 40개 유형: 추천 ${total}개, 체크 ${checkedTotal}개")
    }
}
