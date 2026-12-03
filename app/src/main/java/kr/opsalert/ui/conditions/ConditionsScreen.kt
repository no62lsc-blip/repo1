package kr.opsalert.ui.conditions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kr.opsalert.classifier.CondKind
import kr.opsalert.classifier.ConditionSpec
import kr.opsalert.classifier.Tier
import kr.opsalert.classify.ConditionMapper
import kr.opsalert.classify.summary
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.ui.theme.levelColor
import javax.inject.Inject

data class ConditionRow(val spec: ConditionSpec, val summary: String)

@HiltViewModel
class ConditionsViewModel @Inject constructor(private val db: AppDatabase) : ViewModel() {
    val rows = combine(
        db.conditionDao().observeAll(),
        db.categoryDao().observeAll(),
        db.tagDao().observeSummaries(),
    ) { conds, cats, tags ->
        val catName = cats.associate { it.id to it.name }
        val tagName = tags.associate { it.tag.id to it.tag.key.display }
        conds.map { ConditionMapper.toSpec(it) }
            .sortedWith(compareBy<ConditionSpec> { it.tier.rank }.thenBy { it.kind }.thenBy { it.name })
            .map { ConditionRow(it, it.summary({ id -> catName[id] }, { id -> tagName[id] })) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setEnabled(id: Long, enabled: Boolean) = viewModelScope.launch { db.conditionDao().setEnabled(id, enabled) }
}

/** 관제 조건 목록. 단계별로 묶어 보여 준다. */
@Composable
fun ConditionsScreen(
    onOpen: (Long) -> Unit,
    onAdd: () -> Unit,
    viewModel: ConditionsViewModel = hiltViewModel(),
) {
    val rows by viewModel.rows.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Text(
                    "범위 단계: ① 전체 > ② 사용자 태그 > ③ 카테고리+자동태그. 단계마다 따로 판정하고, 동시에 울리면 위 단계로 합칩니다. " +
                        "억제는 자기 단계와 그 아래만 막고 ①은 막지 못합니다. 미분류 문자는 항상 H입니다.",
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Tier.entries.forEach { tier ->
                val inTier = rows.filter { it.spec.tier == tier }
                item(key = "h${tier.name}") {
                    Text(
                        tier.label + " (${inTier.size})",
                        Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                items(inTier, key = { it.spec.id }) { r -> ConditionItem(r, onOpen, viewModel::setEnabled) }
            }
            item { Box(Modifier.padding(48.dp)) }
        }
        ExtendedFloatingActionButton(
            onClick = onAdd,
            icon = { Icon(Icons.Default.Add, contentDescription = null) },
            text = { Text("조건 추가") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }
}

@Composable
fun ConditionItem(r: ConditionRow, onOpen: (Long) -> Unit, onEnabled: (Long, Boolean) -> Unit) {
    val s = r.spec
    ListItem(
        modifier = Modifier.fillMaxWidth().clickable { onOpen(s.id) },
        leadingContent = {
            if (s.kind == CondKind.ALERT) {
                Text(s.level.name, color = levelColor(s.level), style = MaterialTheme.typography.titleMedium)
            } else {
                Text("억제", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.labelLarge)
            }
        },
        headlineContent = { Text(s.name) },
        supportingContent = { Text(r.summary, style = MaterialTheme.typography.bodySmall) },
        trailingContent = { Switch(checked = s.enabled, onCheckedChange = { onEnabled(s.id, it) }) },
    )
    HorizontalDivider()
}

/** 다른 화면에 끼워 넣는 조건 목록 (카테고리 상세) */
@Composable
fun ConditionList(rows: List<ConditionRow>, onOpen: (Long) -> Unit, onEnabled: (Long, Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        if (rows.isEmpty()) {
            Row(Modifier.padding(vertical = 4.dp)) {
                Text("조건 없음 (기본 등급만 적용)", style = MaterialTheme.typography.bodySmall)
            }
        }
        rows.forEach { ConditionItem(it, onOpen, onEnabled) }
    }
}
