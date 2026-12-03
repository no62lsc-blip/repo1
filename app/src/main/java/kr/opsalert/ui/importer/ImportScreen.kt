package kr.opsalert.ui.importer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kr.opsalert.classifier.Level
import kr.opsalert.classify.CategoryChoice
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.ui.common.CategoryDialog
import kr.opsalert.ui.common.CategoryLabel
import kr.opsalert.ui.common.LevelSelector
import kr.opsalert.ui.theme.levelColor

@Composable
fun ImportScreen(
    onOpenSettings: () -> Unit,
    onFinished: () -> Unit,
    viewModel: ImportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val senders by viewModel.senders.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()

    when (val s = state) {
        is ImportUiState.Options -> OptionsStep(s, senders, viewModel::setPeriod, viewModel::start, onOpenSettings)
        ImportUiState.Loading -> Busy("문자함을 읽고 템플릿을 찾는 중…")
        is ImportUiState.Review -> ReviewStep(s, categories, viewModel)
        ImportUiState.Saving -> Busy("저장하는 중…")
        is ImportUiState.Done -> DoneStep(s, onFinished)
        is ImportUiState.Failed -> Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("실패했습니다", style = MaterialTheme.typography.titleMedium)
            Text(s.message)
            Button(onClick = viewModel::reset) { Text("처음으로") }
        }
    }
}

@Composable
private fun Busy(text: String) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.size(16.dp))
        Text(text)
    }
}

@Composable
private fun OptionsStep(
    s: ImportUiState.Options,
    senders: Set<String>,
    onPeriod: (ImportPeriod) -> Unit,
    onStart: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("기존 문자 가져오기", style = MaterialTheme.typography.titleLarge)
        Text(
            "문자함에서 관제 번호의 문자를 읽어 템플릿 묶음으로 나눕니다. 묶음마다 카테고리와 등급을 정하면 이후 같은 유형은 자동 분류됩니다. 이미 가져온 문자는 건너뜁니다.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Text("기간", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ImportPeriod.entries.forEach { p ->
                FilterChip(selected = s.period == p, onClick = { onPeriod(p) }, label = { Text(p.label) })
            }
        }
        Text("관제 발신번호", style = MaterialTheme.typography.titleSmall)
        if (senders.isEmpty()) {
            Text("등록된 번호가 없습니다. 먼저 설정에서 번호를 등록하세요.", color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = onOpenSettings) { Text("설정으로") }
        } else {
            Text(senders.sorted().joinToString(", "))
        }
        Button(onClick = onStart, enabled = senders.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text("가져오기")
        }
    }
}

@Composable
private fun ReviewStep(
    s: ImportUiState.Review,
    categories: List<CategoryEntity>,
    vm: ImportViewModel,
) {
    var dialog by remember { mutableStateOf(false) }
    val p = s.prepared
    Scaffold(
        // 바깥 Scaffold가 이미 시스템 영역을 비워 두므로 안쪽에서는 다시 비우지 않는다
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            BottomAppBar {
                if (s.selected.isEmpty()) {
                    TextButton(onClick = vm::selectAllUnassigned) { Text("미지정 전체 선택") }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = vm::save) { Text("저장") }
                } else {
                    TextButton(onClick = vm::clearSelection) { Text("선택 해제") }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { dialog = true }) { Text("${s.selected.size}개 카테고리 지정") }
                }
                Spacer(Modifier.width(8.dp))
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "읽은 문자 ${p.scanned}건 · 이미 저장됨 ${p.alreadyStored}건 · 새 문자 ${p.newCount}건",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (p.autoMatchedCount > 0) {
                        Text("기존 템플릿으로 자동 분류: ${p.autoMatchedCount}건", style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        "새 템플릿 묶음 ${p.clusters.size}개 · 지정 ${s.choices.size}개. 지정하지 않은 묶음은 미분류로 저장됩니다.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                HorizontalDivider()
            }
            if (p.clusters.isEmpty()) {
                item {
                    Text(
                        "새로 묶을 문자가 없습니다. 저장을 누르면 자동 분류된 문자만 저장합니다.",
                        Modifier.padding(16.dp),
                    )
                }
            }
            itemsIndexed(p.clusters, key = { i, _ -> i }) { i, cluster ->
                ClusterItem(
                    count = cluster.count,
                    pattern = cluster.pattern,
                    examples = cluster.examples,
                    selected = i in s.selected,
                    choice = s.choices[i],
                    categories = categories,
                    onToggle = { vm.toggle(i) },
                )
                HorizontalDivider()
            }
        }
    }
    if (dialog) {
        CategoryDialog(
            categories = categories,
            onDismiss = { dialog = false },
            onPick = { vm.assignSelected(it); dialog = false },
        )
    }
}

@Composable
private fun ClusterItem(
    count: Int,
    pattern: String,
    examples: List<String>,
    selected: Boolean,
    choice: CategoryChoice?,
    categories: List<CategoryEntity>,
    onToggle: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onToggle)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Checkbox(checked = selected, onCheckedChange = { onToggle() })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${count}건", style = MaterialTheme.typography.labelLarge)
                when (choice) {
                    null -> Text("미분류", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    is CategoryChoice.Existing -> {
                        val c = categories.firstOrNull { it.id == choice.categoryId }
                        CategoryLabel(c?.name ?: "?", c?.color, c?.defaultLevel)
                    }
                    is CategoryChoice.New -> CategoryLabel(choice.name + " (새)", null, choice.level)
                }
            }
            Text(
                pattern,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (expanded) {
                examples.forEach {
                    Text(
                        "· " + it.replace("\n", " "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                if (expanded) "접기" else "예시 보기",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { expanded = !expanded }.padding(vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun DoneStep(s: ImportUiState.Done, onFinished: () -> Unit) {
    val r = s.result
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("가져오기 완료", style = MaterialTheme.typography.titleLarge)
        Card(colors = CardDefaults.cardColors()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("저장한 문자 ${r.stored}건")
                Text("새 템플릿 ${r.templatesCreated}개 · 새 카테고리 ${r.categoriesCreated}개")
                Text(Level.entries.joinToString(" · ") { "${it.name} ${r.byLevel[it] ?: 0}건" })
            }
        }
        Text(
            "가져온 문자로는 알람을 울리지 않습니다. 미분류로 남은 묶음은 3단계의 미분류함에서 태깅할 수 있습니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onFinished) { Text("확인") }
    }
}
