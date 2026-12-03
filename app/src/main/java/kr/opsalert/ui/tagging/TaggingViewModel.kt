package kr.opsalert.ui.tagging

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.Masker
import kr.opsalert.classifier.TagKey
import kr.opsalert.classifier.TagSuggestion
import kr.opsalert.classifier.TemplateMiner
import kr.opsalert.classify.CategoryChoice
import kr.opsalert.classify.TaggingDraft
import kr.opsalert.classify.TaggingRequest
import kr.opsalert.classify.TaggingResult
import kr.opsalert.classify.TaggingService
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import javax.inject.Inject

data class TaggingUiState(
    val draft: TaggingDraft,
    /** 처음 패턴 토큰 */
    val original: List<String>,
    /** 지금 패턴 토큰 */
    val tokens: List<String>,
    /** 예시 문자의 토큰 (변수 자리에 실제 값 보여주기용, 길이가 다르면 null) */
    val exampleTokens: List<String>?,
    val category: CategoryChoice?,
    val levelOverride: Level?,
    val selectedTags: Set<TagKey>,
    val customTags: List<String>,
    val moveMatching: Boolean = true,
    /** 패턴을 바꾸면 추가로 맞는 미분류 문자 수 */
    val previewExtra: Int? = null,
    val saving: Boolean = false,
    val result: TaggingResult? = null,
) {
    val pattern: String get() = Masker.join(tokens)
    val tooBroad: Boolean get() = TemplateMiner.literalRatio(tokens) < TemplateMiner.DEFAULT_MIN_LITERAL_RATIO
}

@HiltViewModel
class TaggingViewModel @Inject constructor(
    savedState: SavedStateHandle,
    db: AppDatabase,
    private val tagging: TaggingService,
) : ViewModel() {
    private val templateId: Long = checkNotNull(savedState.get<Long>("id"))

    private val _state = MutableStateFlow<TaggingUiState?>(null)
    val state = _state.asStateFlow()
    val categories = db.categoryDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var previewJob: Job? = null

    init {
        viewModelScope.launch {
            val d = tagging.load(templateId) ?: return@launch
            val original = Masker.tokens(d.template.pattern)
            val ex = d.examples.firstOrNull()?.let { Masker.maskTokens(it) }?.takeIf { it.size == original.size }
            _state.value = TaggingUiState(
                draft = d,
                original = original,
                tokens = original,
                exampleTokens = ex,
                category = d.category.takeIf { it.id != CategoryEntity.UNCLASSIFIED_ID }?.let { CategoryChoice.Existing(it.id) },
                levelOverride = d.template.levelOverride,
                selectedTags = d.suggestions.filter { it.preselected }.map { it.key }.toSet(),
                customTags = d.customTags,
            )
            refreshPreview()
        }
    }

    /** 토큰을 눌러 변수(<*>)로 바꾸거나 되돌린다 */
    fun toggleToken(i: Int) {
        _state.update { s ->
            s ?: return@update null
            val cur = s.tokens[i]
            val next = when {
                cur == Masker.WILDCARD && s.original[i] != Masker.WILDCARD -> s.original[i]
                cur == Masker.WILDCARD -> return@update s
                else -> Masker.WILDCARD
            }
            s.copy(tokens = s.tokens.toMutableList().also { it[i] = next }, previewExtra = null)
        }
        refreshPreview()
    }

    private fun refreshPreview() {
        val s = _state.value ?: return
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            val n = tagging.preview(templateId, s.pattern)
            _state.update { it?.copy(previewExtra = n) }
        }
    }

    fun setCategory(choice: CategoryChoice?) = _state.update { it?.copy(category = choice) }
    fun setLevelOverride(level: Level?) = _state.update { it?.copy(levelOverride = level) }
    fun setMoveMatching(v: Boolean) = _state.update { it?.copy(moveMatching = v) }

    fun toggleTag(s: TagSuggestion) = _state.update { st ->
        st?.copy(selectedTags = if (s.key in st.selectedTags) st.selectedTags - s.key else st.selectedTags + s.key)
    }

    fun addCustomTag(name: String) = _state.update { st ->
        val n = name.trim()
        if (st == null || n.isEmpty() || n in st.customTags) st else st.copy(customTags = st.customTags + n)
    }

    fun removeCustomTag(name: String) = _state.update { it?.copy(customTags = it.customTags - name) }

    fun save() {
        val s = _state.value ?: return
        _state.value = s.copy(saving = true)
        viewModelScope.launch {
            val all = s.draft.suggestions
            val result = tagging.save(
                TaggingRequest(
                    templateId = templateId,
                    pattern = s.pattern,
                    category = s.category,
                    levelOverride = s.levelOverride,
                    accepted = all.filter { it.key in s.selectedTags },
                    rejected = all.filter { it.key !in s.selectedTags },
                    customTags = s.customTags,
                    moveMatching = s.moveMatching,
                ),
            )
            _state.update { it?.copy(saving = false, result = result) }
        }
    }
}
