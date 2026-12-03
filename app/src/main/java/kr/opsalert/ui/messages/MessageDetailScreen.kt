package kr.opsalert.ui.messages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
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
import kr.opsalert.classify.CategoryChoice
import kr.opsalert.classify.TaggingService
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.MessageEntity
import kr.opsalert.data.db.TemplateEntity
import kr.opsalert.ui.common.CategoryLabel
import kr.opsalert.ui.common.TagChip
import kr.opsalert.ui.common.classifiedByLabel
import kr.opsalert.ui.common.formatTime
import kr.opsalert.ui.common.parseTags
import kr.opsalert.ui.theme.levelColor
import javax.inject.Inject

@HiltViewModel
class MessageDetailViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val db: AppDatabase,
    private val tagging: TaggingService,
) : ViewModel() {
    private val id: Long = checkNotNull(savedState.get<Long>("id"))
    val row = db.messageDao().observeRow(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val categories = db.categoryDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val message = MutableStateFlow<MessageEntity?>(null)
    val template = MutableStateFlow<TemplateEntity?>(null)

    init {
        refresh()
    }

    private fun refresh() = viewModelScope.launch {
        val m = db.messageDao().get(id)
        message.value = m
        template.value = m?.templateId?.let { db.templateDao().get(it) }
    }

    fun move(choice: CategoryChoice?, movePast: Boolean) = viewModelScope.launch {
        val tid = template.value?.id ?: return@launch
        tagging.moveTemplates(listOf(tid), choice, movePast)
        refresh()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MessageDetailScreen(
    onOpenTemplate: (Long) -> Unit,
    viewModel: MessageDetailViewModel = hiltViewModel(),
) {
    val row by viewModel.row.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val template by viewModel.template.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    var moving by remember { mutableStateOf(false) }
    val r = row ?: return
    val m = message

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(r.level.name, style = MaterialTheme.typography.titleLarge, color = levelColor(r.level))
            CategoryLabel(r.categoryName, r.categoryColor, null)
        }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Text(r.body.trim(), Modifier.padding(12.dp))
        }
        Text("발신 ${r.sender} · 받은 시각 ${formatTime(r.receivedAt)}", style = MaterialTheme.typography.bodySmall)
        if (m != null && m.sentAt != m.receivedAt) {
            Text("보낸 시각 ${formatTime(m.sentAt)} · 경로 ${r.source}", style = MaterialTheme.typography.bodySmall)
        }

        HorizontalDivider()
        Text("판정", style = MaterialTheme.typography.titleMedium)
        Text("등급 ${r.level}: ${classifiedByLabel(r.classifiedBy)} · ${r.alertState.label}", color = kr.opsalert.ui.common.alertStateColor(r.alertState))
        r.decisionNote?.takeIf { it.isNotBlank() }?.let { note ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Text(note, Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
        val values = kr.opsalert.classifier.VarValues.decode(r.vars, r.targetKey)
        if (!values.isEmpty) {
            Text("변수", style = MaterialTheme.typography.labelLarge)
            Text(
                (values.texts.map { "${it.key} = ${it.value}" } + values.numbers.map { "${it.key} = ${kr.opsalert.classifier.VarValues.fmt(it.value)}" })
                    .joinToString(" · ") + (r.targetKey?.let { "  (대상: $it)" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        template?.let { t ->
            Text("유형 (템플릿) · 적중 ${t.hitCount}회", style = MaterialTheme.typography.labelLarge)
            Text(
                t.varDefs?.let { kr.opsalert.classifier.Variables.display(t.pattern, kr.opsalert.classifier.VarDefCodec.decode(it).orEmpty()) } ?: t.pattern,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
            if (t.levelOverride != null) Text("이 유형은 등급 ${t.levelOverride}로 지정되어 있습니다.", style = MaterialTheme.typography.bodySmall)
        }
        val tags = parseTags(r.tags)
        if (tags.isNotEmpty()) {
            Text("태그", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) { tags.forEach { (k, n) -> TagChip(k, n) } }
        }

        template?.let { t ->
            HorizontalDivider()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onOpenTemplate(t.id) }) { Text("이 유형 태깅·편집") }
                OutlinedButton(onClick = { moving = true }) { Text("카테고리 변경") }
            }
        }
    }

    if (moving) {
        MoveCategoryDialog(
            categories = categories,
            currentCategoryId = r.categoryId,
            onDismiss = { moving = false },
            onMove = { choice, past ->
                viewModel.move(choice, past)
                moving = false
            },
        )
    }
}
