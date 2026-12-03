package kr.opsalert.classifier

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId

/**
 * 실제 문자로 기본 관제 설정을 돌려 하루 알림 수를 본다. samples/raw 가 없으면 건너뛴다.
 * 카테고리는 CategoryHints 추천대로(없으면 "기타" M), 평소값은 앞 절반으로 배우고 뒤 절반을 판정한다.
 */
class RealDataMonitor {
    @Test
    fun maskDetailedMatchesMaskOnRealData() {
        for (m in RealDataEvaluation().load()) {
            assertEquals(Masker.mask(m.body), Masker.join(Masker.maskDetailed(m.body).tokens))
        }
    }

    @Test
    fun simulateDefaults() {
        val all = RealDataEvaluation().load()
        val clusters = TemplateMiner().mine(all.map { TemplateMiner.Input(it.id, it.sender, it.body) })
        val refs = clusters.mapIndexed { i, c -> TemplateRef(i + 1L, c.sender, c.pattern) }
        val matcher = TemplateMatcher(refs)
        val catNames = listOf("미분류") + CategoryHints.ALL.map { it.name } + "기타"
        val catId = catNames.withIndex().associate { (i, n) -> n to i + 1L }
        val catLevel = CategoryHints.ALL.associate { catId.getValue(it.name) to it.defaultLevel } + (catId.getValue("기타") to Level.M)
        val tplCat = HashMap<Long, Long>()
        val tplDefs = HashMap<Long, List<VarDef>>()
        val firstBody = HashMap<Long, String>()

        val facts = all.map { m ->
            val t = matcher.match(m.sender, m.body).template!!
            firstBody.putIfAbsent(t.id, m.body)
            val cat = tplCat.getOrPut(t.id) {
                catId.getValue(CategoryHints.suggest(m.body).firstOrNull()?.name ?: "기타")
            }
            val defs = tplDefs.getOrPut(t.id) { Variables.suggest(t.pattern, m.body, catNames[(cat - 1).toInt()]) }
            val v = Variables.values(t.pattern, defs, m.body)
            MsgFacts(m.id, m.date, cat, t.id, emptySet(), v, v.targetKey ?: "t${t.id}", Masker.normalize(m.body))
        }
        val half = facts.size / 2
        val train = facts.take(half)
        val test = facts.drop(half)
        val baselines = train.flatMap { f -> f.values.numbers.map { (k, v) -> Triple(f.categoryId, k, f.targetKey) to v } }
            .groupBy({ it.first }, { it.second })
            .mapValues { BaselineStat.of(it.value) }
        val queueCat = catId.getValue("큐적체")

        val zone = ZoneId.of("Asia/Seoul")
        fun run(label: String, conds: List<ConditionSpec>, grouper: Grouper = Grouper()) {
            val r = Simulator(MonitorEngine(conds, zone), grouper) { c, n, k -> baselines[Triple(c, n, k)] }
                .run(test, { "기본:" + catNames[(it.categoryId - 1).toInt()] }) { catLevel[it.categoryId] ?: Level.M }
            println(
                "== $label: ${r.messages}건 / %.1f일 -> 알림 %d회 (하루 %.1f), 묶음 %d, 억제 %d, 등급 %s"
                    .format(r.days, r.notified, r.perDay, r.grouped, r.suppressed, r.byLevel.toSortedMap()),
            )
            r.byName.entries.sortedByDescending { it.value }.take(12)
                .forEach { println("   %5d (하루 %.1f) %s".format(it.value, it.value / r.days, it.key)) }
        }
        val defaults = listOf(MonitorPresets.burst(1), MonitorPresets.queue(queueCat, 2))
        run("기본 설정 (묶기 2h/다시 4h)", defaults)
        run("기본 설정, 묶기 30분/다시 1시간", defaults, Grouper(30 * MonitorEngine.MINUTE, 60 * MonitorEngine.MINUTE))
        run("기본 설정, 묶기 없음", defaults, Grouper(groupWindowMillis = -1))
        run("큐 조건만", listOf(MonitorPresets.queue(queueCat, 2)))
        // 사용자가 기타를 L로 두는 경우 (테이블스페이스처럼 무시)
        val quietOther = catLevel + (catId.getValue("기타") to Level.L)
        val r = Simulator(MonitorEngine(defaults, zone), Grouper()) { c, n, k -> baselines[Triple(c, n, k)] }
            .run(test, { "기본:" + catNames[(it.categoryId - 1).toInt()] }) { quietOther[it.categoryId] ?: Level.M }
        println("== 기타=L 가정: 알림 %d회 (하루 %.1f), H %d".format(r.notified, r.perDay, r.byLevel[Level.H] ?: 0))
        val h = 60 * MonitorEngine.MINUTE
        for ((g, rmd) in listOf(h to 3 * h, 3 * h to 6 * h)) {
            run("묶기 ${g / h}h/다시 ${rmd / h}h", defaults, Grouper(g, rmd))
        }
        // 대상(키) 수: 묶기가 잘게 쪼개지는지
        test.groupBy { it.categoryId }.forEach { (c, l) ->
            println("   %s: %d건, 대상 %d개".format(catNames[(c - 1).toInt()], l.size, l.map { it.targetKey }.distinct().size))
        }
        val queueVars = tplDefs.filter { tplCat[it.key] == queueCat }.map { (id, d) -> "${refs[(id - 1).toInt()].pattern} -> ${d.map { it.name }}" }
        println("== 큐적체 템플릿 변수")
        queueVars.take(10).forEach { println("   $it") }
    }
}
