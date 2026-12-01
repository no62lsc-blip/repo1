package kr.opsalert.ui.importer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kr.opsalert.classify.BulkImporter
import kr.opsalert.classify.CategoryChoice
import kr.opsalert.classify.ImportResult
import kr.opsalert.classify.PreparedImport
import kr.opsalert.data.db.CategoryDao
import kr.opsalert.data.repo.SettingsRepository
import javax.inject.Inject

enum class ImportPeriod(val label: String, val days: Int?) {
    D30("최근 30일", 30), D90("최근 90일", 90), D180("최근 180일", 180), ALL("전체", null);

    fun sinceMillis(now: Long = System.currentTimeMillis()): Long =
        days?.let { now - it * 24L * 60 * 60 * 1000 } ?: 0L
}

sealed interface ImportUiState {
    data class Options(val period: ImportPeriod = ImportPeriod.D90) : ImportUiState
    data object Loading : ImportUiState
    data class Review(
        val prepared: PreparedImport,
        val selected: Set<Int> = emptySet(),
        val choices: Map<Int, CategoryChoice> = emptyMap(),
    ) : ImportUiState
    data object Saving : ImportUiState
    data class Done(val result: ImportResult) : ImportUiState
    data class Failed(val message: String) : ImportUiState
}

@HiltViewModel
class ImportViewModel @Inject constructor(
    private val importer: BulkImporter,
    settings: SettingsRepository,
    categoryDao: CategoryDao,
) : ViewModel() {
    private val _state = MutableStateFlow<ImportUiState>(ImportUiState.Options())
    val state: StateFlow<ImportUiState> = _state.asStateFlow()

    val senders = settings.senders.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    val categories = categoryDao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setPeriod(p: ImportPeriod) = _state.update { (it as? ImportUiState.Options)?.copy(period = p) ?: it }

    fun start() {
        val period = (_state.value as? ImportUiState.Options)?.period ?: return
        _state.value = ImportUiState.Loading
        viewModelScope.launch {
            _state.value = runCatching { importer.prepare(period.sinceMillis()) }
                .fold({ ImportUiState.Review(it) }, { ImportUiState.Failed(it.message ?: it.toString()) })
        }
    }

    fun toggle(index: Int) = _state.update { s ->
        if (s !is ImportUiState.Review) return@update s
        s.copy(selected = if (index in s.selected) s.selected - index else s.selected + index)
    }

    fun selectAllUnassigned() = _state.update { s ->
        if (s !is ImportUiState.Review) return@update s
        s.copy(selected = s.prepared.clusters.indices.filter { it !in s.choices }.toSet())
    }

    fun clearSelection() = _state.update { s -> (s as? ImportUiState.Review)?.copy(selected = emptySet()) ?: s }

    /** 선택한 묶음들에 카테고리 지정. null이면 지정 해제(미분류). */
    fun assignSelected(choice: CategoryChoice?) = _state.update { s ->
        if (s !is ImportUiState.Review) return@update s
        val next = s.choices.toMutableMap()
        s.selected.forEach { if (choice == null) next.remove(it) else next[it] = choice }
        s.copy(choices = next, selected = emptySet())
    }

    fun save() {
        val s = _state.value as? ImportUiState.Review ?: return
        _state.value = ImportUiState.Saving
        viewModelScope.launch {
            _state.value = runCatching { importer.commit(s.prepared, s.choices) }
                .fold({ ImportUiState.Done(it) }, { ImportUiState.Failed(it.message ?: it.toString()) })
        }
    }

    fun reset() {
        _state.value = ImportUiState.Options()
    }
}
