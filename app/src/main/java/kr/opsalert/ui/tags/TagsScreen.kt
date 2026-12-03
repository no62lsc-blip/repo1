package kr.opsalert.ui.tags

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.TagRuleMode
import kr.opsalert.classify.TaggingService
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.TagSummary
import kr.opsalert.ui.common.OptionalLevelSelector
import kr.opsalert.ui.common.tagKindColor
import kr.opsalert.ui.theme.levelColor
import javax.inject.Inject

@HiltViewModel
class TagsViewModel @Inject constructor(
    private val db: AppDatabase,
    private val tagging: TaggingService,
) : ViewModel() {
    val tags = db.tagDao().observeSummaries().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val rejectCount = db.tagDao().observeRejectCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun rulesFor(tagId: Long) = db.tagDao().observeRulesFor(tagId)

    fun setLevel(tagId: Long, level: Level?) = viewModelScope.launch { tagging.setTagLevel(tagId, level) }
    fun delete(tagId: Long) = viewModelScope.launch { tagging.deleteTag(tagId) }
    fun deleteRule(ruleId: Long) = viewModelScope.launch { tagging.deleteTagRule(ruleId) }
    fun clearRejects() = viewModelScope.launch { tagging.clearRejects() }
    fun addKeywordTag(name: String, keyword: String) = viewModelScope.launch { tagging.addKeywordTag(name, keyword) }
}

@Composable
fun TagsScreen(viewModel: TagsViewModel = hiltViewModel()) {
    val tags by viewModel.tags.collectAsStateWithLifecycle()
    val rejectCount by viewModel.rejectCount.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<TagSummary?>(null) }
    var adding by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "태그는 태깅 화면에서 추천을 수락하면 생깁니다. 태그에 등급을 주면 그 태그가 붙은 문자는 적어도 그 등급으로 울립니다 (여러 등급 중 가장 높은 것이 이김). 이후 받는 문자부터 적용됩니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { adding = true }) { Text("키워드 태그 추가") }
                    if (rejectCount > 0) {
                        OutlinedButton(onClick = viewModel::clearRejects) { Text("거절 목록 비우기 ($rejectCount)") }
                    }
                }
            }
        }
        if (tags.isEmpty()) {
            item { Text("아직 태그가 없습니다.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(tags, key = { it.tag.id }) { t ->
            ListItem(
                modifier = Modifier.fillMaxWidth().clickable { editing = t },
                headlineContent = { Text(t.tag.key.display, color = tagKindColor(t.tag.kind)) },
                supportingContent = { Text("문자 ${t.messageCount}건 · 규칙 ${t.ruleCount}개") },
                trailingContent = {
                    t.tag.level?.let { Text(it.name, color = levelColor(it), style = MaterialTheme.typography.titleMedium) }
                },
            )
            HorizontalDivider()
        }
    }

    editing?.let { t ->
        val rulesFlow = remember(t.tag.id) { viewModel.rulesFor(t.tag.id) }
        val rules by rulesFlow.collectAsStateWithLifecycle(emptyList())
        var level by remember(t.tag.id) { mutableStateOf(t.tag.level) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(t.tag.key.display) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("최소 등급", style = MaterialTheme.typography.labelLarge)
                    OptionalLevelSelector(level, "없음") { level = it }
                    Text("붙는 규칙", style = MaterialTheme.typography.labelLarge)
                    if (rules.isEmpty()) Text("규칙 없음 (유형에 직접 붙인 태그)", style = MaterialTheme.typography.bodySmall)
                    rules.forEach { r ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                when (r.mode) {
                                    TagRuleMode.EXACT -> "단어 = ${r.value}"
                                    TagRuleMode.FAMILY -> "이름 모양 = ${r.value.replace("#", "숫자")}"
                                    TagRuleMode.KEYWORD -> "본문에 ${r.value}"
                                },
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = { viewModel.deleteRule(r.id) }) { Icon(Icons.Default.Delete, contentDescription = "규칙 삭제") }
                        }
                    }
                    TextButton(onClick = { viewModel.delete(t.tag.id); editing = null }) {
                        Text("태그 삭제 (다시 추천 안 함)", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.setLevel(t.tag.id, level); editing = null }) { Text("저장") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("닫기") } },
        )
    }

    if (adding) {
        var name by remember { mutableStateOf("") }
        var keyword by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("키워드 태그") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("태그 이름 (예: 결제)") }, singleLine = true)
                    OutlinedTextField(value = keyword, onValueChange = { keyword = it }, label = { Text("본문 키워드 (예: PAY)") }, singleLine = true)
                    Text("본문에 키워드가 있는 문자(지난 문자 포함)에 태그가 붙습니다.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && keyword.isNotBlank(), onClick = {
                    viewModel.addKeywordTag(name, keyword)
                    adding = false
                }) { Text("추가") }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("취소") } },
        )
    }
}
