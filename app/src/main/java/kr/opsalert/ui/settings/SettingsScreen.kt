package kr.opsalert.ui.settings

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kr.opsalert.data.repo.SettingsRepository
import kr.opsalert.sms.SmsInboxStats
import kr.opsalert.ui.Permissions
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    app: Application,
    private val settings: SettingsRepository,
) : AndroidViewModel(app) {
    val senders = settings.senders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val similarity = settings.similarityThreshold
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsRepository.DEFAULT_SIMILARITY)

    fun setSimilarity(v: Float) = viewModelScope.launch { settings.setSimilarityThreshold(v) }

    private val _suggestions = MutableStateFlow<List<SmsInboxStats.SenderCount>>(emptyList())
    val suggestions = _suggestions.asStateFlow()

    fun add(raw: String) = viewModelScope.launch { settings.addSender(raw) }
    fun remove(sender: String) = viewModelScope.launch { settings.removeSender(sender) }

    fun loadSuggestions() = viewModelScope.launch(Dispatchers.IO) {
        if (Permissions.missing(getApplication()).any { it.endsWith("READ_SMS") }) return@launch
        val since = System.currentTimeMillis() - 90L * 24 * 60 * 60 * 1000
        _suggestions.value = runCatching {
            SmsInboxStats(getApplication<Application>().contentResolver).topSenders(10, since)
        }.getOrDefault(emptyList())
    }
}

@Composable
fun SettingsScreen(
    onOpenImport: () -> Unit,
    onOpenCategories: () -> Unit,
    onOpenTags: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val senders by viewModel.senders.collectAsStateWithLifecycle()
    val similarity by viewModel.similarity.collectAsStateWithLifecycle()
    var sliderValue by remember(similarity) { mutableStateOf(similarity) }
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { viewModel.loadSuggestions() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("관제 발신번호", style = MaterialTheme.typography.titleLarge)
        Text(
            "등록한 번호의 문자만 처리합니다. 나머지 문자는 읽지도 저장하지도 않습니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text("번호 (예: 1544-1544)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.weight(1f),
            )
            Button(onClick = { viewModel.add(input); input = "" }, enabled = input.any { it.isDigit() }) {
                Text("추가")
            }
        }
        if (senders.isEmpty()) {
            Text("등록된 번호가 없습니다", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        senders.sorted().forEach { sender ->
            ListItem(
                headlineContent = { Text(sender) },
                trailingContent = {
                    IconButton(onClick = { viewModel.remove(sender) }) {
                        Icon(Icons.Default.Delete, contentDescription = "삭제")
                    }
                },
            )
        }

        HorizontalDivider()
        Text("분류", style = MaterialTheme.typography.titleLarge)
        Text("유사 일치 임계치: ${"%.2f".format(sliderValue)}", style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = sliderValue,
            onValueChange = { sliderValue = (it * 20).toInt() / 20f },
            onValueChangeFinished = { viewModel.setSimilarity(sliderValue) },
            valueRange = 0.5f..1.0f,
            steps = 9,
        )
        Text(
            "정확히 같은 템플릿이 없을 때, 고정 단어가 이 비율 이상 같으면 같은 유형으로 봅니다. 낮추면 더 넓게 묶습니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onOpenImport, enabled = senders.isNotEmpty()) { Text("기존 문자 다시 가져오기") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOpenCategories) { Text("카테고리 관리") }
            OutlinedButton(onClick = onOpenTags) { Text("태그 관리") }
        }

        val candidates = suggestions.filter { it.sender !in senders }
        if (candidates.isNotEmpty()) {
            HorizontalDivider()
            Text("최근 90일 많이 받은 번호", style = MaterialTheme.typography.titleMedium)
            candidates.forEach { s ->
                ListItem(
                    modifier = Modifier.fillMaxWidth(),
                    headlineContent = { Text(s.sender) },
                    supportingContent = { Text("${s.count}건") },
                    trailingContent = { TextButton(onClick = { viewModel.add(s.sender) }) { Text("등록") } },
                )
            }
        }
    }
}
