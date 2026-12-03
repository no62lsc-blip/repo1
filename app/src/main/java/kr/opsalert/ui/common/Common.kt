package kr.opsalert.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kr.opsalert.classifier.ClassifiedBy
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.TagKind
import kr.opsalert.classify.CategoryChoice
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.ui.theme.levelColor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CategoryLabel(name: String, color: Long?, level: Level?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(10.dp).background(color?.let { Color(it) } ?: MaterialTheme.colorScheme.primary, CircleShape))
        Text(name, style = MaterialTheme.typography.labelMedium)
        if (level != null) Text(level.name, style = MaterialTheme.typography.labelMedium, color = levelColor(level))
    }
}

@Composable
fun CategoryDialog(
    categories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onPick: (CategoryChoice?) -> Unit,
    title: String = "카테고리 지정",
    initialId: Long? = null,
    /** 대화상자 아래에 덧붙일 내용 (예: 지난 문자도 옮기기) */
    extra: @Composable () -> Unit = {},
) {
    // -1 = 새 카테고리
    var pickedId by remember { mutableStateOf(initialId ?: categories.firstOrNull { !it.isSystem }?.id ?: -1L) }
    var newName by remember { mutableStateOf("") }
    var newLevel by remember { mutableStateOf(Level.M) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                categories.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = pickedId == c.id, onClick = { pickedId = c.id }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = pickedId == c.id, onClick = { pickedId = c.id })
                        CategoryLabel(if (c.isSystem) "${c.name} (지정 해제)" else c.name, c.color, c.defaultLevel)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().selectable(selected = pickedId == -1L, onClick = { pickedId = -1L }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = pickedId == -1L, onClick = { pickedId = -1L })
                    Text("새 카테고리")
                }
                if (pickedId == -1L) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("이름 (예: 테이블스페이스 사용률)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("기본 등급", style = MaterialTheme.typography.labelLarge)
                    LevelSelector(newLevel) { newLevel = it }
                    Text(
                        "L = 알람 없음 · M = 알람 1회 · H = 확인할 때까지 반복",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                extra()
            }
        },
        confirmButton = {
            TextButton(
                enabled = pickedId != -1L || newName.isNotBlank(),
                onClick = {
                    val choice = when {
                        pickedId == -1L -> CategoryChoice.New(newName.trim(), newLevel)
                        pickedId == CategoryEntity.UNCLASSIFIED_ID -> null
                        else -> CategoryChoice.Existing(pickedId)
                    }
                    onPick(choice)
                },
            ) { Text("지정") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}

@Composable
fun LevelSelector(level: Level, onChange: (Level) -> Unit) {
    SingleChoiceSegmentedButtonRow {
        Level.entries.forEachIndexed { i, l ->
            SegmentedButton(
                selected = level == l,
                onClick = { onChange(l) },
                shape = SegmentedButtonDefaults.itemShape(index = i, count = Level.entries.size),
            ) { Text(l.name) }
        }
    }
}


/** 등급 선택 (없음 포함) */
@Composable
fun OptionalLevelSelector(level: Level?, noneLabel: String, onChange: (Level?) -> Unit) {
    val options = listOf<Level?>(null) + Level.entries
    SingleChoiceSegmentedButtonRow {
        options.forEachIndexed { i, l ->
            SegmentedButton(
                selected = level == l,
                onClick = { onChange(l) },
                shape = SegmentedButtonDefaults.itemShape(index = i, count = options.size),
            ) { Text(l?.name ?: noneLabel) }
        }
    }
}

/** "HOST|rnexia01\nCUSTOM|작업" -> [(HOST, rnexia01), ...]. 모르는 종류(옛 현상 태그)는 건너뛴다 */
fun parseTags(raw: String?): List<Pair<TagKind, String>> =
    raw.orEmpty().split('\n').filter { '|' in it }.mapNotNull { line ->
        val (k, n) = line.split('|', limit = 2)
        runCatching { TagKind.valueOf(k) }.getOrNull()?.let { it to n }
    }.sortedBy { it.first.ordinal }

fun tagKindColor(kind: TagKind): Color = when (kind) {
    TagKind.HOST, TagKind.HOST_GROUP -> Color(0xFF1E88E5)
    TagKind.DB -> Color(0xFF8E24AA)
    TagKind.TARGET -> Color(0xFF6D4C41)
    TagKind.CUSTOM -> Color(0xFF00897B)
}

@Composable
fun TagChip(kind: TagKind, name: String, onClick: () -> Unit = {}) {
    AssistChip(
        onClick = onClick,
        label = { Text("${kind.label}:$name", style = MaterialTheme.typography.labelSmall) },
        colors = AssistChipDefaults.assistChipColors(labelColor = tagKindColor(kind)),
        modifier = Modifier.heightIn(max = 28.dp),
    )
}

fun classifiedByLabel(by: ClassifiedBy): String = when (by) {
    ClassifiedBy.TEMPLATE -> "유형의 카테고리 기본 등급"
    ClassifiedBy.LEVEL_RULE -> "카테고리 등급 규칙"
    ClassifiedBy.MANUAL -> "직접 지정"
    ClassifiedBy.UNMATCHED -> "처음 보는 유형 (미분류)"
    ClassifiedBy.TAG -> "태그 등급 (3단계 기록)"
    ClassifiedBy.CONDITION -> "사용자 지정 조건"
}

fun alertStateColor(s: kr.opsalert.classifier.AlertState): Color = when (s) {
    kr.opsalert.classifier.AlertState.NOTIFIED -> Color(0xFFE53935)
    kr.opsalert.classifier.AlertState.GROUPED -> Color(0xFF757575)
    kr.opsalert.classifier.AlertState.SUPPRESSED -> Color(0xFF8E24AA)
    kr.opsalert.classifier.AlertState.NONE -> Color(0xFF9E9E9E)
}

private val dateTime = SimpleDateFormat("MM/dd HH:mm:ss", Locale.KOREA)
fun formatTime(millis: Long): String = dateTime.format(Date(millis))
