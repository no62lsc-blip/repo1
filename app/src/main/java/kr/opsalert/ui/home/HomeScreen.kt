package kr.opsalert.ui.home

import kr.opsalert.ui.blackout.activeAt
import kr.opsalert.ui.blackout.isOneShot
import kr.opsalert.ui.blackout.remainText
import kotlinx.coroutines.launch

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kr.opsalert.data.db.TemplateDao
import kr.opsalert.data.repo.MessageRepository
import kr.opsalert.data.repo.SettingsRepository
import kr.opsalert.ui.Permissions
import java.util.Calendar
import javax.inject.Inject

data class HomeState(
    val today: Int = 0,
    val total: Int = 0,
    val unclassified: Int = 0,
    val senders: Int = 0,
    val templates: Int = -1,
    val unclassifiedTypes: Int = 0,
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    messages: MessageRepository,
    settings: SettingsRepository,
    templateDao: TemplateDao,
    blackoutDao: kr.opsalert.data.db.BlackoutDao,
    private val blackoutService: kr.opsalert.classify.BlackoutService,
) : ViewModel() {
    val blackouts = blackoutDao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    fun stopBlackout(b: kr.opsalert.data.db.BlackoutEntity) = viewModelScope.launch { blackoutService.stop(b) }

    private val startOfToday = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    val state: StateFlow<HomeState> = combine(
        combine(messages.countSince(startOfToday), messages.totalCount(), messages.unclassifiedCount()) { a, b, c -> Triple(a, b, c) },
        settings.senders,
        templateDao.observeCount(),
        templateDao.observeUnclassifiedCount(),
    ) { (today, total, unclassified), senders, templates, unclassifiedTypes ->
        HomeState(today, total, unclassified, senders.size, templates, unclassifiedTypes)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeState())
}

@Composable
fun HomeScreen(
    onOpenSettings: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenUnclassified: () -> Unit,
    onOpenBlackout: () -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val blackouts by viewModel.blackouts.collectAsStateWithLifecycle()
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            now = System.currentTimeMillis()
        }
    }
    var missing by remember { mutableStateOf(Permissions.missing(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        missing = Permissions.missing(context)
    }
    LifecycleResumeEffect(Unit) {
        missing = Permissions.missing(context)
        onPauseOrDispose { }
    }
    LaunchedEffect(Unit) {
        if (missing.isNotEmpty()) launcher.launch(Permissions.required)
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (missing.isNotEmpty()) {
            WarningCard(
                title = "권한이 필요합니다",
                body = "허용되지 않음: " + missing.joinToString { Permissions.label(it) } +
                    "\n\n허용 버튼이 막혀 있으면: 설정 > 앱 > 관제알람 > 오른쪽 위 메뉴 > \"제한된 설정 허용\"을 누른 뒤 다시 허용하세요.",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { launcher.launch(Permissions.required) }) { Text("권한 요청") }
                    OutlinedButton(onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }) { Text("앱 설정 열기") }
                }
            }
        }
        // 블랙아웃이 켜져 있으면 맨 위에 알린다 (알림이 안 울리는 이유)
        blackouts.filter { it.activeAt(now) }.forEach { b ->
            Card(Modifier.fillMaxWidth(), colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Row(Modifier.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("블랙아웃 중: ${b.name}", style = MaterialTheme.typography.titleSmall)
                        Text(
                            (if (b.isOneShot()) remainText(b.until!!, now) else kr.opsalert.classifier.TimeSpec(b.days, b.startMinute, b.endMinute).describe()) +
                                if (b.muteH) " · H 포함 끔" else " · H는 울림",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    androidx.compose.material3.TextButton(onClick = onOpenBlackout) { Text("보기") }
                    if (b.isOneShot()) androidx.compose.material3.TextButton(onClick = { viewModel.stopBlackout(b) }) { Text("끝내기") }
                }
            }
        }
        if (state.senders == 0) {
            WarningCard(
                title = "관제 발신번호를 등록하세요",
                body = "등록한 번호의 문자만 저장합니다. 등록 전에 온 문자는 무시됩니다.",
            ) {
                Button(onClick = onOpenSettings) { Text("발신번호 등록") }
            }
        }
        if (state.senders > 0 && state.templates == 0 && missing.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("기존 문자로 시작하기", style = MaterialTheme.typography.titleMedium)
                    Text("문자함의 관제 문자를 템플릿 묶음으로 나눠 한 번에 카테고리를 지정합니다.")
                    Button(onClick = onOpenImport) { Text("기존 문자 가져오기") }
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("오늘 수신", style = MaterialTheme.typography.labelLarge)
                Text("${state.today}건", style = MaterialTheme.typography.headlineMedium)
                Text("전체 ${state.total}건 · 미분류 ${state.unclassified}건 · 관제 번호 ${state.senders}개")
            }
        }
        if (state.unclassifiedTypes > 0) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("미분류 유형 ${state.unclassifiedTypes}개", style = MaterialTheme.typography.titleMedium)
                    Text("처음 보는 형식의 문자입니다. 카테고리와 태그를 정하면 이후 같은 문자는 자동으로 분류됩니다.")
                    Button(onClick = onOpenUnclassified) { Text("미분류함 열기") }
                }
            }
        }
        Text(
            "3.5단계 빌드: 관제 조건(알림·억제·발생량·평소값)과 반복 묶기까지 판정합니다. 실제 소리·진동(4단계)은 아직 없습니다. " +
                "미분류 문자는 항상 H로 판정되므로, 기존 문자 가져오기로 유형을 먼저 분류해 두세요.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun WarningCard(title: String, body: String, actions: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium)
            actions()
        }
    }
}
