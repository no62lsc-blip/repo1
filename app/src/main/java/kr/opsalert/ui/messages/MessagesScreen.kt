package kr.opsalert.ui.messages

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kr.opsalert.classify.CategoryChoice
import kr.opsalert.classify.TaggingService
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.MessageRow
import kr.opsalert.data.db.MessageSource
import kr.opsalert.ui.common.CategoryDialog
import kr.opsalert.ui.common.TagChip
import kr.opsalert.ui.common.formatTime
import kr.opsalert.ui.common.parseTags
import kr.opsalert.ui.theme.levelColor
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MessagesViewModel @Inject constructor(
    db: AppDatabase,
    private val tagging: TaggingService,
) : ViewModel() {
    val tagFilter = MutableStateFlow<Long?>(null)
    val messages = tagFilter.flatMapLatest { db.messageDao().observeRecent(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val usedTags = db.tagDao().observeUsed()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val categories = db.categoryDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setFilter(tagId: Long?) { tagFilter.value = tagId }

    /** 문자가 속한 유형(템플릿)을 통째로 다른 카테고리로 */
    fun moveTemplate(templateId: Long, choice: CategoryChoice?, movePast: Boolean) = viewModelScope.launch {
        tagging.moveTemplates(listOf(templateId), choice, movePast)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessagesScreen(
    onOpenMessage: (Long) -> Unit,
    viewModel: MessagesViewModel = hiltViewModel(),
) {
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val usedTags by viewModel.usedTags.collectAsStateWithLifecycle()
    val filter by viewModel.tagFilter.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    var moving by remember { mutableStateOf<MessageRow?>(null) }

    Column(Modifier.fillMaxSize()) {
        if (usedTags.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(selected = filter == null, onClick = { viewModel.setFilter(null) }, label = { Text("전체") })
                usedTags.forEach { t ->
                    FilterChip(
                        selected = filter == t.tag.id,
                        onClick = { viewModel.setFilter(if (filter == t.tag.id) null else t.tag.id) },
                        label = { Text("${t.tag.key.display} ${t.messageCount}") },
                    )
                }
            }
        }
        val list = messages ?: return@Column
        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (filter == null) "아직 받은 관제 문자가 없습니다" else "이 태그가 붙은 문자가 없습니다",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(list, key = { it.id }) { row ->
                MessageItem(
                    row,
                    Modifier.combinedClickable(
                        onClick = { onOpenMessage(row.id) },
                        onLongClick = { if (row.templateId != null) moving = row },
                    ),
                )
                HorizontalDivider()
            }
        }
    }

    moving?.let { row ->
        MoveCategoryDialog(
            categories = categories,
            currentCategoryId = row.categoryId,
            onDismiss = { moving = null },
            onMove = { choice, movePast ->
                viewModel.moveTemplate(row.templateId!!, choice, movePast)
                moving = null
            },
        )
    }
}

/** 길게 눌러 카테고리 옮기기: 이 문자의 유형 전체가 옮겨진다 */
@Composable
fun MoveCategoryDialog(
    categories: List<kr.opsalert.data.db.CategoryEntity>,
    currentCategoryId: Long,
    onDismiss: () -> Unit,
    onMove: (CategoryChoice?, Boolean) -> Unit,
) {
    var movePast by remember { mutableStateOf(true) }
    CategoryDialog(
        categories = categories,
        title = "이 유형의 카테고리 변경",
        initialId = currentCategoryId,
        onDismiss = onDismiss,
        onPick = { onMove(it, movePast) },
        extra = {
            Text(
                "같은 유형의 앞으로 올 문자도 이 카테고리로 분류됩니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = movePast, onCheckedChange = { movePast = it })
                Text("지난 문자도 옮기고 등급 다시 판정", style = MaterialTheme.typography.bodyMedium)
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageItem(row: MessageRow, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.padding(top = 6.dp).size(10.dp).background(levelColor(row.level), CircleShape))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "${formatTime(row.receivedAt)} · ${row.level} · ${row.categoryName}" +
                        if (row.source == MessageSource.MMS) " · 장문" else "",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (row.alertState != kr.opsalert.classifier.AlertState.NONE) {
                    Text(
                        row.alertState.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = kr.opsalert.ui.common.alertStateColor(row.alertState),
                    )
                }
            }
            Text(kr.opsalert.classifier.Masker.normalize(row.body), style = MaterialTheme.typography.bodyMedium)
            val tags = parseTags(row.tags)
            if (tags.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    tags.forEach { (k, n) -> TagChip(k, n) }
                }
            }
        }
    }
}
