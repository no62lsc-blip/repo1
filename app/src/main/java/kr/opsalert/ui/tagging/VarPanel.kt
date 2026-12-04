package kr.opsalert.ui.tagging

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kr.opsalert.classifier.BaselineStat
import kr.opsalert.classifier.Masker
import kr.opsalert.classifier.TokenPattern
import kr.opsalert.classifier.ValueOp
import kr.opsalert.classifier.VarStats
import kr.opsalert.classifier.VarValues
import kr.opsalert.classifier.VolumeMode
import kr.opsalert.classifier.VolumeRule
import kr.opsalert.classify.VarCondition
import kr.opsalert.classify.VarSummary
import kr.opsalert.ui.common.LevelSelector

private fun f(v: Double?): String = v?.let { VarValues.fmt(VarStats.round(it)) } ?: "-"

/**
 * 단어 조각 고르기. 바뀌는 조각의 처음과 끝을 차례로 누른다.
 * base = 원래 단어 (예: saab03LongTran), current = 지금 패턴 토큰.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SegmentDialog(
    base: String,
    current: String,
    original: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val segs = remember(base) { TokenPattern.segments(base) }
    var from by remember { mutableStateOf<Int?>(null) }
    var to by remember { mutableStateOf<Int?>(null) }
    val lo = listOfNotNull(from, to).minOrNull()
    val hi = listOfNotNull(from, to).maxOrNull()
    val result = if (lo != null && hi != null) TokenPattern.wildcardRange(base, lo, hi) else current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("바뀌는 조각 고르기") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "문자마다 바뀌는 조각의 처음과 끝을 누르세요. 한 조각만 바뀌면 그 조각을 두 번 누르면 됩니다.",
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    segs.forEachIndexed { i, seg ->
                        val inRange = lo != null && hi != null && i in lo..hi
                        FilterChip(
                            selected = inRange || i == from,
                            onClick = {
                                when {
                                    from == null || to != null -> { from = i; to = null }
                                    else -> to = i
                                }
                            },
                            label = { Text(seg, fontFamily = FontFamily.Monospace) },
                        )
                    }
                }
                Text("결과", style = MaterialTheme.typography.labelMedium)
                Text(result, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                if (from != null && to == null) Text("끝 조각을 누르세요 (같은 조각을 다시 누르면 한 조각).", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(if (from != null && to == null) TokenPattern.wildcardRange(base, from!!, from!!) else result) }) { Text("적용") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onPick(Masker.WILDCARD) }) { Text("단어 전체") }
                TextButton(onClick = { onPick(original) }) { Text("되돌리기") }
            }
        },
    )
}

/** 최근 값 미니 그래프 */
@Composable
fun Sparkline(values: List<Double>, modifier: Modifier = Modifier) {
    if (values.size < 2) return
    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier.fillMaxWidth().height(36.dp)) {
        val min = values.min()
        val max = values.max()
        val span = (max - min).takeIf { it > 0 } ?: 1.0
        val dx = size.width / (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, v ->
            val p = Offset(i * dx, (size.height - ((v - min) / span * size.height)).toFloat())
            if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
        }
        drawPath(path, color, style = Stroke(width = 2.dp.toPx()))
    }
}

/** 숫자 변수 요약: 최근·직전·평균·평소범위·최대 + 대상별 */
@Composable
fun NumberStatsView(s: VarStats.NumberSummary, showTargets: Boolean) {
    val st = s.stat
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
        Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("최근 ${f(s.last)} · 직전 ${f(s.previous)} · 평균 ${f(st.mean)}", style = MaterialTheme.typography.bodySmall)
            Text(
                "평소범위(p5~p95) ${f(st.p5)} ~ ${f(st.p95)} · 최소 ${f(st.min)} · 최대 ${f(st.max)} · 표본 ${st.count}건" +
                    if (st.count < BaselineStat.MIN_SAMPLES) " (학습 중)" else "",
                style = MaterialTheme.typography.bodySmall,
            )
            Sparkline(s.trend)
            if (showTargets && s.byTarget.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 2.dp))
                Text("대상별", style = MaterialTheme.typography.labelSmall)
                s.byTarget.forEach { (t, b) ->
                    Text(
                        "$t  평균 ${f(b.mean)} · p95 ${f(b.p95)} · 최근 ${f(s.lastByTarget[t])} (${b.count}건)",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

/**
 * 변수 하나의 관제 설정. 숫자: 추천 임계치(한 번 누름)·직접 입력, 글자: 학습된 값 고르기·직접 입력,
 * 공통: 같은 대상 반복, 등급, 미리보기.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VarConditionEditor(
    name: String,
    isNumber: Boolean,
    summary: VarSummary?,
    condition: VarCondition?,
    preview: String?,
    onChange: (VarCondition) -> Unit,
) {
    val c = condition ?: VarCondition(null)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("관제 설정", style = MaterialTheme.typography.labelLarge)
        if (isNumber) {
            val quick = VarStats.quickNumber(name, summary?.number)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(selected = c.op == null, onClick = { onChange(c.copy(op = null)) }, label = { Text("값 조건 없음") })
                quick.forEach { q ->
                    val r = q.rule
                    FilterChip(
                        selected = c.op == r.op && (r.op in setOf(ValueOp.BASELINE, ValueOp.BASELINE_LOW) && c.percentile == r.percentile || c.number == r.number),
                        onClick = { onChange(c.copy(op = r.op, number = r.number, percentile = r.percentile)) },
                        label = { Text(q.label) },
                    )
                }
                FilterChip(selected = c.op == ValueOp.GE, onClick = { onChange(c.copy(op = ValueOp.GE, number = c.number ?: summary?.number?.stat?.p95?.let(VarStats::round))) }, label = { Text("≥ 직접") })
                FilterChip(selected = c.op == ValueOp.LE, onClick = { onChange(c.copy(op = ValueOp.LE, number = c.number ?: summary?.number?.stat?.p5?.let(VarStats::round))) }, label = { Text("≤ 직접") })
            }
            when (c.op) {
                null -> Unit
                ValueOp.BASELINE, ValueOp.BASELINE_LOW -> Text(
                    (if (c.op == ValueOp.BASELINE) "대상마다 평소 p${c.percentile} 를 넘으면" else "대상마다 평소 p${c.percentile} 밑으로 떨어지면") +
                        ". 학습 중(20건 미만)엔 ${f(c.number)} 기준.",
                    style = MaterialTheme.typography.bodySmall,
                )
                else -> {
                    var text by remember(name, c.op) { mutableStateOf(c.number?.let { VarValues.fmt(it) }.orEmpty()) }
                    OutlinedTextField(
                        text,
                        { v ->
                            text = v
                            onChange(c.copy(number = v.replace(",", "").toDoubleOrNull()))
                        },
                        label = {
                            Text(
                                when (c.op) {
                                    ValueOp.PREV_RATIO -> "배 이상 (15분 안 직전 값 대비)"
                                    ValueOp.PREV_DROP -> "배 이하로 떨어지면 (0.5 = 절반)"
                                    ValueOp.MEAN_RATIO -> "평균의 몇 배 이상"
                                    ValueOp.LE -> "이 값 이하이면"
                                    else -> "이 값 이상이면"
                                },
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                }
            }
        } else {
            TextValuePicker(summary?.text, c, onChange)
        }

        // 반복 발생
        val rep = c.repeat
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = rep != null,
                onCheckedChange = { on -> onChange(c.copy(repeat = if (on) VolumeRule(VolumeMode.COUNT, 30, 3, perTarget = true) else null)) },
            )
            Text("반복 발생 (같은 대상)", style = MaterialTheme.typography.bodyMedium)
        }
        if (rep != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Stepper("${rep.minutes}분 안에", { onChange(c.copy(repeat = rep.copy(minutes = (rep.minutes - 5).coerceAtLeast(5)))) }) {
                    onChange(c.copy(repeat = rep.copy(minutes = (rep.minutes + 5).coerceAtMost(1440))))
                }
                Stepper("${rep.count}회 이상", { onChange(c.copy(repeat = rep.copy(count = (rep.count - 1).coerceAtLeast(2)))) }) {
                    onChange(c.copy(repeat = rep.copy(count = rep.count + 1)))
                }
            }
        }
        if (c.active) {
            LevelSelector(c.level) { onChange(c.copy(level = it)) }
            if (c.op != null && c.repeat != null) Text("값 조건 또는 반복 중 하나라도 맞으면 알립니다.", style = MaterialTheme.typography.bodySmall)
            preview?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun Stepper(label: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onMinus) { Text("−") }
        Text(label, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onPlus) { Text("+") }
    }
}

/** 글자 변수: 지금까지 나온 값을 건수와 함께 보여 주고 고르게 한다 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TextValuePicker(t: VarStats.TextSummary?, c: VarCondition, onChange: (VarCondition) -> Unit) {
    val chosen = c.text.orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    fun withValues(op: ValueOp?, values: Set<String>) =
        onChange(c.copy(op = if (values.isEmpty()) null else op, text = values.joinToString("\n").ifEmpty { null }))
    val mode = c.op.takeIf { it == ValueOp.TEXT_IN || it == ValueOp.TEXT_NOT_IN } ?: ValueOp.TEXT_IN
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        FilterChip(selected = c.op == null, onClick = { onChange(c.copy(op = null, text = null)) }, label = { Text("값 조건 없음") })
        FilterChip(selected = c.op == ValueOp.TEXT_IN, onClick = { withValues(ValueOp.TEXT_IN, chosen) }, label = { Text("고른 값이면 알림") })
        FilterChip(
            selected = c.op == ValueOp.TEXT_NOT_IN,
            onClick = { withValues(ValueOp.TEXT_NOT_IN, chosen.ifEmpty { t?.counts?.take(1)?.map { it.first }?.toSet().orEmpty() }) },
            label = { Text("고른 값 말고는 알림 (처음 보는 값)") },
        )
    }
    if (t == null || t.counts.isEmpty()) {
        Text("아직 모인 값이 없습니다. 아래에 직접 넣어 주세요.", style = MaterialTheme.typography.bodySmall)
    } else {
        Text(
            if (mode == ValueOp.TEXT_IN) "알릴 값을 고르세요 (지난 문자 ${t.total}건에서 학습)" else "정상 값을 고르세요 (나머지는 알림)",
            style = MaterialTheme.typography.bodySmall,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            t.counts.take(20).forEach { (v, n) ->
                FilterChip(
                    selected = v in chosen,
                    onClick = { withValues(mode, if (v in chosen) chosen - v else chosen + v) },
                    label = { Text("$v · ${n}회") },
                )
            }
        }
    }
    var input by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(input, { input = it }, Modifier.weight(1f), label = { Text("값 직접 넣기 (예: DOWN)") }, singleLine = true)
        OutlinedButton(onClick = {
            val v = input.trim()
            if (v.isNotEmpty()) withValues(mode, chosen + v)
            input = ""
        }) { Text("추가") }
    }
    val extra = chosen - t?.counts?.map { it.first }.orEmpty().toSet()
    if (extra.isNotEmpty()) Text("직접 넣은 값: ${extra.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
}
