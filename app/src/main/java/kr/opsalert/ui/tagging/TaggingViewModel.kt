package kr.opsalert.ui.tagging

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kr.opsalert.classifier.TemplateMatcher
import kr.opsalert.classifier.TokenPattern
import kr.opsalert.classify.VarInsight
import kr.opsalert.classify.VarSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kr.opsalert.classifier.CategoryHints
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.VarDef
import kr.opsalert.classifier.Variables
import kr.opsalert.classify.VarCondition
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
    val varDefs: List<VarDef> = emptyList(),
    /** 변수 이름 -> 값 조건 */
    val varConditions: Map<String, VarCondition> = emptyMap(),
    /** slotKey -> 지난 값 요약 (지금 패턴·정의 기준) */
    val varStats: Map<String, VarSummary> = emptyMap(),
    /** 변수 이름 -> 조건 미리보기 문장 */
    val varPreviews: Map<String, String> = emptyMap(),
    /** 이 유형 문자 중 지금 패턴에 안 맞게 되는 건수 */
    val mismatch: Int = 0,
    /** 자동 추정으로 바뀐 단어 수 (안내용) */
    val inferred: Int = 0,
) {
    /** 예시 문자에서 뽑은 변수 값 (slotKey -> 값) */
    val exampleValues: Map<String, String>
        get() = draft.examples.firstOrNull()?.let { Variables.extract(pattern, it) }.orEmpty()

    val pattern: String get() = Masker.join(tokens)
    val tooBroad: Boolean get() = TemplateMiner.literalRatio(tokens) < TemplateMiner.DEFAULT_MIN_LITERAL_RATIO
}

@HiltViewModel
class TaggingViewModel @Inject constructor(
    savedState: SavedStateHandle,
    db: AppDatabase,
    private val tagging: TaggingService,
    private val monitor: kr.opsalert.classify.MonitorService,
) : ViewModel() {
    private val templateId: Long = checkNotNull(savedState.get<Long>("id"))

    private val _state = MutableStateFlow<TaggingUiState?>(null)
    val state = _state.asStateFlow()
    val categories = db.categoryDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var previewJob: Job? = null
    private var statsJob: Job? = null
    private val condJobs = HashMap<String, Job>()
    private var samples: List<Pair<Long, String>> = emptyList()
    private var sampleTokens: List<List<String>> = emptyList()
    private var grouper = kr.opsalert.classifier.Grouper()

    init {
        viewModelScope.launch {
            val d = tagging.load(templateId) ?: return@launch
            samples = tagging.samples(templateId)
            grouper = monitor.grouper()
            sampleTokens = withContext(Dispatchers.Default) { samples.map { Masker.maskTokens(it.second) } }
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
                varDefs = d.varDefs,
                varConditions = d.varConditions,
            )
            // 아직 태깅하지 않은 유형은 단어 안에서 바뀌는 조각을 자동으로 찾아 둔다
            if (d.category.id == CategoryEntity.UNCLASSIFIED_ID) inferParts(onlyWildcards = true) else refreshAll()
        }
    }

    private fun refreshAll() {
        refreshPreview()
        refreshStats()
        _state.value?.varConditions?.keys?.forEach { refreshCondPreview(it) }
    }

    /** 단어 i 를 새 패턴 토큰으로 (조각 고르기 결과) */
    fun setToken(i: Int, token: String) {
        _state.update { s ->
            s ?: return@update null
            val tokens = s.tokens.toMutableList().also { it[i] = token }
            s.copy(tokens = tokens, previewExtra = null, varDefs = resuggest(s, Masker.join(tokens)))
        }
        refreshAll()
    }

    /**
     * 자동 추정: 이 유형 문자들의 같은 자리 값을 비교해 바뀌는 조각만 <*> 로.
     * onlyWildcards = 이미 <*> 인 단어만 다듬는다 (처음 열 때).
     */
    fun inferParts(onlyWildcards: Boolean = false) {
        _state.update { s ->
            s ?: return@update null
            var changed = 0
            val tokens = s.tokens.mapIndexed { i, tok ->
                val values = sampleTokens.filter { it.size == s.tokens.size }.map { it[i] }
                if (values.size < 2) return@mapIndexed tok
                if (onlyWildcards && tok != Masker.WILDCARD) return@mapIndexed tok
                // 처음 열 때는 좁히기만: 값이 한 가지뿐이면 (오래된 문자에 다른 값이 있을 수 있어) 그대로
                if (onlyWildcards && values.toSet().size < 2) return@mapIndexed tok
                if (!onlyWildcards && tok != Masker.WILDCARD && !TokenPattern.isPartial(tok) && values.all { it == tok }) return@mapIndexed tok
                val guess = TokenPattern.infer(values)
                // 예전 패턴보다 넓히지는 않는다 (고정 단어를 사용자가 남겨 둔 자리는 그대로)
                val next = if (tok != Masker.WILDCARD && !TokenPattern.isPartial(tok)) tok else guess
                if (next != tok) changed++
                next
            }
            s.copy(tokens = tokens, previewExtra = null, varDefs = resuggest(s, Masker.join(tokens)), inferred = changed)
        }
        refreshAll()
    }

    private fun refreshStats() {
        val s = _state.value ?: return
        statsJob?.cancel()
        statsJob = viewModelScope.launch {
            delay(150)
            val pattern = s.pattern
            val defs = s.varDefs
            val tokens = s.tokens
            val (stats, mismatch) = withContext(Dispatchers.Default) {
                VarInsight.summaries(pattern, defs, samples) to sampleTokens.count { !TemplateMatcher.exact(tokens, it) }
            }
            _state.update { it?.copy(varStats = stats, mismatch = mismatch) }
        }
    }

    private fun refreshCondPreview(name: String) {
        val s = _state.value ?: return
        val c = s.varConditions[name]
        condJobs[name]?.cancel()
        if (c == null || !c.active) {
            _state.update { it?.copy(varPreviews = it.varPreviews - name) }
            return
        }
        condJobs[name] = viewModelScope.launch {
            delay(300)
            val text = withContext(Dispatchers.Default) {
                VarInsight.preview(name, c, s.pattern, s.varDefs, samples, grouper)?.describe()
            }
            _state.update { st -> st?.copy(varPreviews = if (text == null) st.varPreviews - name else st.varPreviews + (name to text)) }
        }
    }

    /** 토큰을 눌러 변수(<*>)로 바꾸거나 되돌린다 */
    fun toggleToken(i: Int) {
        _state.update { s ->
            s ?: return@update null
            val cur = s.tokens[i]
            val next = when {
                cur == Masker.WILDCARD && s.original[i] != Masker.WILDCARD -> s.original[i]
                cur == Masker.WILDCARD || TokenPattern.isPartial(cur) -> s.exampleTokens?.get(i)?.takeIf { it != cur } ?: return@update s
                else -> Masker.WILDCARD
            }
            val tokens = s.tokens.toMutableList().also { it[i] = next }
            s.copy(tokens = tokens, previewExtra = null, varDefs = resuggest(s, Masker.join(tokens)))
        }
        refreshAll()
    }

    /** 패턴이 바뀌면 변수를 다시 추천하되, 같은 자리의 이름·대상 구분은 유지 */
    private fun resuggest(s: TaggingUiState, pattern: String): List<VarDef> {
        val ex = s.draft.examples.firstOrNull() ?: return emptyList()
        val old = s.varDefs.associateBy { it.slotKey }
        return tagging.suggestVars(pattern, ex, s.draft.category.name.takeIf { s.draft.category.id != CategoryEntity.UNCLASSIFIED_ID })
            .map { d -> old[d.slotKey]?.takeIf { it.type == d.type }?.let { d.copy(name = it.name, isKey = it.isKey) } ?: d }
    }

    fun renameVar(slotKey: String, name: String) = _state.update { st ->
        st ?: return@update null
        val clean = name.replace("|", "")
        val old = st.varDefs.firstOrNull { it.slotKey == slotKey }?.name
        val conds = st.varConditions[old]?.let { c -> st.varConditions - old!! + (clean to c) } ?: st.varConditions
        st.copy(varDefs = st.varDefs.map { if (it.slotKey == slotKey) it.copy(name = clean) else it }, varConditions = conds)
    }.also { refreshStats() }

    fun toggleVarKey(slotKey: String) {
        _state.update { st -> st?.copy(varDefs = st.varDefs.map { if (it.slotKey == slotKey) it.copy(isKey = !it.isKey) else it }) }
        refreshStats()
        _state.value?.varConditions?.keys?.forEach { refreshCondPreview(it) }
    }

    fun setVarCondition(name: String, c: VarCondition) {
        _state.update { st -> st?.copy(varConditions = st.varConditions + (name to c)) }
        refreshCondPreview(name)
    }

    /** 추천 카테고리 고르기: 같은 이름 카테고리가 있으면 그것, 없으면 새로 (추천 기본 등급) */
    fun applyHint(h: CategoryHints.Hint) {
        val existing = categories.value.firstOrNull { it.name == h.name }
        setCategory(existing?.let { CategoryChoice.Existing(it.id) } ?: CategoryChoice.New(h.name, h.defaultLevel))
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
                    varDefs = s.varDefs.map { it.copy(name = it.name.trim().ifEmpty { it.code }) },
                    varConditions = s.varConditions,
                ),
            )
            _state.update { it?.copy(saving = false, result = result) }
        }
    }
}
