package kr.opsalert.ui.dashboard

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kr.opsalert.classifier.AlertState
import kr.opsalert.classifier.Level
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.DashRow
import kr.opsalert.data.db.TagCount
import kr.opsalert.ui.theme.levelColor
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

enum class Period(val label: String) { TODAY("오늘"), DAY("24시간"), WEEK("7일"), MONTH("28일") }

private const val HOUR = 3_600_000L
private const val DAY = 24 * HOUR

data class CatStat(val id: Long, val name: String, val color: Long, val total: Int, val notified: Int, val h: Int, val m: Int)

data class Dash(
    val period: Period,
    val total: Int,
    val notified: Int,
    val h: Int,
    val m: Int,
    val suppressed: Int,
    val unclassified: Int,
    val prevTotal: Int,
    val prevNotified: Int,
    val byCategory: List<CatStat>,
    /** [시][카테고리 순서] 건수. 카테고리 순서 = stackIds (+ 나머지 1칸) */
    val hourly: List<IntArray>,
    val stackIds: List<Long>,
    /** 28일 평균 시간대 비중 (0~1) */
    val usualShare: DoubleArray,
    /** [요일 0=월][시] 건수 (선택 기간) */
    val heat: List<IntArray>,
    val tags: List<TagCount>,
)

/** 행 목록으로 현황 계산 (순수 함수: 테스트하기 쉽게) */
object DashCalc {
    fun range(p: Period, now: Long, zone: ZoneId): Pair<Long, Long> = when (p) {
        Period.TODAY -> {
            val start = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).atStartOfDay(zone).toInstant().toEpochMilli()
            start to now
        }
        Period.DAY -> now - DAY to now
        Period.WEEK -> now - 7 * DAY to now
        Period.MONTH -> now - 28 * DAY to now
    }

    fun compute(
        p: Period,
        rows: List<DashRow>,
        categories: List<CategoryEntity>,
        tags: List<TagCount>,
        now: Long,
        zone: ZoneId,
    ): Dash {
        val (from, to) = range(p, now, zone)
        val span = to - from
        val cur = rows.filter { it.receivedAt in from..to }
        val prev = rows.filter { it.receivedAt in (from - span) until from }
        val catById = categories.associateBy { it.id }
        val byCat = cur.groupBy { it.categoryId }.map { (id, l) ->
            val c = catById[id]
            CatStat(
                id, c?.name ?: "?", c?.color ?: 0xFF9E9E9E, l.size,
                l.count { it.alertState == AlertState.NOTIFIED },
                l.count { it.level == Level.H }, l.count { it.level == Level.M },
            )
        }.sortedByDescending { it.total }
        val stackIds = byCat.take(5).map { it.id }
        val slot = stackIds.withIndex().associate { it.value to it.index }
        val hourly = List(24) { IntArray(stackIds.size + 1) }
        val heat = List(7) { IntArray(24) }
        for (r in cur) {
            val t = Instant.ofEpochMilli(r.receivedAt).atZone(zone)
            hourly[t.hour][slot[r.categoryId] ?: stackIds.size]++
            heat[t.dayOfWeek.value - 1][t.hour]++
        }
        val usualRows = rows.filter { it.receivedAt >= now - 28 * DAY }
        val usual = DoubleArray(24)
        usualRows.forEach { usual[Instant.ofEpochMilli(it.receivedAt).atZone(zone).hour] += 1.0 }
        val usualTotal = usual.sum().takeIf { it > 0 } ?: 1.0
        for (i in 0 until 24) usual[i] /= usualTotal
        return Dash(
            p, cur.size,
            cur.count { it.alertState == AlertState.NOTIFIED },
            cur.count { it.level == Level.H && it.alertState == AlertState.NOTIFIED },
            cur.count { it.level == Level.M && it.alertState == AlertState.NOTIFIED },
            cur.count { it.alertState == AlertState.SUPPRESSED },
            cur.count { it.categoryId == CategoryEntity.UNCLASSIFIED_ID },
            prev.size, prev.count { it.alertState == AlertState.NOTIFIED },
            byCat, hourly, stackIds, usual, heat, tags,
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DashboardViewModel @Inject constructor(private val db: AppDatabase) : ViewModel() {
    private val zone = ZoneId.systemDefault()
    val period = MutableStateFlow(Period.TODAY)
    private val categories = db.categoryDao().observeAll()

    val dash = period.flatMapLatest { p ->
        val now = System.currentTimeMillis()
        val (from, to) = DashCalc.range(p, now, zone)
        // 비교용 이전 기간과 28일 평균을 위해 더 앞에서부터 읽는다
        val since = minOf(from - (to - from), now - 28 * DAY)
        combine(
            db.dashboardDao().observeRows(since),
            categories,
            db.dashboardDao().observeTagCounts(from, 12),
        ) { rows, cats, tags -> DashCalc.compute(p, rows, cats, tags, System.currentTimeMillis(), zone) }
            .flowOn(kotlinx.coroutines.Dispatchers.Default)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val tagDetail = MutableStateFlow<Pair<TagCount, List<Pair<String, Int>>>?>(null)

    fun openTag(t: TagCount) = viewModelScope.launch {
        val from = DashCalc.range(period.value, System.currentTimeMillis(), zone).first
        val names = db.categoryDao().all().associate { it.id to it.name }
        tagDetail.value = t to db.dashboardDao().tagByCategory(t.tagId, from).map { (names[it.categoryId] ?: "?") to it.count }
    }
}

private val OTHER = Color(0xFF9E9E9E)

/** 현황판: 요약, 카테고리별, 태그별, 24시간 비중, 요일×시간 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(onOpenCategory: (Long) -> Unit, viewModel: DashboardViewModel = hiltViewModel()) {
    val p by viewModel.period.collectAsStateWithLifecycle()
    val d by viewModel.dash.collectAsStateWithLifecycle()
    val tagDetail by viewModel.tagDetail.collectAsStateWithLifecycle()
    var usual by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Period.entries.forEach { FilterChip(selected = p == it, onClick = { viewModel.period.value = it }, label = { Text(it.label) }) }
        }
        val dash = d ?: return@Column Text("불러오는 중…")
        if (dash.total == 0) {
            Text("이 기간에 받은 문자가 없습니다.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        // ① 요약
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatCard("받은 문자", dash.total, dash.prevTotal, Modifier.weight(1f))
            StatCard("알림", dash.notified, dash.prevNotified, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallStat("H 알림", dash.h, levelColor(Level.H), Modifier.weight(1f))
            SmallStat("M 알림", dash.m, levelColor(Level.M), Modifier.weight(1f))
            SmallStat("억제", dash.suppressed, MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
            SmallStat("미분류", dash.unclassified, OTHER, Modifier.weight(1f))
        }

        // ② 카테고리별
        Title("카테고리별")
        val maxCat = dash.byCategory.maxOfOrNull { it.total } ?: 1
        dash.byCategory.forEach { c ->
            Column(Modifier.fillMaxWidth().clickable { onOpenCategory(c.id) }.padding(vertical = 2.dp)) {
                Row {
                    Text(c.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text("${c.total}건 · 알림 ${c.notified}", style = MaterialTheme.typography.bodySmall)
                }
                Bar(c.total.toFloat() / maxCat, c.h.toFloat() / c.total.coerceAtLeast(1), c.m.toFloat() / c.total.coerceAtLeast(1), Color(c.color))
            }
        }

        // ③ 태그별
        Title("태그별 (상위)")
        if (dash.tags.isEmpty()) Text("붙은 태그가 없습니다.", style = MaterialTheme.typography.bodySmall)
        val maxTag = dash.tags.maxOfOrNull { it.count } ?: 1
        dash.tags.forEach { t ->
            Column(Modifier.fillMaxWidth().clickable { viewModel.openTag(t) }.padding(vertical = 2.dp)) {
                Row {
                    Text("${kr.opsalert.classifier.TagKey(t.kind, t.name).display}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text("${t.count}건", style = MaterialTheme.typography.bodySmall)
                }
                Bar(t.count.toFloat() / maxTag, 0f, 0f, MaterialTheme.colorScheme.secondary)
            }
        }

        // ④ 24시간 비중
        Row(verticalAlignment = Alignment.CenterVertically) {
            Title("시간대별 비중 (0~23시)", Modifier.weight(1f))
            FilterChip(selected = usual, onClick = { usual = !usual }, label = { Text("평소 대비") })
        }
        HourChart(dash, usual)
        Legend(dash)
        BusiestHours(dash)

        // ⑤ 요일 × 시간
        Title("요일 × 시간")
        Heatmap(dash.heat)
        Spacer(Modifier.height(24.dp))
    }

    tagDetail?.let { (t, list) ->
        AlertDialog(
            onDismissRequest = { viewModel.tagDetail.value = null },
            title = { Text(kr.opsalert.classifier.TagKey(t.kind, t.name).display) },
            text = {
                Column {
                    list.forEach { (n, c) -> Text("$n  ${c}건", style = MaterialTheme.typography.bodyMedium) }
                }
            },
            confirmButton = { TextButton(onClick = { viewModel.tagDetail.value = null }) { Text("닫기") } },
        )
    }
}

@Composable
private fun Title(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.titleMedium)

@Composable
private fun StatCard(label: String, value: Int, prev: Int, modifier: Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text("$value", style = MaterialTheme.typography.headlineMedium)
            val diff = if (prev == 0) null else (value - prev) * 100 / prev
            Text(
                when {
                    diff == null -> "이전 기간 없음"
                    diff >= 0 -> "이전 기간 대비 ▲$diff%"
                    else -> "이전 기간 대비 ▼${-diff}%"
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun SmallStat(label: String, value: Int, color: Color, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("$value", style = MaterialTheme.typography.titleLarge, color = color)
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

/** 가로 막대: 전체 길이 = 비율, 왼쪽부터 H·M 비중을 색으로 */
@Composable
private fun Bar(ratio: Float, hShare: Float, mShare: Float, color: Color) {
    val h = levelColor(Level.H)
    val m = levelColor(Level.M)
    Canvas(Modifier.fillMaxWidth().height(10.dp)) {
        val w = size.width * ratio.coerceIn(0.02f, 1f)
        drawRect(color.copy(alpha = 0.55f), size = Size(w, size.height))
        drawRect(h, size = Size(w * hShare, size.height))
        drawRect(m, topLeft = Offset(w * hShare, 0f), size = Size(w * mShare, size.height))
    }
}

@Composable
private fun HourChart(d: Dash, showUsual: Boolean) {
    val colors = d.stackIds.map { id -> d.byCategory.first { it.id == id }.color.let(::Color) } + OTHER
    val total = d.total.coerceAtLeast(1)
    val shares = d.hourly.map { it.sum().toFloat() / total }
    val maxShare = (shares + d.usualShare.map { it.toFloat() }).maxOrNull()?.takeIf { it > 0 } ?: 1f
    val usualColor = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.fillMaxWidth().height(140.dp)) {
        val bw = size.width / 24f
        for (hour in 0 until 24) {
            var y = size.height
            val counts = d.hourly[hour]
            counts.forEachIndexed { i, c ->
                val hgt = c.toFloat() / total / maxShare * size.height
                drawRect(colors[i], topLeft = Offset(hour * bw + 1, y - hgt), size = Size(bw - 2, hgt))
                y -= hgt
            }
            if (showUsual) {
                val uy = size.height - d.usualShare[hour].toFloat() / maxShare * size.height
                drawLine(usualColor, Offset(hour * bw, uy), Offset((hour + 1) * bw, uy), strokeWidth = 2.dp.toPx())
            }
        }
    }
    Row(Modifier.fillMaxWidth()) {
        listOf(0, 6, 12, 18, 23).forEach { h ->
            Text("${h}시", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
        }
    }
    if (showUsual) Text("가로선 = 지난 28일 평균 비중. 막대가 선보다 높으면 평소보다 몰린 시간입니다.", style = MaterialTheme.typography.bodySmall)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Legend(d: Dash) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        d.stackIds.forEach { id ->
            val c = d.byCategory.first { it.id == id }
            LegendItem(Color(c.color), c.name)
        }
        if (d.byCategory.size > d.stackIds.size) LegendItem(OTHER, "그 밖")
    }
}

@Composable
private fun LegendItem(color: Color, name: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(color, RoundedCornerShape(2.dp)))
        Text(" $name", style = MaterialTheme.typography.labelSmall)
    }
}

/** 많이 몰린 시간대 요약 (블랙아웃 시간을 정할 때 참고) */
@Composable
private fun BusiestHours(d: Dash) {
    if (d.total == 0) return
    val sums = d.hourly.map { it.sum() }
    val night = (0 until 6).sumOf { sums[it] }
    val top = sums.withIndex().sortedByDescending { it.value }.take(3).filter { it.value > 0 }
    val nightTop = (0 until 6).flatMap { h -> d.hourly[h].withIndex().map { it.index to it.value } }
        .groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }.maxByOrNull { it.value }
    val nightName = nightTop?.takeIf { it.value > 0 }?.key?.let { i -> d.stackIds.getOrNull(i)?.let { id -> d.byCategory.first { it.id == id }.name } ?: "그 밖" }
    Text(
        "가장 많은 시간: " + top.joinToString(", ") { "${it.index}시 ${it.value * 100 / d.total}%" } +
            "\n00~06시 비중 ${night * 100 / d.total}%" + (nightName?.let { ", 대부분 $it" } ?: ""),
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun Heatmap(heat: List<IntArray>) {
    val max = heat.maxOf { it.max() }.coerceAtLeast(1)
    val base = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.surfaceVariant
    Row {
        Column(Modifier.width(20.dp)) {
            kr.opsalert.classifier.TimeSpec.DAY_NAMES.forEach {
                Box(Modifier.height(18.dp), contentAlignment = Alignment.CenterStart) { Text(it, style = MaterialTheme.typography.labelSmall) }
            }
        }
        Canvas(Modifier.weight(1f).height(18.dp * 7)) {
            val cw = size.width / 24f
            val ch = size.height / 7f
            heat.forEachIndexed { d, row ->
                row.forEachIndexed { h, v ->
                    val c = if (v == 0) empty else base.copy(alpha = 0.15f + 0.85f * v / max)
                    drawRect(c, topLeft = Offset(h * cw + 1, d * ch + 1), size = Size(cw - 2, ch - 2))
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp)) {
        listOf(0, 6, 12, 18, 23).forEach { h -> Text("${h}시", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall) }
    }
}

