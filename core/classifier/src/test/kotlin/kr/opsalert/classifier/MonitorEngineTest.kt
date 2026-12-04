package kr.opsalert.classifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class MonitorEngineTest {
    private val zone = ZoneId.of("Asia/Seoul")
    private val min = MonitorEngine.MINUTE
    private val t0 = LocalDateTime.of(2026, 12, 2, 10, 0).atZone(zone).toInstant().toEpochMilli() // 수요일

    private class Hist(val list: List<MsgFacts>, val stats: Map<String, BaselineStat> = emptyMap()) : History {
        override fun recent(since: Long) = list.filter { it.at >= since }
        override fun baseline(categoryId: Long, varName: String, targetKey: String) = stats["$categoryId|$varName|$targetKey"]
    }

    private fun msg(id: Long, at: Long, cat: Long = 5, tags: Set<Long> = emptySet(), q: Double? = null, target: String = "DEID2") =
        MsgFacts(
            id, at, cat, 10, tags,
            VarValues(q?.let { mapOf("큐길이" to it) } ?: emptyMap(), emptyMap(), target), target, "body $id",
        )

    @Test
    fun unclassifiedIsAlwaysHAndNotSuppressible() {
        val sup = ConditionSpec(1, "작업", CondKind.SUPPRESS, Tier.USER_TAG, tagIds = setOf(7), allowH = false)
        val e = MonitorEngine(listOf(sup), zone).evaluate(msg(1, t0, cat = 1, tags = setOf(7)), Level.L, Hist(emptyList()))
        assertEquals(Level.H, e.level)
        assertEquals(Tier.ALL, e.tier)
    }

    @Test
    fun burstCountsAcrossAllMessages() {
        val engine = MonitorEngine(listOf(MonitorPresets.burst(1)), zone)
        val past = (1..9L).map { msg(it, t0 - it * 5_000, cat = it + 10) }
        val e = engine.evaluate(msg(100, t0), Level.L, Hist(past))
        assertEquals(Level.H, e.level)
        assertEquals("cond:1", e.incidentKey)
        val e2 = engine.evaluate(msg(100, t0), Level.L, Hist(past.drop(1)))
        assertEquals(Level.L, e2.level)
    }

    @Test
    fun queueBaselineAndPrevRatio() {
        val engine = MonitorEngine(listOf(MonitorPresets.queue(5, 2)), zone)
        val stat = BaselineStat.of((1..100).map { it.toDouble() * 10 }) // p95 = 950.5
        val hist = Hist(listOf(msg(1, t0 - 5 * min, q = 300.0)), mapOf("5|큐길이|DEID2" to stat))
        assertEquals(Level.L, engine.evaluate(msg(2, t0, q = 500.0), Level.L, hist).level)
        val doubled = engine.evaluate(msg(2, t0, q = 650.0), Level.L, hist)
        assertEquals(Level.H, doubled.level)
        assertTrue(doubled.note(), doubled.note().contains("배"))
        assertEquals(Level.H, engine.evaluate(msg(2, t0, q = 1000.0), Level.L, Hist(emptyList(), hist.stats)).level)
        // 직전 값이 15분보다 오래되면 비교하지 않는다
        val old = Hist(listOf(msg(1, t0 - 20 * min, q = 300.0)), hist.stats)
        assertEquals(Level.L, engine.evaluate(msg(2, t0, q = 650.0), Level.L, old).level)
        // 다른 대상의 값과는 비교하지 않는다
        val other = Hist(listOf(msg(1, t0 - 5 * min, q = 300.0, target = "DUIP6")), hist.stats)
        assertEquals(Level.L, engine.evaluate(msg(2, t0, q = 650.0), Level.L, other).level)
    }

    @Test
    fun baselineLearningFallsBackToFixedValueWithWarning() {
        val c = ConditionSpec(
            3, "큐", tier = Tier.CATEGORY, categoryId = 5, useValue = true,
            valueRules = listOf(ValueRule("큐길이", ValueOp.BASELINE, number = 1000.0)),
        )
        val few = BaselineStat.of(listOf(1.0, 2.0))
        val h = Hist(emptyList(), mapOf("5|큐길이|DEID2" to few))
        val e = MonitorEngine(listOf(c), zone).evaluate(msg(1, t0, q = 1200.0), Level.L, h)
        assertEquals(Level.H, e.level)
        assertTrue(e.warnings.single().contains("학습 중"))
        val noFixed = c.copy(valueRules = listOf(ValueRule("큐길이", ValueOp.BASELINE)))
        val e2 = MonitorEngine(listOf(noFixed), zone).evaluate(msg(1, t0, q = 1200.0), Level.L, h)
        assertEquals(Level.L, e2.level)
        assertTrue(e2.warnings.single().contains("판정 안 함"))
    }

    @Test
    fun suppressionBlocksOwnTierAndBelowOnly() {
        val workTag = 7L
        val sup = ConditionSpec(1, "작업중", CondKind.SUPPRESS, Tier.USER_TAG, tagIds = setOf(workTag))
        val catM = ConditionSpec(2, "카테고리 M", tier = Tier.CATEGORY, categoryId = 5, level = Level.M)
        val tagM = ConditionSpec(3, "태그 M", tier = Tier.USER_TAG, tagIds = setOf(workTag), level = Level.M)
        val engine = MonitorEngine(listOf(sup, catM, tagM), zone)
        val e = engine.evaluate(msg(1, t0, tags = setOf(workTag)), Level.M, Hist(emptyList()))
        assertEquals(Level.L, e.level)
        assertTrue(e.isSuppressed)
        assertEquals(3, e.suppressed.size)

        // ③ 억제는 ② 알림을 막지 못한다
        val sup3 = sup.copy(tier = Tier.CATEGORY, tagIds = emptySet(), categoryId = 5)
        val e2 = MonitorEngine(listOf(sup3, tagM), zone).evaluate(msg(1, t0, tags = setOf(workTag)), Level.L, Hist(emptyList()))
        assertEquals(Level.M, e2.level)
        assertEquals(Tier.USER_TAG, e2.tier)
    }

    @Test
    fun suppressionKeepsHAndVolumeByDefault() {
        val sup = ConditionSpec(1, "작업중", CondKind.SUPPRESS, Tier.CATEGORY, categoryId = 5)
        val h = ConditionSpec(2, "H", tier = Tier.CATEGORY, categoryId = 5, level = Level.H)
        assertEquals(Level.H, MonitorEngine(listOf(sup, h), zone).evaluate(msg(1, t0), Level.L, Hist(emptyList())).level)
        assertEquals(Level.L, MonitorEngine(listOf(sup.copy(allowH = false), h), zone).evaluate(msg(1, t0), Level.L, Hist(emptyList())).level)

        val vol = ConditionSpec(3, "많음", tier = Tier.CATEGORY, categoryId = 5, volume = VolumeRule(VolumeMode.COUNT, 5, 3), level = Level.M)
        val past = listOf(msg(1, t0 - min), msg(2, t0 - 2 * min))
        assertEquals(Level.M, MonitorEngine(listOf(sup, vol), zone).evaluate(msg(3, t0), Level.L, Hist(past)).level)
        assertEquals(Level.L, MonitorEngine(listOf(sup.copy(suppressVolume = true), vol), zone).evaluate(msg(3, t0), Level.L, Hist(past)).level)
        // ① 전체 발생량은 억제할 수 없다
        val all = MonitorPresets.burst(4).copy(volume = VolumeRule(VolumeMode.COUNT, 5, 3))
        val e = MonitorEngine(listOf(sup.copy(suppressVolume = true, allowH = false), all), zone).evaluate(msg(3, t0), Level.L, Hist(past))
        assertEquals(Level.H, e.level)
    }

    @Test
    fun mergesToHighestTierWithMaxLevel() {
        val tagM = ConditionSpec(3, "태그", tier = Tier.USER_TAG, tagIds = setOf(7), level = Level.M)
        val catH = ConditionSpec(2, "카테고리", tier = Tier.CATEGORY, categoryId = 5, level = Level.H)
        val e = MonitorEngine(listOf(tagM, catH), zone).evaluate(msg(1, t0, tags = setOf(7)), Level.L, Hist(emptyList()))
        assertEquals(Level.H, e.level)
        assertEquals(Tier.USER_TAG, e.tier)
        assertTrue(e.note().contains("② 사용자 태그 태그 → M"))
        assertTrue(e.note().contains("③ 카테고리+자동태그 카테고리 → H"))
    }

    @Test
    fun valueAndVolumeCombine() {
        val base = ConditionSpec(
            1, "c", tier = Tier.CATEGORY, categoryId = 5, useValue = true,
            valueRules = listOf(ValueRule("큐길이", ValueOp.GE, 100.0)),
            volume = VolumeRule(VolumeMode.COUNT, 10, 3), level = Level.H,
        )
        val past = listOf(msg(1, t0 - min, q = 1.0), msg(2, t0 - 2 * min, q = 1.0))
        fun lv(c: ConditionSpec, q: Double, p: List<MsgFacts>) = MonitorEngine(listOf(c), zone).evaluate(msg(9, t0, q = q), Level.L, Hist(p)).level
        assertEquals(Level.H, lv(base, 150.0, emptyList()))
        assertEquals(Level.H, lv(base, 1.0, past))
        assertEquals(Level.L, lv(base, 1.0, emptyList()))
        val and = base.copy(combine = Combine.AND)
        assertEquals(Level.L, lv(and, 150.0, emptyList()))
        assertEquals(Level.H, lv(and, 150.0, past))
        val all = base.copy(volume = null, valueMatch = Combine.AND, valueRules = base.valueRules + ValueRule("큐길이", ValueOp.LE, 120.0))
        assertEquals(Level.H, lv(all, 110.0, emptyList()))
        assertEquals(Level.L, lv(all, 150.0, emptyList()))
    }

    @Test
    fun continuousVolume() {
        val c = ConditionSpec(1, "계속", tier = Tier.CATEGORY, categoryId = 5, volume = VolumeRule(VolumeMode.CONTINUOUS, 30, 0), level = Level.M)
        val chain = (1..7L).map { msg(it, t0 - it * 5 * min) } // 35분 동안 5분 간격
        assertEquals(Level.M, MonitorEngine(listOf(c), zone).evaluate(msg(99, t0), Level.L, Hist(chain)).level)
        val gap = chain.filter { it.id != 3L && it.id != 4L } // 15분 구멍
        assertEquals(Level.L, MonitorEngine(listOf(c), zone).evaluate(msg(99, t0), Level.L, Hist(gap)).level)
    }

    @Test
    fun timeSpecs() {
        val night = TimeSpec(startMinute = 22 * 60, endMinute = 6 * 60)
        val at = { d: Int, h: Int -> LocalDateTime.of(2026, 12, d, h, 0).atZone(zone).toInstant().toEpochMilli() }
        assertTrue(night.active(at(2, 23), zone))
        assertTrue(night.active(at(3, 5), zone))
        assertFalse(night.active(at(2, 12), zone))
        // 금요일 밤 22~06: 토요일 새벽은 금요일로 친다
        val friNight = night.copy(days = 1 shl 4)
        assertTrue(friNight.active(at(4, 23), zone)) // 12/4 금
        assertTrue(friNight.active(at(5, 3), zone)) // 12/5 토 새벽
        assertFalse(friNight.active(at(5, 23), zone))
        val until = TimeSpec(until = at(3, 0))
        assertTrue(until.active(at(2, 23), zone))
        assertFalse(until.active(at(3, 1), zone))
        assertEquals("평일 09:00~18:00", TimeSpec(TimeSpec.WEEKDAYS, 540, 1080).describe())
        // 시간 밖이면 조건이 발동하지 않는다
        val c = ConditionSpec(1, "밤", tier = Tier.CATEGORY, categoryId = 5, time = night, level = Level.H)
        assertEquals(Level.L, MonitorEngine(listOf(c), zone).evaluate(msg(1, t0), Level.L, Hist(emptyList())).level)
    }

    @Test
    fun grouping() {
        val g = Grouper(30 * min, 60 * min)
        val e = Evaluation(Level.M, Tier.CATEGORY, emptyList(), emptyList(), emptyList(), emptyList(), "tpl:1|x", 100.0, false)
        val d1 = g.decide(e, t0, null)
        assertEquals(AlertState.NOTIFIED, d1.state)
        val d2 = g.decide(e.copy(value = 120.0), t0 + 5 * min, d1.incident)
        assertEquals(AlertState.GROUPED, d2.state)
        assertEquals(AlertState.NOTIFIED, g.decide(e.copy(value = 160.0), t0 + 10 * min, d2.incident).state)
        assertEquals(AlertState.NOTIFIED, g.decide(e.copy(level = Level.H), t0 + 10 * min, d2.incident).state)
        // 계속 묶이다가 60분 지나면 다시 알림
        var inc = d2.incident
        var st = AlertState.NONE
        for (k in 3..13) {
            val d = g.decide(e, t0 + k * 5 * min, inc)
            inc = d.incident
            st = d.state
            if (st == AlertState.NOTIFIED) break
        }
        assertEquals(AlertState.NOTIFIED, st)
        // 30분 넘게 조용하면 새 사건
        assertEquals("새 사건", g.decide(e, t0 + 40 * min, d1.incident).reason)
    }

    @Test
    fun simulatorCountsNotifications() {
        val engine = MonitorEngine(listOf(MonitorPresets.burst(1)), zone)
        val msgs = (0 until 12L).map { msg(it, t0 + it * 1000, cat = 5) } + msg(50, t0 + 3 * 3_600_000, cat = 5)
        val r = Simulator(engine).run(msgs) { Level.L }
        // 10번째 문자에서 알림 1번, 11·12번째는 묶음
        assertEquals(1, r.notified)
        assertEquals(2, r.grouped)
        assertEquals(1, r.notifiedByCondition[1L])
    }

    private fun tmsg(id: Long, at: Long, state: String?, target: String = "host1", cat: Long = 5) =
        MsgFacts(id, at, cat, 10, emptySet(), VarValues(emptyMap(), state?.let { mapOf("상태" to it) } ?: emptyMap(), target), target, "b")

    @Test
    fun dropLowMeanAndText() {
        val drop = ConditionSpec(1, "급감", useValue = true, categoryId = 5, valueRules = listOf(ValueRule("큐길이", ValueOp.PREV_DROP, number = 0.5)), level = Level.M)
        val e = MonitorEngine(listOf(drop), zone)
        val h = Hist(listOf(msg(1, t0 - 5 * min, q = 1000.0)))
        assertEquals(Level.M, e.evaluate(msg(2, t0, q = 400.0), Level.L, h).level)
        assertEquals(Level.L, e.evaluate(msg(2, t0, q = 600.0), Level.L, h).level)

        val stat = BaselineStat.of((1..100).map { it.toDouble() }) // p5 ≈ 5.95, 평균 50.5
        val stats = mapOf("5|큐길이|DEID2" to stat)
        val low = MonitorEngine(listOf(ConditionSpec(2, "저하", useValue = true, valueRules = listOf(ValueRule("큐길이", ValueOp.BASELINE_LOW, percentile = 5)))), zone)
        assertEquals(Level.H, low.evaluate(msg(3, t0, q = 3.0), Level.L, Hist(emptyList(), stats)).level)
        assertEquals(Level.L, low.evaluate(msg(3, t0, q = 30.0), Level.L, Hist(emptyList(), stats)).level)
        val mean = MonitorEngine(listOf(ConditionSpec(3, "평균", useValue = true, valueRules = listOf(ValueRule("큐길이", ValueOp.MEAN_RATIO, number = 1.5)))), zone)
        assertEquals(Level.H, mean.evaluate(msg(3, t0, q = 80.0), Level.L, Hist(emptyList(), stats)).level)
        assertEquals(Level.L, mean.evaluate(msg(3, t0, q = 70.0), Level.L, Hist(emptyList(), stats)).level)

        val textIn = MonitorEngine(listOf(ConditionSpec(4, "상태", useValue = true, valueRules = listOf(ValueRule("상태", ValueOp.TEXT_IN, text = "DOWN\nSTALE")))), zone)
        assertEquals(Level.H, textIn.evaluate(tmsg(1, t0, "down"), Level.L, Hist(emptyList())).level)
        assertEquals(Level.L, textIn.evaluate(tmsg(1, t0, "UP"), Level.L, Hist(emptyList())).level)
        val notIn = MonitorEngine(listOf(ConditionSpec(5, "새 값", useValue = true, valueRules = listOf(ValueRule("상태", ValueOp.TEXT_NOT_IN, text = "UP")))), zone)
        assertEquals(Level.H, notIn.evaluate(tmsg(1, t0, "HALF"), Level.L, Hist(emptyList())).level)
        assertEquals(Level.L, notIn.evaluate(tmsg(1, t0, "UP"), Level.L, Hist(emptyList())).level)
    }

    @Test
    fun repeatPerTarget() {
        val c = ConditionSpec(1, "반복", categoryId = 5, volume = VolumeRule(VolumeMode.COUNT, 10, 3, perTarget = true), level = Level.M)
        val e = MonitorEngine(listOf(c), zone)
        val mixed = Hist(listOf(tmsg(1, t0 - min, null, "host1"), tmsg(2, t0 - 2 * min, null, "host2")))
        assertEquals(Level.L, e.evaluate(tmsg(3, t0, null, "host1"), Level.L, mixed).level)
        val same = Hist(listOf(tmsg(1, t0 - min, null, "host1"), tmsg(2, t0 - 2 * min, null, "host1")))
        val r = e.evaluate(tmsg(3, t0, null, "host1"), Level.L, same)
        assertEquals(Level.M, r.level)
        // 대상별 반복은 대상마다 따로 묶는다
        assertEquals("tpl:10|host1", r.incidentKey)
    }

    @Test
    fun blackoutMutesCategoriesInWindow() {
        val night = BlackoutSpec(1, "새벽", TimeSpec(startMinute = 0, endMinute = 6 * 60), categoryIds = setOf(5))
        val work = BlackoutSpec(2, "작업", TimeSpec(until = t0 + 100 * min), muteH = true)
        val atNight = LocalDateTime.of(2026, 12, 2, 3, 0).atZone(zone).toInstant().toEpochMilli()
        val e = MonitorEngine(emptyList(), zone, blackouts = listOf(night))
        val muted = e.evaluate(msg(1, atNight), Level.M, Hist(emptyList()))
        assertEquals(Level.L, muted.level)
        assertTrue(muted.isSuppressed)
        assertTrue(muted.note(), muted.note().contains("블랙아웃 새벽"))
        // 다른 카테고리, H, 낮 시간은 그대로
        assertEquals(Level.M, e.evaluate(msg(1, atNight, cat = 6), Level.M, Hist(emptyList())).level)
        assertEquals(Level.H, e.evaluate(msg(1, atNight), Level.H, Hist(emptyList())).level)
        assertEquals(Level.M, e.evaluate(msg(1, t0), Level.M, Hist(emptyList())).level)
        // 작업: 모든 카테고리 + 미분류(H)까지, 100분 뒤엔 끝
        val w = MonitorEngine(listOf(MonitorPresets.burst(9)), zone, blackouts = listOf(work))
        assertEquals(Level.L, w.evaluate(msg(1, t0 + 10 * min, cat = 1), Level.L, Hist(emptyList())).level)
        assertEquals(Level.H, w.evaluate(msg(1, t0 + 101 * min, cat = 1), Level.L, Hist(emptyList())).level)
    }

    @Test
    fun varStats() {
        val samples = (1..50).map { VarStats.Sample(it * 1000L, if (it % 2 == 0) "a" else "b", it.toDouble(), null) }
        val s = VarStats.numbers(samples)!!
        assertEquals(50.0, s.last!!, 0.0)
        assertEquals(49.0, s.previous!!, 0.0)
        assertEquals(25.5, s.stat.mean!!, 1e-9)
        assertEquals(2, s.byTarget.size)
        val t = VarStats.texts(listOf("UP", "UP", "DOWN").map { VarStats.Sample(0, "x", null, it) })
        assertEquals(listOf("UP" to 2, "DOWN" to 1), t.counts)
    }
}
