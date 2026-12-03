package kr.opsalert.ui.categories

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kr.opsalert.classifier.Level
import kotlinx.coroutines.flow.combine
import kr.opsalert.classifier.BaselineStat
import kr.opsalert.classifier.VarDefCodec
import kr.opsalert.classifier.VarValues
import kr.opsalert.classifier.Variables
import kr.opsalert.classify.BaselineService
import kr.opsalert.classify.ConditionMapper
import kr.opsalert.classify.summary
import kr.opsalert.classify.toStat
import kr.opsalert.data.db.BaselineEntity
import kr.opsalert.data.db.BaselineMode
import kr.opsalert.ui.conditions.ConditionList
import kr.opsalert.ui.conditions.ConditionRow
import kr.opsalert.classify.TaggingService
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.ui.common.LevelSelector
import kr.opsalert.ui.theme.levelColor
import javax.inject.Inject

@HiltViewModel
class CategoryDetailViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val db: AppDatabase,
    private val tagging: TaggingService,
    private val baselineService: BaselineService,
) : ViewModel() {
    val id: Long = checkNotNull(savedState.get<Long>("id"))
    val category = db.categoryDao().observe(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val conditions = combine(db.conditionDao().observeForCategory(id), db.tagDao().observeSummaries()) { conds, tags ->
        val tagName = tags.associate { it.tag.id to it.tag.key.display }
        val catName = category.value?.name
        conds.map { ConditionMapper.toSpec(it) }.map { ConditionRow(it, it.summary({ catName }, { t -> tagName[t] })) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val baselines = db.baselineDao().observeForCategory(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val templates = db.templateDao().observeInCategory(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val message = MutableStateFlow<String?>(null)
    val deleted = MutableStateFlow(false)

    fun save(c: CategoryEntity) = viewModelScope.launch {
        tagging.updateCategory(c)
        message.value = "저장했습니다. 이후 받는 문자부터 적용됩니다."
    }

    fun setConditionEnabled(cid: Long, enabled: Boolean) = viewModelScope.launch { db.conditionDao().setEnabled(cid, enabled) }

    fun freeze(b: BaselineEntity, on: Boolean) = viewModelScope.launch {
        baselineService.setMode(b, if (on) BaselineMode.FROZEN else BaselineMode.AUTO)
    }

    fun setManual(b: BaselineEntity, value: Double) = viewModelScope.launch { baselineService.setMode(b, BaselineMode.MANUAL, value) }
    fun resetBaseline(b: BaselineEntity) = viewModelScope.launch { baselineService.reset(b) }
    fun recompute() = viewModelScope.launch {
        val n = baselineService.recompute()
        message.value = "평소값 ${n}개를 다시 계산했습니다."
    }
    fun setEnabled(templateId: Long, enabled: Boolean) = viewModelScope.launch { tagging.setTemplateEnabled(templateId, enabled) }

    fun delete() = viewModelScope.launch {
        if (tagging.deleteCategory(id)) deleted.value = true
        else message.value = "유형이 남아 있어 지울 수 없습니다. 유형을 다른 카테고리로 옮긴 뒤 지워 주세요."
    }
}

private val palette = listOf(
    0xFF1E88E5, 0xFF43A047, 0xFFF4511E, 0xFF8E24AA, 0xFF00897B,
    0xFFFDD835, 0xFF6D4C41, 0xFF3949AB, 0xFFD81B60, 0xFF7CB342, 0xFF9E9E9E,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CategoryDetailScreen(
    onOpenTemplate: (Long) -> Unit,
    onDeleted: () -> Unit,
    onOpenCondition: (Long) -> Unit = {},
    onAddCondition: (Long) -> Unit = {},
    viewModel: CategoryDetailViewModel = hiltViewModel(),
) {
    val category by viewModel.category.collectAsStateWithLifecycle()
    val conditions by viewModel.conditions.collectAsStateWithLifecycle()
    val baselines by viewModel.baselines.collectAsStateWithLifecycle()
    val templates by viewModel.templates.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val deleted by viewModel.deleted.collectAsStateWithLifecycle()
    LaunchedEffect(deleted) { if (deleted) onDeleted() }
    val c = category ?: return

    var name by remember(c.id, c.name) { mutableStateOf(c.name) }
    var color by remember(c.id, c.color) { mutableStateOf(c.color) }
    var level by remember(c.id, c.defaultLevel) { mutableStateOf(c.defaultLevel) }
    var manualFor by remember { mutableStateOf<BaselineEntity?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = name, onValueChange = { name = it }, label = { Text("이름") }, singleLine = true,
            enabled = !c.isSystem, modifier = Modifier.fillMaxWidth(),
        )
        Text("색", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            palette.forEach { p ->
                Box(
                    Modifier.size(32.dp).background(Color(p), CircleShape)
                        .then(if (p == color) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                        .clickable { color = p },
                )
            }
        }
        Text("기본 등급", style = MaterialTheme.typography.labelLarge)
        LevelSelector(level) { level = it }
        Button(
            onClick = { viewModel.save(c.copy(name = name.trim().ifEmpty { c.name }, color = color, defaultLevel = level)) },
            enabled = name.isNotBlank() && (name != c.name || color != c.color || level != c.defaultLevel),
        ) { Text("저장") }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }

        HorizontalDivider()
        Text("관제 조건 (③ 카테고리+자동태그)", style = MaterialTheme.typography.titleMedium)
        Text(
            "기본 등급 위에 값·발생량·시간 조건을 더합니다. 예: 큐길이가 평소 p95를 넘거나 15분 안에 2배가 되면 H.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ConditionList(conditions, onOpenCondition, viewModel::setConditionEnabled)
        OutlinedButton(onClick = { onAddCondition(c.id) }) { Text("이 카테고리에 조건 추가") }

        HorizontalDivider()
        Text("평소값", style = MaterialTheme.typography.titleMedium)
        Text(
            "변수·대상마다 지난 기간 값의 백분위입니다. 매일 다시 계산하고, 20건이 안 되면 '학습 중'입니다. 고정하면 다시 계산하지 않습니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (baselines.isEmpty()) Text("아직 없음 (변수에 숫자가 쌓이면 생깁니다)", style = MaterialTheme.typography.bodySmall)
        baselines.take(60).forEach { b -> BaselineRow(b, viewModel::freeze, { manualFor = it }, viewModel::resetBaseline) }
        if (baselines.size > 60) Text("외 ${baselines.size - 60}개", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = viewModel::recompute) { Text("지금 다시 계산") }

        HorizontalDivider()
        Text("이 카테고리의 유형 ${templates.size}개", style = MaterialTheme.typography.titleMedium)
        Text(
            "스위치를 끄면 그 유형은 매칭에 쓰지 않습니다 (같은 형식 문자는 다시 미분류로 들어옵니다).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        templates.forEach { row ->
            Row(Modifier.fillMaxWidth().clickable { onOpenTemplate(row.template.id) }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${row.messageCount}건" + (row.template.levelOverride?.let { " · 등급 $it 지정" } ?: ""),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        row.template.varDefs?.let { Variables.display(row.template.pattern, VarDefCodec.decode(it).orEmpty()) } ?: row.template.pattern,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(checked = row.template.enabled, onCheckedChange = { viewModel.setEnabled(row.template.id, it) })
            }
            HorizontalDivider()
        }

        if (!c.isSystem) {
            TextButton(onClick = viewModel::delete) { Text("카테고리 삭제", color = MaterialTheme.colorScheme.error) }
        }
    }

    manualFor?.let { b ->
        var text by remember(b) { mutableStateOf(b.manual?.let { VarValues.fmt(it) } ?: b.p95?.let { VarValues.fmt(it) }.orEmpty()) }
        AlertDialog(
            onDismissRequest = { manualFor = null },
            title = { Text("${b.varName} · ${b.targetKey}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("직접 넣은 값을 '평소 대비' 조건의 기준으로 씁니다 (백분위 대신).", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(text, { text = it }, label = { Text("기준값") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = text.replace(",", "").toDoubleOrNull() != null, onClick = {
                    viewModel.setManual(b, text.replace(",", "").toDouble())
                    manualFor = null
                }) { Text("저장") }
            },
            dismissButton = { TextButton(onClick = { manualFor = null }) { Text("취소") } },
        )
    }
}

@Composable
private fun BaselineRow(
    b: BaselineEntity,
    onFreeze: (BaselineEntity, Boolean) -> Unit,
    onManual: (BaselineEntity) -> Unit,
    onReset: (BaselineEntity) -> Unit,
) {
    val stat = b.toStat()
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("${b.varName} · ${b.targetKey}", style = MaterialTheme.typography.bodyMedium)
        val values = if (b.mode == BaselineMode.MANUAL) {
            "직접 입력 ${b.manual?.let { VarValues.fmt(it) }}"
        } else if (!stat.ready) {
            "학습 중 (${b.count}건 / ${BaselineStat.MIN_SAMPLES}건)"
        } else {
            "${b.count}건 · 중앙 ${fmt(b.p50)} · p90 ${fmt(b.p90)} · p95 ${fmt(b.p95)} · p99 ${fmt(b.p99)}"
        }
        Text(
            values + when (b.mode) {
                BaselineMode.AUTO -> ""
                BaselineMode.FROZEN -> " · 고정"
                BaselineMode.MANUAL -> ""
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (stat.ready) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.tertiary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { onFreeze(b, b.mode != BaselineMode.FROZEN) }) { Text(if (b.mode == BaselineMode.FROZEN) "고정 풀기" else "고정") }
            TextButton(onClick = { onManual(b) }) { Text("직접 입력") }
            if (b.mode != BaselineMode.AUTO) TextButton(onClick = { onReset(b) }) { Text("초기화") }
        }
    }
    HorizontalDivider()
}

private fun fmt(v: Double?): String = v?.let { if (it >= 100) "%,.0f".format(it) else "%.1f".format(it) } ?: "-"
