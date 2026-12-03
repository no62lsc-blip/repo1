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
import kr.opsalert.classifier.MatchType
import kr.opsalert.classify.TaggingService
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.ui.common.LevelSelector
import kr.opsalert.ui.theme.levelColor
import javax.inject.Inject

@HiltViewModel
class CategoryDetailViewModel @Inject constructor(
    savedState: SavedStateHandle,
    db: AppDatabase,
    private val tagging: TaggingService,
) : ViewModel() {
    val id: Long = checkNotNull(savedState.get<Long>("id"))
    val category = db.categoryDao().observe(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val rules = db.levelRuleDao().observeForCategory(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val templates = db.templateDao().observeInCategory(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val message = MutableStateFlow<String?>(null)
    val deleted = MutableStateFlow(false)

    fun save(c: CategoryEntity) = viewModelScope.launch {
        tagging.updateCategory(c)
        message.value = "저장했습니다. 이후 받는 문자부터 적용됩니다."
    }

    fun addRule(type: MatchType, expr: String, level: Level) = viewModelScope.launch {
        if (!tagging.addLevelRule(id, type, expr, level)) message.value = "정규식이 올바르지 않습니다."
    }

    fun deleteRule(ruleId: Long) = viewModelScope.launch { tagging.deleteLevelRule(ruleId) }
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
    viewModel: CategoryDetailViewModel = hiltViewModel(),
) {
    val category by viewModel.category.collectAsStateWithLifecycle()
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val templates by viewModel.templates.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val deleted by viewModel.deleted.collectAsStateWithLifecycle()
    LaunchedEffect(deleted) { if (deleted) onDeleted() }
    val c = category ?: return

    var name by remember(c.id, c.name) { mutableStateOf(c.name) }
    var color by remember(c.id, c.color) { mutableStateOf(c.color) }
    var level by remember(c.id, c.defaultLevel) { mutableStateOf(c.defaultLevel) }
    var addingRule by remember { mutableStateOf(false) }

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
        Text("등급 규칙", style = MaterialTheme.typography.titleMedium)
        Text(
            "본문에 키워드나 정규식이 맞으면 기본 등급 대신 규칙의 등급을 씁니다. 위에서부터 먼저 맞는 규칙 하나가 적용됩니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        rules.forEach { r ->
            ListItem(
                headlineContent = { Text(r.expression, fontFamily = FontFamily.Monospace) },
                supportingContent = { Text(if (r.matchType == MatchType.KEYWORD) "키워드" else "정규식") },
                leadingContent = { Text(r.level.name, color = levelColor(r.level), style = MaterialTheme.typography.titleMedium) },
                trailingContent = {
                    IconButton(onClick = { viewModel.deleteRule(r.id) }) { Icon(Icons.Default.Delete, contentDescription = "삭제") }
                },
            )
        }
        OutlinedButton(onClick = { addingRule = true }) { Text("규칙 추가") }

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
                        row.template.pattern,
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

    if (addingRule) {
        var type by remember { mutableStateOf(MatchType.KEYWORD) }
        var expr by remember { mutableStateOf("") }
        var ruleLevel by remember { mutableStateOf(Level.H) }
        AlertDialog(
            onDismissRequest = { addingRule = false },
            title = { Text("등급 규칙 추가") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = type == MatchType.KEYWORD, onClick = { type = MatchType.KEYWORD })
                        Text("키워드")
                        RadioButton(selected = type == MatchType.REGEX, onClick = { type = MatchType.REGEX })
                        Text("정규식")
                    }
                    OutlinedTextField(
                        value = expr, onValueChange = { expr = it }, singleLine = true,
                        label = { Text(if (type == MatchType.KEYWORD) "예: Severe" else "예: USAGE : 9[5-9]") },
                    )
                    Text("등급", style = MaterialTheme.typography.labelLarge)
                    LevelSelector(ruleLevel) { ruleLevel = it }
                }
            },
            confirmButton = {
                TextButton(enabled = expr.isNotBlank(), onClick = {
                    viewModel.addRule(type, expr, ruleLevel)
                    addingRule = false
                }) { Text("추가") }
            },
            dismissButton = { TextButton(onClick = { addingRule = false }) { Text("취소") } },
        )
    }
}
