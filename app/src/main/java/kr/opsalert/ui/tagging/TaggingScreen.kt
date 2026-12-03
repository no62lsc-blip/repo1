package kr.opsalert.ui.tagging

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kr.opsalert.classifier.Masker
import kr.opsalert.classify.CategoryChoice
import kr.opsalert.ui.common.CategoryDialog
import kr.opsalert.ui.common.CategoryLabel
import kr.opsalert.ui.common.OptionalLevelSelector
import kr.opsalert.ui.common.tagKindColor

/** 태깅 화면: 변수 자리 지정, 카테고리·등급, 태그 추천 수락 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaggingScreen(
    onDone: () -> Unit,
    viewModel: TaggingViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    var categoryDialog by remember { mutableStateOf(false) }
    var customInput by remember { mutableStateOf("") }

    val s = state ?: run {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    LaunchedEffect(s.result) { if (s.result != null) onDone() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("이 유형의 문자 ${s.draft.messageCount}건", style = MaterialTheme.typography.labelLarge)
        s.draft.examples.forEach { ex ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Text(Masker.normalize(ex), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
            }
        }

        HorizontalDivider()
        Text("1. 바뀌는 부분 지정", style = MaterialTheme.typography.titleMedium)
        Text(
            "서버 이름처럼 문자마다 바뀌는 단어를 누르면 <*>(아무 값)로 바뀝니다. 다시 누르면 되돌립니다. 날짜·숫자는 이미 자동으로 처리됩니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            s.tokens.forEachIndexed { i, tok ->
                val wild = tok == Masker.WILDCARD
                val masked = tok.startsWith("<") && tok.endsWith(">") && !wild
                val hint = s.exampleTokens?.get(i)?.takeIf { wild && it != tok }
                FilterChip(
                    selected = wild,
                    onClick = { viewModel.toggleToken(i) },
                    enabled = !masked,
                    label = {
                        Text(
                            if (hint != null) "<*> $hint" else tok,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                )
            }
        }
        Text(
            when (val n = s.previewExtra) {
                null -> "확인 중…"
                0 -> "다른 미분류 문자 중 이 형식에 맞는 문자는 없습니다."
                else -> "다른 미분류 문자 ${n}건도 이 형식에 맞습니다."
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        if ((s.previewExtra ?: 0) > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = s.moveMatching, onCheckedChange = viewModel::setMoveMatching)
                Text("맞는 문자도 이 유형으로 옮기기")
            }
        }
        if (s.tooBroad) {
            Text(
                "고정된 단어가 절반 미만입니다. 너무 많은 문자가 이 유형으로 묶일 수 있습니다.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        HorizontalDivider()
        Text("2. 카테고리와 등급", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (val c = s.category) {
                null -> Text("미분류 (지정 안 함)", color = MaterialTheme.colorScheme.onSurfaceVariant)
                is CategoryChoice.Existing -> categories.firstOrNull { it.id == c.categoryId }?.let {
                    CategoryLabel(it.name, it.color, it.defaultLevel)
                }
                is CategoryChoice.New -> CategoryLabel(c.name + " (새)", null, c.level)
            }
            OutlinedButton(onClick = { categoryDialog = true }) { Text("변경") }
        }
        Text("이 유형만 따로 등급 지정", style = MaterialTheme.typography.labelLarge)
        OptionalLevelSelector(s.levelOverride, "기본", viewModel::setLevelOverride)
        Text(
            "기본 = 카테고리 등급을 따름. 태그에 더 높은 등급이 있으면 그 등급으로 울립니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        HorizontalDivider()
        Text("3. 태그", style = MaterialTheme.typography.titleMedium)
        if (s.draft.suggestions.isEmpty()) {
            Text("추천할 태그가 없습니다.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Text(
                "체크한 태그는 학습되어 같은 단어가 나오는 다른 문자에도 자동으로 붙습니다. 체크를 뺀 태그는 다시 추천하지 않습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            s.draft.suggestions.forEach { sug ->
                val learned = sug.knownTagId != null
                FilterChip(
                    selected = learned || sug.key in s.selectedTags,
                    enabled = !learned,
                    onClick = { viewModel.toggleTag(sug) },
                    label = {
                        Column {
                            Text(sug.key.display, style = MaterialTheme.typography.labelMedium)
                            Text(
                                if (learned) "자동 · ${sug.reason}" else sug.reason,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    colors = FilterChipDefaults.filterChipColors(selectedLabelColor = tagKindColor(sug.key.kind)),
                )
            }
        }
        Text("이 유형에 직접 붙일 태그", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            s.customTags.forEach { name ->
                InputChip(
                    selected = true,
                    onClick = { viewModel.removeCustomTag(name) },
                    label = { Text("태그:$name  ✕") },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = customInput,
                onValueChange = { customInput = it },
                label = { Text("예: 결제, 야간") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { viewModel.addCustomTag(customInput); customInput = "" }),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { viewModel.addCustomTag(customInput); customInput = "" }, enabled = customInput.isNotBlank()) {
                Text("추가")
            }
        }

        Button(
            onClick = viewModel::save,
            enabled = !s.saving,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (s.saving) "저장 중…" else "저장") }
    }

    if (categoryDialog) {
        CategoryDialog(
            categories = categories,
            initialId = (s.category as? CategoryChoice.Existing)?.categoryId,
            onDismiss = { categoryDialog = false },
            onPick = {
                viewModel.setCategory(it)
                categoryDialog = false
            },
        )
    }
}
