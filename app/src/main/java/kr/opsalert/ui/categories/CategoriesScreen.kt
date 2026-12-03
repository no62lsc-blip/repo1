package kr.opsalert.ui.categories

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import kr.opsalert.classify.CategoryPalette
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.ui.common.CategoryLabel
import kr.opsalert.ui.common.LevelSelector
import javax.inject.Inject

@HiltViewModel
class CategoriesViewModel @Inject constructor(private val db: AppDatabase) : ViewModel() {
    val categories = db.categoryDao().observeSummaries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun create(name: String, level: Level, then: (Long) -> Unit) = viewModelScope.launch {
        val dao = db.categoryDao()
        val n = name.trim()
        val id = dao.findByName(n)?.id
            ?: dao.insert(CategoryEntity(name = n, color = CategoryPalette.next(dao.all().size), defaultLevel = level))
        then(id)
    }
}

@Composable
fun CategoriesScreen(
    onOpenCategory: (Long) -> Unit,
    viewModel: CategoriesViewModel = hiltViewModel(),
) {
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "카테고리마다 기본 등급과 등급 규칙을 정합니다. 미분류는 처음 보는 유형이 모이는 곳입니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = { adding = true }) { Text("새 카테고리") }
            }
        }
        items(categories, key = { it.category.id }) { c ->
            ListItem(
                modifier = Modifier.fillMaxWidth().clickable { onOpenCategory(c.category.id) },
                headlineContent = { CategoryLabel(c.category.name, c.category.color, c.category.defaultLevel) },
                supportingContent = { Text("유형 ${c.templateCount}개 · 문자 ${c.messageCount}건") },
            )
            HorizontalDivider()
        }
    }

    if (adding) {
        var name by remember { mutableStateOf("") }
        var level by remember { mutableStateOf(Level.M) }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("새 카테고리") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("이름") }, singleLine = true)
                    Text("기본 등급", style = MaterialTheme.typography.labelLarge)
                    LevelSelector(level) { level = it }
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    adding = false
                    viewModel.create(name, level, onOpenCategory)
                }) { Text("만들기") }
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("취소") } },
        )
    }
}
