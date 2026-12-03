package kr.opsalert.ui.unclassified

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kr.opsalert.classify.CategoryChoice
import kr.opsalert.classify.TaggingService
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.TemplateRow
import kr.opsalert.ui.common.CategoryDialog
import kr.opsalert.ui.common.formatTime
import javax.inject.Inject

@HiltViewModel
class UnclassifiedViewModel @Inject constructor(
    db: AppDatabase,
    private val tagging: TaggingService,
) : ViewModel() {
    val templates = db.templateDao().observeInCategory(CategoryEntity.UNCLASSIFIED_ID)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val categories = db.categoryDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val selected = MutableStateFlow<Set<Long>>(emptySet())

    fun toggle(id: Long) = selected.update { if (id in it) it - id else it + id }
    fun clear() { selected.value = emptySet() }

    fun assign(choice: CategoryChoice?) = viewModelScope.launch {
        tagging.moveTemplates(selected.value, choice, movePast = true)
        selected.value = emptySet()
    }
}

/** 미분류함: 아직 카테고리를 정하지 않은 유형 목록 */
@Composable
fun UnclassifiedScreen(
    onOpenTemplate: (Long) -> Unit,
    viewModel: UnclassifiedViewModel = hiltViewModel(),
) {
    val templates by viewModel.templates.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf(false) }

    val list = templates ?: return
    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                "미분류 유형이 없습니다.\n처음 보는 형식의 문자가 오면 여기에 모입니다.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    Scaffold(
        // 바깥 Scaffold가 이미 시스템 영역을 비워 두므로 안쪽에서는 다시 비우지 않는다
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            if (selected.isNotEmpty()) {
                BottomAppBar {
                    Text("${selected.size}개 선택", Modifier.padding(start = 16.dp))
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = viewModel::clear) { Text("해제") }
                    Button(onClick = { dialog = true }, modifier = Modifier.padding(end = 8.dp)) { Text("카테고리 지정") }
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                Text(
                    "유형을 누르면 태깅 화면이 열립니다. 여러 개를 골라 한 번에 카테고리를 정할 수도 있습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
            items(list, key = { it.template.id }) { row ->
                TemplateItem(row, row.template.id in selected, { viewModel.toggle(row.template.id) }) {
                    onOpenTemplate(row.template.id)
                }
                HorizontalDivider()
            }
        }
    }
    if (dialog) {
        CategoryDialog(
            categories = categories,
            onDismiss = { dialog = false },
            onPick = { choice ->
                dialog = false
                viewModel.assign(choice)
            },
        )
    }
}

@Composable
private fun TemplateItem(row: TemplateRow, checked: Boolean, onCheck: () -> Unit, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onCheck() })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "${row.messageCount}건 · 최근 ${formatTime(row.template.lastSeen)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(row.template.pattern, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            row.example?.let {
                Text(
                    kr.opsalert.classifier.Masker.normalize(it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
