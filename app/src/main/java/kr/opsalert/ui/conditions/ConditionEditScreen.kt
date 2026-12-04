package kr.opsalert.ui.conditions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kr.opsalert.classifier.Combine
import kr.opsalert.classifier.CondKind
import kr.opsalert.classifier.ConditionSpec
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.TagKind
import kr.opsalert.classifier.Tier
import kr.opsalert.classifier.TimeSpec
import kr.opsalert.classifier.ValueOp
import kr.opsalert.classifier.ValueRule
import kr.opsalert.classifier.VarDefCodec
import kr.opsalert.classifier.VolumeMode
import kr.opsalert.classifier.VolumeRule
import kr.opsalert.classify.ConditionMapper
import kr.opsalert.classify.MonitorService
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.TagEntity
import kr.opsalert.ui.common.LevelSelector
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

enum class TimeMode(val label: String) { ALWAYS("항상"), WEEKLY("요일·시간"), UNTIL("기한") }

/** 값 조건 한 줄 (입력 중이라 숫자도 글자로 둔다) */
data class RuleDraft(
    val varName: String = "",
    val op: ValueOp = ValueOp.GE,
    val number: String = "",
    val text: String = "",
    val percentile: Int = 95,
)

/** 편집 중인 조건 */
data class Draft(
    val id: Long = 0,
    val name: String = "",
    val kind: CondKind = CondKind.ALERT,
    val tier: Tier = Tier.CATEGORY,
    val categoryId: Long? = null,
    val tagIds: Set<Long> = emptySet(),
    val timeMode: TimeMode = TimeMode.ALWAYS,
    val days: Int = TimeSpec.ALL_DAYS,
    val start: String = "",
    val end: String = "",
    val until: String = "",
    val useValue: Boolean = false,
    val valueMatch: Combine = Combine.OR,
    val rules: List<RuleDraft> = emptyList(),
    val useVolume: Boolean = false,
    val volumeMode: VolumeMode = VolumeMode.COUNT,
    val volumeMinutes: String = "1",
    val volumeCount: String = "10",
    val volumePerTarget: Boolean = false,
    val combine: Combine = Combine.OR,
    val level: Level = Level.H,
    val allowH: Boolean = true,
    val suppressVolume: Boolean = false,
    val enabled: Boolean = true,
) {
    /** 저장할 수 있는 사양. 잘못된 입력이면 이유 */
    fun build(): Pair<ConditionSpec?, String?> {
        if (name.isBlank()) return null to "이름을 넣어 주세요."
        if (tier == Tier.USER_TAG && tagIds.isEmpty()) return null to "② 사용자 태그 범위는 태그를 하나 이상 골라 주세요."
        if (kind == CondKind.SUPPRESS && tier == Tier.ALL) return null to "① 전체는 억제할 수 없습니다. ② 또는 ③을 고르세요."
        val time = when (timeMode) {
            TimeMode.ALWAYS -> TimeSpec()
            TimeMode.WEEKLY -> {
                val s = parseHm(start)
                val e = parseHm(end)
                if ((start.isNotBlank() && s == null) || (end.isNotBlank() && e == null)) return null to "시간은 22:00 처럼 적어 주세요."
                if ((s == null) != (e == null)) return null to "시작과 끝 시간을 모두 적거나 모두 비워 주세요."
                if (days == 0) return null to "요일을 하나 이상 골라 주세요."
                TimeSpec(days, s, e)
            }
            TimeMode.UNTIL -> TimeSpec(until = parseUntil(until) ?: return null to "기한은 2026-12-05 18:00 처럼 적어 주세요.")
        }
        val valueRules = if (useValue) {
            rules.map { r ->
                val n = r.number.replace(",", "").trim().toDoubleOrNull()
                when (r.op) {
                    ValueOp.GE, ValueOp.LE, ValueOp.PREV_RATIO, ValueOp.PREV_DROP, ValueOp.MEAN_RATIO -> {
                        if (r.varName.isBlank()) return null to "값 조건의 변수 이름을 넣어 주세요."
                        if (n == null) return null to "'${r.varName}' 조건에 숫자를 넣어 주세요."
                    }
                    ValueOp.BASELINE, ValueOp.BASELINE_LOW -> if (r.varName.isBlank()) return null to "값 조건의 변수 이름을 넣어 주세요."
                    ValueOp.TEXT_IN, ValueOp.TEXT_NOT_IN -> {
                        if (r.varName.isBlank()) return null to "값 조건의 변수 이름을 넣어 주세요."
                        if (r.text.isBlank()) return null to "'${r.varName}' 값 목록을 넣어 주세요 (쉼표로 구분)."
                    }
                    ValueOp.KEYWORD -> if (r.text.isBlank()) return null to "단어를 넣어 주세요."
                    ValueOp.REGEX -> if (runCatching { Regex(r.text) }.isFailure || r.text.isBlank()) return null to "정규식이 올바르지 않습니다."
                }
                val text = if (r.op == ValueOp.TEXT_IN || r.op == ValueOp.TEXT_NOT_IN) {
                    r.text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
                } else {
                    r.text.takeIf { it.isNotBlank() }
                }
                ValueRule(r.varName.trim(), r.op, n, text, r.percentile)
            }.also { if (it.isEmpty()) return null to "값 조건 줄을 추가하거나 값 조건 체크를 꺼 주세요." }
        } else {
            emptyList()
        }
        val volume = if (useVolume) {
            val m = volumeMinutes.trim().toIntOrNull()?.takeIf { it in 1..1440 } ?: return null to "발생량 분은 1~1440 사이로 넣어 주세요."
            val c = if (volumeMode == VolumeMode.COUNT) {
                volumeCount.trim().toIntOrNull()?.takeIf { it >= 1 } ?: return null to "발생량 건수를 넣어 주세요."
            } else {
                0
            }
            VolumeRule(volumeMode, m, c, volumePerTarget)
        } else {
            null
        }
        return ConditionSpec(
            id = id, name = name.trim(), kind = kind, tier = tier,
            categoryId = if (tier == Tier.CATEGORY) categoryId else null,
            tagIds = if (tier == Tier.ALL) emptySet() else tagIds,
            time = time, useValue = useValue, valueRules = valueRules, valueMatch = valueMatch,
            volume = volume, combine = combine, level = level, allowH = allowH,
            suppressVolume = suppressVolume, enabled = enabled,
        ) to null
    }

    companion object {
        private val untilFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

        fun parseHm(s: String): Int? {
            val m = Regex("(\\d{1,2}):(\\d{2})").matchEntire(s.trim()) ?: return null
            val h = m.groupValues[1].toInt()
            val mi = m.groupValues[2].toInt()
            return if (h in 0..24 && mi in 0..59 && h * 60 + mi <= 1440) (h * 60 + mi) % 1440 else null
        }

        fun parseUntil(s: String): Long? = runCatching {
            LocalDateTime.parse(s.trim(), untilFormat).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrNull()

        fun formatUntil(ms: Long): String =
            LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(ms), ZoneId.systemDefault()).format(untilFormat)

        fun from(s: ConditionSpec): Draft = Draft(
            id = s.id, name = s.name, kind = s.kind, tier = s.tier, categoryId = s.categoryId, tagIds = s.tagIds,
            timeMode = when {
                s.time.until != null -> TimeMode.UNTIL
                s.time.isAlways -> TimeMode.ALWAYS
                else -> TimeMode.WEEKLY
            },
            days = s.time.days,
            start = s.time.startMinute?.let { TimeSpec.hm(it) }.orEmpty(),
            end = s.time.endMinute?.let { TimeSpec.hm(it) }.orEmpty(),
            until = s.time.until?.let { formatUntil(it) }.orEmpty(),
            useValue = s.useValue, valueMatch = s.valueMatch,
            rules = s.valueRules.map { RuleDraft(it.varName, it.op, it.number?.let { n -> kr.opsalert.classifier.VarValues.fmt(n) }.orEmpty(), it.text.orEmpty().replace("\n", ", "), it.percentile) },
            useVolume = s.volume != null, volumeMode = s.volume?.mode ?: VolumeMode.COUNT,
            volumeMinutes = (s.volume?.minutes ?: 1).toString(), volumeCount = (s.volume?.count ?: 10).toString(),
            volumePerTarget = s.volume?.perTarget ?: false,
            combine = s.combine, level = s.level, allowH = s.allowH, suppressVolume = s.suppressVolume, enabled = s.enabled,
        )
    }
}

@HiltViewModel
class ConditionEditViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val db: AppDatabase,
    private val monitor: MonitorService,
) : ViewModel() {
    private val id: Long = savedState.get<Long>("id") ?: 0L
    private val presetCategory: Long = savedState.get<Long>("categoryId") ?: 0L

    val draft = MutableStateFlow(Draft())
    val categories = MutableStateFlow<List<CategoryEntity>>(emptyList())
    val tags = MutableStateFlow<List<TagEntity>>(emptyList())
    /** 카테고리별 변수 이름 (값 조건 입력 도움) */
    val varNames = MutableStateFlow<Map<Long, List<String>>>(emptyMap())
    val error = MutableStateFlow<String?>(null)
    /** 저장 전 미리보기 결과 */
    val confirm = MutableStateFlow<String?>(null)
    val previewText = MutableStateFlow<String?>(null)
    val done = MutableStateFlow(false)
    val isNew: Boolean get() = id == 0L

    init {
        viewModelScope.launch {
            categories.value = db.categoryDao().all().filter { !it.isSystem }
            tags.value = db.tagDao().all()
            val names = HashMap<Long, LinkedHashSet<String>>()
            db.templateDao().allEnabled().forEach { t ->
                VarDefCodec.decode(t.varDefs)?.forEach { names.getOrPut(t.categoryId) { LinkedHashSet() } += it.name }
            }
            varNames.value = names.mapValues { it.value.toList() }
            draft.value = if (id != 0L) {
                db.conditionDao().get(id)?.let { Draft.from(ConditionMapper.toSpec(it)) } ?: Draft()
            } else if (presetCategory != 0L) {
                Draft(categoryId = presetCategory, tier = Tier.CATEGORY, level = Level.H)
            } else {
                Draft()
            }
        }
    }

    fun edit(f: (Draft) -> Draft) {
        draft.update(f)
        error.value = null
        previewText.value = null
    }

    fun preview() = viewModelScope.launch {
        val (spec, err) = draft.value.build()
        if (spec == null) {
            error.value = err
            return@launch
        }
        previewText.value = "계산 중…"
        previewText.value = describe(monitor.preview(spec.copy(id = if (spec.id == 0L) -1 else spec.id)), spec)
    }

    /** 저장 버튼: 먼저 지난 4주로 돌려 보고 확인을 받는다 */
    fun askSave() = viewModelScope.launch {
        val (spec, err) = draft.value.build()
        if (spec == null) {
            error.value = err
            return@launch
        }
        confirm.value = describe(monitor.preview(spec.copy(id = if (spec.id == 0L) -1 else spec.id)), spec)
    }

    fun save() = viewModelScope.launch {
        val spec = draft.value.build().first ?: return@launch
        monitor.save(spec)
        confirm.value = null
        done.value = true
    }

    fun dismissConfirm() {
        confirm.value = null
    }

    fun delete() = viewModelScope.launch {
        if (id != 0L) db.conditionDao().delete(id)
        done.value = true
    }

    private fun describe(p: MonitorService.Preview, spec: ConditionSpec): String {
        val per = "%.1f".format(if (spec.kind == CondKind.ALERT) p.notifiedPerDay else p.firedPerDay)
        val days = if (p.days >= 28) "지난 4주" else "지난 ${p.days}일"
        return if (spec.kind == CondKind.ALERT) {
            "$days 기준 하루 ${per}회 알림 (조건에 맞은 문자 ${p.fired}건, 반복 묶기 적용)"
        } else {
            "$days 기준 하루 ${per}건 억제 대상 (조건에 맞은 문자 ${p.fired}건)"
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConditionEditScreen(onDone: () -> Unit, viewModel: ConditionEditViewModel = hiltViewModel()) {
    val d by viewModel.draft.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val tags by viewModel.tags.collectAsStateWithLifecycle()
    val varNames by viewModel.varNames.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val confirm by viewModel.confirm.collectAsStateWithLifecycle()
    val previewText by viewModel.previewText.collectAsStateWithLifecycle()
    val done by viewModel.done.collectAsStateWithLifecycle()
    LaunchedEffect(done) { if (done) onDone() }
    val edit = viewModel::edit

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = d.name, onValueChange = { v -> edit { it.copy(name = v) } }, singleLine = true,
            label = { Text("조건 이름 (예: 큐 급증, 작업중 억제)") }, modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Segmented(CondKind.entries, d.kind, { it.label }) { k ->
                edit { it.copy(kind = k, tier = if (k == CondKind.SUPPRESS && it.tier == Tier.ALL) Tier.CATEGORY else it.tier) }
            }
            Text("켜짐", style = MaterialTheme.typography.labelLarge)
            Switch(checked = d.enabled, onCheckedChange = { v -> edit { it.copy(enabled = v) } })
        }

        Section("범위")
        // 사용자 태그는 이름표로만 쓴다. 예전에 만든 ② 조건을 고칠 때만 보인다 (시간대별 끄기는 블랙아웃 일정으로)
        val base = if (d.kind == CondKind.SUPPRESS) listOf(Tier.USER_TAG, Tier.CATEGORY) else Tier.entries
        val tiers = base.filter { it != Tier.USER_TAG || d.tier == Tier.USER_TAG }
        Segmented(tiers, d.tier, { it.label }) { t -> edit { it.copy(tier = t) } }
        when (d.tier) {
            Tier.ALL -> Hint("모든 문자를 함께 셉니다. 대량 발생 감시에 씁니다. 억제되지 않습니다.")
            Tier.USER_TAG -> {
                Hint("고른 사용자 태그 중 하나라도 붙은 문자. 작업·야간처럼 직접 붙인 태그입니다.")
                val custom = tags.filter { it.kind == TagKind.CUSTOM }
                if (custom.isEmpty()) Hint("사용자 태그가 아직 없습니다. 태깅 화면이나 태그 관리에서 만들어 주세요.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    custom.forEach { t -> TagToggle(t, d.tagIds) { ids -> edit { it.copy(tagIds = ids) } } }
                }
            }
            Tier.CATEGORY -> {
                Hint("카테고리(현상) 안에서, 고른 자동 태그(서버·DB·대상)가 모두 붙은 문자. 태그를 고르지 않으면 카테고리 전체.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = d.categoryId == null, onClick = { edit { it.copy(categoryId = null) } }, label = { Text("모든 카테고리") })
                    categories.forEach { c ->
                        FilterChip(selected = d.categoryId == c.id, onClick = { edit { it.copy(categoryId = c.id) } }, label = { Text(c.name) })
                    }
                }
                val auto = tags.filter { it.kind != TagKind.CUSTOM }
                if (auto.isNotEmpty()) {
                    Text("자동 태그 (선택)", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        auto.forEach { t -> TagToggle(t, d.tagIds) { ids -> edit { it.copy(tagIds = ids) } } }
                    }
                }
            }
        }

        Section("시간")
        Segmented(TimeMode.entries, d.timeMode, { it.label }) { m -> edit { it.copy(timeMode = m) } }
        when (d.timeMode) {
            TimeMode.ALWAYS -> Hint("언제나 적용합니다.")
            TimeMode.WEEKLY -> {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TimeSpec.DAY_NAMES.forEachIndexed { i, n ->
                        val bit = 1 shl i
                        FilterChip(selected = d.days and bit != 0, onClick = { edit { it.copy(days = it.days xor bit) } }, label = { Text(n) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(d.start, { v -> edit { it.copy(start = v) } }, Modifier.width(110.dp), label = { Text("시작") }, placeholder = { Text("22:00") }, singleLine = true)
                    Text("~")
                    OutlinedTextField(d.end, { v -> edit { it.copy(end = v) } }, Modifier.width(110.dp), label = { Text("끝") }, placeholder = { Text("06:00") }, singleLine = true)
                }
                Hint("끝이 시작보다 이르면 자정을 넘깁니다 (22:00~06:00). 시간을 비우면 고른 요일 하루 종일.")
            }
            TimeMode.UNTIL -> {
                OutlinedTextField(d.until, { v -> edit { it.copy(until = v) } }, Modifier.fillMaxWidth(), label = { Text("이 시각까지") }, placeholder = { Text("2026-12-05 18:00") }, singleLine = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1, 2, 4, 8).forEach { h ->
                        OutlinedButton(onClick = {
                            val t = System.currentTimeMillis() + h * 3_600_000L
                            edit { it.copy(until = Draft.formatUntil(t)) }
                        }) { Text("${h}시간") }
                    }
                }
                Hint("작업 시간처럼 잠깐 쓰는 조건에 씁니다. 기한이 지나면 자동으로 꺼진 것과 같습니다.")
            }
        }

        Section("발동")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = d.useValue, onCheckedChange = { v ->
                edit { it.copy(useValue = v, rules = if (v && it.rules.isEmpty()) listOf(RuleDraft()) else it.rules) }
            })
            Text("① 값 조건")
        }
        if (d.useValue) {
            Segmented(Combine.entries, d.valueMatch, { if (it == Combine.OR) "하나라도 맞으면" else "모두 맞으면" }) { c -> edit { it.copy(valueMatch = c) } }
            val names = (d.categoryId?.let { varNames[it] } ?: varNames.values.flatten().distinct()).orEmpty()
            d.rules.forEachIndexed { i, r ->
                RuleEditor(r, names, onChange = { nr -> edit { it.copy(rules = it.rules.toMutableList().also { l -> l[i] = nr }) } }) {
                    edit { it.copy(rules = it.rules.filterIndexed { j, _ -> j != i }) }
                }
            }
            OutlinedButton(onClick = { edit { it.copy(rules = it.rules + RuleDraft()) } }) { Text("값 조건 줄 추가") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = d.useVolume, onCheckedChange = { v -> edit { it.copy(useVolume = v) } })
            Text("② 발생량 조건")
        }
        if (d.useVolume) {
            Segmented(VolumeMode.entries, d.volumeMode, { if (it == VolumeMode.COUNT) "N분 안에 M건" else "N분 이상 계속" }) { m -> edit { it.copy(volumeMode = m) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                NumberField(d.volumeMinutes, "분") { v -> edit { it.copy(volumeMinutes = v) } }
                if (d.volumeMode == VolumeMode.COUNT) {
                    Text("안에")
                    NumberField(d.volumeCount, "건 이상") { v -> edit { it.copy(volumeCount = v) } }
                } else {
                    Text("이상 계속 (10분 넘게 끊기면 다시 셈)")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = d.volumePerTarget, onCheckedChange = { v -> edit { it.copy(volumePerTarget = v) } })
                Text("같은 대상끼리만 셈 (같은 서버에서 반복)")
            }
            Hint(if (d.volumePerTarget) "대상 구분 값(서버·객체)이 같은 문자만 셉니다. 대상마다 따로 알립니다." else "이 범위에 들어오는 문자 수를 셉니다 (단계마다 따로).")
        }
        if (d.useValue && d.useVolume) {
            Segmented(Combine.entries, d.combine, { if (it == Combine.OR) "① 또는 ②" else "①과 ② 모두" }) { c -> edit { it.copy(combine = c) } }
        }
        if (!d.useValue && !d.useVolume) Hint("체크하지 않으면 '발생 즉시': 범위에 드는 문자마다 적용합니다.")

        Section(if (d.kind == CondKind.ALERT) "등급" else "억제 방법")
        if (d.kind == CondKind.ALERT) {
            LevelSelector(d.level) { l -> edit { it.copy(level = l) } }
            Hint("같은 단계에서 여러 조건이 맞으면 가장 높은 등급. L로 두면 알림이 없습니다.")
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = d.allowH, onCheckedChange = { v -> edit { it.copy(allowH = v) } })
                Text("H는 억제하지 않음")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = d.suppressVolume, onCheckedChange = { v -> edit { it.copy(suppressVolume = v) } })
                Text("발생량 알림도 억제")
            }
            Hint("이 조건의 단계와 그 아래 단계 알림만 막습니다. ① 전체와 미분류는 막지 않습니다.")
        }

        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        previewText?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = viewModel::preview) { Text("미리보기") }
            Button(onClick = viewModel::askSave) { Text("저장") }
            if (!viewModel.isNew) TextButton(onClick = viewModel::delete) { Text("삭제", color = MaterialTheme.colorScheme.error) }
        }
    }

    confirm?.let { text ->
        AlertDialog(
            onDismissRequest = viewModel::dismissConfirm,
            title = { Text("저장할까요?") },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = viewModel::save) { Text("저장") } },
            dismissButton = { TextButton(onClick = viewModel::dismissConfirm) { Text("고치기") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleEditor(r: RuleDraft, names: List<String>, onChange: (RuleDraft) -> Unit, onDelete: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ValueOp.entries.forEach { op ->
                    FilterChip(selected = r.op == op, onClick = { onChange(r.copy(op = op)) }, label = { Text(opLabel(op)) })
                }
            }
            val needsVar = r.op !in setOf(ValueOp.KEYWORD, ValueOp.REGEX)
            if (needsVar) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(r.varName, { onChange(r.copy(varName = it)) }, Modifier.weight(1f), label = { Text("변수 이름") }, singleLine = true)
                    IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "줄 삭제") }
                }
                if (names.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        names.take(12).forEach { n -> FilterChip(selected = r.varName == n, onClick = { onChange(r.copy(varName = n)) }, label = { Text(n) }) }
                    }
                }
            }
            when (r.op) {
                ValueOp.GE, ValueOp.LE -> NumberField(r.number, if (r.op == ValueOp.GE) "이상" else "이하", wide = true) { onChange(r.copy(number = it)) }
                ValueOp.PREV_RATIO -> {
                    NumberField(r.number, "배 이상", wide = true) { onChange(r.copy(number = it)) }
                    Hint("같은 대상의 15분 안 직전 값과 비교합니다.")
                }
                ValueOp.BASELINE -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(50, 90, 95, 99).forEach { p ->
                            FilterChip(selected = r.percentile == p, onClick = { onChange(r.copy(percentile = p)) }, label = { Text("p$p 초과") })
                        }
                    }
                    NumberField(r.number, "학습 중엔 이 값 이상 (선택)", wide = true) { onChange(r.copy(number = it)) }
                    Hint("평소값은 대상마다 지난 기간 값의 백분위입니다. 20건이 쌓이기 전(학습 중)에는 고정값을 쓰고, 없으면 판정하지 않습니다.")
                }
                ValueOp.PREV_DROP -> {
                    NumberField(r.number, "배 이하 (0.5 = 절반)", wide = true) { onChange(r.copy(number = it)) }
                    Hint("같은 대상의 15분 안 직전 값보다 이만큼 떨어지면.")
                }
                ValueOp.MEAN_RATIO -> NumberField(r.number, "배 이상 (평균 대비)", wide = true) { onChange(r.copy(number = it)) }
                ValueOp.BASELINE_LOW -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(5, 10).forEach { p ->
                            FilterChip(selected = r.percentile == p, onClick = { onChange(r.copy(percentile = p)) }, label = { Text("p$p 미만") })
                        }
                    }
                    NumberField(r.number, "학습 중엔 이 값 이하 (선택)", wide = true) { onChange(r.copy(number = it)) }
                }
                ValueOp.TEXT_IN, ValueOp.TEXT_NOT_IN -> OutlinedTextField(
                    r.text, { onChange(r.copy(text = it)) }, Modifier.fillMaxWidth(),
                    label = { Text(if (r.op == ValueOp.TEXT_IN) "이 값이면 (쉼표로 구분: DOWN, STALE)" else "정상 값 (이 값들 말고는 알림)") },
                )
                ValueOp.KEYWORD, ValueOp.REGEX -> Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        r.text, { onChange(r.copy(text = it)) }, Modifier.weight(1f), singleLine = true,
                        label = { Text(if (r.op == ValueOp.KEYWORD) "본문 단어" else "정규식") },
                    )
                    IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = "줄 삭제") }
                }
            }
        }
    }
}

private fun opLabel(op: ValueOp) = when (op) {
    ValueOp.GE -> "≥ 고정값"
    ValueOp.LE -> "≤ 고정값"
    ValueOp.PREV_RATIO -> "직전 대비 N배"
    ValueOp.BASELINE -> "평소 대비"
    ValueOp.KEYWORD -> "단어"
    ValueOp.REGEX -> "정규식"
    ValueOp.PREV_DROP -> "직전 대비 급감"
    ValueOp.BASELINE_LOW -> "평소보다 낮음"
    ValueOp.MEAN_RATIO -> "평균 대비 N배"
    ValueOp.TEXT_IN -> "글자값 일치"
    ValueOp.TEXT_NOT_IN -> "글자값 목록 외"
}

@Composable
private fun NumberField(value: String, suffix: String, wide: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange,
        modifier = if (wide) Modifier.fillMaxWidth() else Modifier.width(110.dp),
        label = { Text(suffix) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}

@Composable
private fun TagToggle(t: TagEntity, selected: Set<Long>, onChange: (Set<Long>) -> Unit) {
    val on = t.id in selected
    FilterChip(selected = on, onClick = { onChange(if (on) selected - t.id else selected + t.id) }, label = { Text(t.key.display) })
}

/** 하나 고르기. 화면이 좁아도 글자가 잘리지 않게 칩으로 줄바꿈한다 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { o -> FilterChip(selected = o == selected, onClick = { onPick(o) }, label = { Text(label(o)) }) }
    }
}

@Composable
private fun Section(title: String) {
    HorizontalDivider()
    Text(title, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
