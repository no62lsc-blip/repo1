package kr.opsalert.ui.blackout

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kr.opsalert.classifier.TimeSpec
import kr.opsalert.classify.BlackoutService
import kr.opsalert.classify.ConditionMapper
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.BlackoutEntity
import kr.opsalert.data.db.CategoryEntity
import java.time.ZoneId
import javax.inject.Inject

@HiltViewModel
class BlackoutViewModel @Inject constructor(
    db: AppDatabase,
    private val service: BlackoutService,
) : ViewModel() {
    val items = service.observeAll.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val categories = db.categoryDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun startNow(name: String, minutes: Int, categoryIds: Set<Long>, muteH: Boolean) =
        viewModelScope.launch { service.startNow(name, minutes, categoryIds, muteH) }

    fun stop(b: BlackoutEntity) = viewModelScope.launch { service.stop(b) }
    fun setEnabled(id: Long, on: Boolean) = viewModelScope.launch { service.setEnabled(id, on) }
    fun save(b: BlackoutEntity) = viewModelScope.launch { service.save(b) }
    fun delete(id: Long) = viewModelScope.launch { service.delete(id) }
}

/** 지금 켜져 있는지 */
fun BlackoutEntity.activeAt(now: Long): Boolean =
    enabled && TimeSpec(days, startMinute, endMinute, until).active(now, ZoneId.systemDefault())

fun BlackoutEntity.isOneShot(): Boolean = startMinute == null && until != null

fun BlackoutEntity.targetText(categories: List<CategoryEntity>): String {
    val ids = ConditionMapper.parseIds(categoryIds)
    val names = if (ids.isEmpty()) "모든 카테고리" else categories.filter { it.id in ids }.joinToString(", ") { it.name }.ifEmpty { "(지운 카테고리)" }
    return names + if (muteH) " · H 포함" else " · H는 울림"
}

fun remainText(until: Long, now: Long): String {
    val m = ((until - now) / 60_000).coerceAtLeast(0)
    return if (m >= 60) "${m / 60}시간 ${m % 60}분 남음" else "${m}분 남음"
}

/**
 * 블랙아웃(알림 끄기) 일정.
 * - 지금 바로 끄기: "지금부터 N분", 대상 카테고리 (작업 시간)
 * - 반복 일정: 요일·시간대, 대상 카테고리 (새벽)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BlackoutScreen(viewModel: BlackoutViewModel = hiltViewModel()) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now = System.currentTimeMillis()
        }
    }
    var editing by remember { mutableStateOf<BlackoutEntity?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "블랙아웃 시간에 들어온 대상 카테고리 문자는 울리지 않고 '억제'로 기록됩니다. 전체 대량 발생 같은 ① 조건도 끕니다. " +
                "H까지 끌지는 일정마다 정합니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        QuickStart(categories) { name, minutes, ids, muteH -> viewModel.startNow(name, minutes, ids, muteH) }

        val active = items.filter { it.activeAt(now) }
        if (active.isNotEmpty()) {
            Text("지금 켜짐", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
            active.forEach { b ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(b.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                (if (b.isOneShot()) remainText(b.until!!, now) else TimeSpec(b.days, b.startMinute, b.endMinute).describe()) +
                                    " · " + b.targetText(categories),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        TextButton(onClick = { viewModel.stop(b) }) { Text(if (b.isOneShot()) "지금 끝내기" else "끄기") }
                    }
                }
            }
        }

        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("반복 일정", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = {
                editing = BlackoutEntity(name = "새벽", startMinute = 0, endMinute = 6 * 60)
            }) { Text("일정 추가") }
        }
        val schedules = items.filter { !it.isOneShot() }
        if (schedules.isEmpty()) {
            Text("예: 새벽 00:00~06:00 에는 테이블스페이스·큐적체만 끄기", style = MaterialTheme.typography.bodySmall)
        }
        schedules.forEach { b ->
            ListItem(
                modifier = Modifier.clickable { editing = b },
                headlineContent = { Text(b.name) },
                supportingContent = {
                    Text(TimeSpec(b.days, b.startMinute, b.endMinute).describe() + " · " + b.targetText(categories), style = MaterialTheme.typography.bodySmall)
                },
                trailingContent = { Switch(checked = b.enabled, onCheckedChange = { viewModel.setEnabled(b.id, it) }) },
            )
        }
        val past = items.filter { it.isOneShot() && !it.activeAt(now) }
        if (past.isNotEmpty()) {
            Text("끝난 일회성 (하루 뒤 자동 정리)", style = MaterialTheme.typography.labelLarge)
            past.forEach { b ->
                ListItem(
                    headlineContent = { Text(b.name) },
                    supportingContent = { Text(b.targetText(categories), style = MaterialTheme.typography.bodySmall) },
                    trailingContent = { TextButton(onClick = { viewModel.delete(b.id) }) { Text("지우기") } },
                )
            }
        }
        Box(Modifier.padding(24.dp))
    }

    editing?.let { b ->
        ScheduleDialog(
            initial = b,
            categories = categories,
            onDismiss = { editing = null },
            onSave = { viewModel.save(it); editing = null },
            onDelete = if (b.id != 0L) ({ viewModel.delete(b.id); editing = null }) else null,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickStart(categories: List<CategoryEntity>, onStart: (String, Int, Set<Long>, Boolean) -> Unit) {
    var minutes by remember { mutableStateOf("100") }
    var ids by remember { mutableStateOf(emptySet<Long>()) }
    var muteH by remember { mutableStateOf(true) }
    OutlinedCard {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("지금부터 끄기 (작업)", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(30, 60, 100, 120, 180).forEach { m ->
                    FilterChip(selected = minutes == m.toString(), onClick = { minutes = m.toString() }, label = { Text("${m}분") })
                }
            }
            OutlinedTextField(
                minutes, { minutes = it.filter(Char::isDigit) }, label = { Text("분") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            CategoryPicker(categories, ids) { ids = it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = muteH, onCheckedChange = { muteH = it })
                Text("H도 끄기")
            }
            val m = minutes.toIntOrNull()?.takeIf { it in 1..24 * 60 }
            Button(onClick = { onStart("작업 ${m}분", m!!, ids, muteH) }, enabled = m != null) {
                Text(if (m != null) "지금부터 ${m}분 끄기" else "분을 넣어 주세요 (1~1440)")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryPicker(categories: List<CategoryEntity>, ids: Set<Long>, onChange: (Set<Long>) -> Unit) {
    Text("대상 카테고리", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        FilterChip(selected = ids.isEmpty(), onClick = { onChange(emptySet()) }, label = { Text("모든 카테고리") })
        categories.forEach { c ->
            FilterChip(
                selected = c.id in ids,
                onClick = { onChange(if (c.id in ids) ids - c.id else ids + c.id) },
                label = { Text(c.name) },
            )
        }
    }
}

@Composable
private fun OutlinedCard(content: @Composable () -> Unit) =
    androidx.compose.material3.OutlinedCard(Modifier.fillMaxWidth()) { content() }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleDialog(
    initial: BlackoutEntity,
    categories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onSave: (BlackoutEntity) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember { mutableStateOf(initial.name) }
    var days by remember { mutableStateOf(initial.days) }
    var start by remember { mutableStateOf(initial.startMinute?.let { TimeSpec.hm(it) } ?: "00:00") }
    var end by remember { mutableStateOf(initial.endMinute?.let { TimeSpec.hm(it) } ?: "06:00") }
    var ids by remember { mutableStateOf(ConditionMapper.parseIds(initial.categoryIds)) }
    var muteH by remember { mutableStateOf(initial.muteH) }
    val s = parseHm(start)
    val e = parseHm(end)
    val error = when {
        name.isBlank() -> "이름을 넣어 주세요."
        s == null || e == null -> "시간은 00:00 처럼 적어 주세요."
        s == e -> "시작과 끝이 같습니다."
        days == 0 -> "요일을 하나 이상 골라 주세요."
        else -> null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.id == 0L) "블랙아웃 일정 추가" else "블랙아웃 일정") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("이름 (예: 새벽)") }, singleLine = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected = days == TimeSpec.ALL_DAYS, onClick = { days = TimeSpec.ALL_DAYS }, label = { Text("매일") })
                    FilterChip(selected = days == TimeSpec.WEEKDAYS, onClick = { days = TimeSpec.WEEKDAYS }, label = { Text("평일") })
                    FilterChip(selected = days == TimeSpec.WEEKEND, onClick = { days = TimeSpec.WEEKEND }, label = { Text("주말") })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TimeSpec.DAY_NAMES.forEachIndexed { i, d ->
                        val bit = 1 shl i
                        FilterChip(selected = days and bit != 0, onClick = { days = days xor bit }, label = { Text(d) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(start, { start = it }, Modifier.weight(1f), label = { Text("시작") }, singleLine = true)
                    OutlinedTextField(end, { end = it }, Modifier.weight(1f), label = { Text("끝") }, singleLine = true)
                }
                Text("자정을 넘겨도 됩니다 (22:00~06:00).", style = MaterialTheme.typography.bodySmall)
                CategoryPicker(categories, ids) { ids = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = muteH, onCheckedChange = { muteH = it })
                    Text("H도 끄기")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = error == null, onClick = {
                onSave(
                    initial.copy(
                        name = name.trim(), days = days, startMinute = s, endMinute = e, until = null,
                        categoryIds = ids.joinToString(","), muteH = muteH,
                    ),
                )
            }) { Text("저장") }
        },
        dismissButton = {
            Row {
                onDelete?.let { TextButton(onClick = it) { Text("삭제", color = MaterialTheme.colorScheme.error) } }
                TextButton(onClick = onDismiss) { Text("취소") }
            }
        },
    )
}

private fun parseHm(s: String): Int? {
    val m = Regex("^(\\d{1,2}):(\\d{2})$").find(s.trim()) ?: return null
    val h = m.groupValues[1].toInt()
    val mm = m.groupValues[2].toInt()
    if (h > 24 || mm > 59 || (h == 24 && mm > 0)) return null
    return (h * 60 + mm) % (24 * 60)
}
