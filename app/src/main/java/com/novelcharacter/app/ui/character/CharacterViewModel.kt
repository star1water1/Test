package com.novelcharacter.app.ui.character

import android.app.Application
import com.novelcharacter.app.ai.FieldSuggestionReviewState
import com.novelcharacter.app.ai.NarrativeReviewState
import com.novelcharacter.app.ai.NarrativeFieldAiWriter
import com.novelcharacter.app.ai.CharacterFieldAiSuggester
import com.novelcharacter.app.ui.common.ReviewSlot
import com.novelcharacter.app.ui.common.ReviewLiveData
import androidx.lifecycle.*
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.util.FactionStanding
import com.novelcharacter.app.util.OpResult
import com.novelcharacter.app.util.reportResult
import com.novelcharacter.app.util.toastAndLogResult
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.EventFieldValueMerge
import com.novelcharacter.app.data.repository.NameBankLinkOutcome
import com.novelcharacter.app.util.EpochMemo
import com.novelcharacter.app.util.FieldFilterHelper
import com.novelcharacter.app.util.PresetLimit
import com.novelcharacter.app.util.PresetNameConflict
import com.novelcharacter.app.util.DuelAiContext
import com.novelcharacter.app.util.DuelImageBasisPrefs
import com.novelcharacter.app.util.DuelScoreIndex
import com.novelcharacter.app.util.RepresentativeWeighting
import com.novelcharacter.app.util.FieldValueSorter
import com.novelcharacter.app.util.FormulaEvaluator
import com.novelcharacter.app.util.SortComparators
import com.novelcharacter.app.util.SqlInChunks
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterListPreset
import com.novelcharacter.app.data.model.CharacterQuote
import com.novelcharacter.app.data.model.DuelAxis
import com.novelcharacter.app.data.model.FieldFilter
import com.novelcharacter.app.data.model.StructuredInputConfig
import com.google.gson.Gson
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.novelcharacter.app.data.model.CharacterRelationship
import com.novelcharacter.app.util.RelationshipLabels
import com.novelcharacter.app.data.model.CharacterRelationshipChange
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.CharacterTag
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.model.RecentActivity
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.SemanticRole
import com.novelcharacter.app.data.model.BirthdayCharacterItem
import com.novelcharacter.app.util.BirthdayHelper
import com.novelcharacter.app.ui.timeline.EventEditDialogFragment.ShiftDirection
import com.novelcharacter.app.util.SemanticFieldSyncHelper
import com.novelcharacter.app.util.StandardYearSyncHelper
import android.util.Log
import androidx.room.InvalidationTracker
import androidx.room.withTransaction
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.util.stringOr
import com.novelcharacter.app.data.repository.AgeLinkageConflict

/** 캐릭터 목록 정렬 사양. [kind]는 CharacterListPreset.SORT_* 상수. */
data class CharacterSort(
    val kind: String = CharacterListPreset.SORT_MANUAL,
    val fieldKey: String? = null,
    val ascending: Boolean = true,
    val bodySizePartIndex: Int? = null,
    /**
     * `kind == SORT_DUEL`일 때 대상 대결 축의 **코드**(B-117).
     * id가 아닌 이유는 [CharacterListPreset.sortDuelAxisCode]에 적혀 있다(R-1).
     */
    val duelAxisCode: String? = null
)

/** 정렬 UI가 제시할 대결 축(B-117). 세계관 이름을 함께 드는 것은 축 이름이 세계관마다 겹치기 때문이다. */
data class SortableDuelAxis(
    val code: String,
    val name: String,
    val universeName: String,
    val matches: Int
)

/** 정렬 UI가 제시할 정렬 가능 필드(세계관 간 (key,type) 병합 결과). */
data class SortableField(
    val key: String,
    val name: String,
    /**
     * **글자가 아니라 타입을 담는다** (B-55 · R-52) — 이 모델은 저장되지도 직렬화되지도 않고
     * 정렬 UI가 묻는 것은 타입 분기뿐이라, 좁히는 자리를 만드는 쪽이 화면보다 낫다.
     *
     * **병합 키는 여전히 글자를 쓴다**([getSortableFields]) — 서로 다른 미지의 타입 둘이
     * 똑같이 `null`이 되어 한 줄로 접히면 안 되기 때문이다(R-52의 예외 ②와 같은 이유).
     */
    val fieldType: FieldType?,
    val bodySizePartLabels: List<String> = emptyList()
)

class CharacterViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as NovelCharacterApp
    private val characterRepository = app.characterRepository
    private val duelRepository = app.duelRepository
    private val novelRepository = app.novelRepository
    private val timelineRepository = app.timelineRepository
    private val universeRepository = app.universeRepository
    private val recentActivityDao = app.recentActivityDao
    private val semanticSyncHelper = SemanticFieldSyncHelper(characterRepository, universeRepository, novelRepository)

    /**
     * 저장 전 검증 관문 — **구현은 저장소 계층이 든다**
     * ([com.novelcharacter.app.data.repository.CharacterFormGates]).
     *
     * 아래 `detectAgeLinkageConflict` · `findRestrictedViolations` 묶음은 이 객체에 위임하는
     * 껍데기다. 꺼낸 근거는 그 클래스의 KDoc에 있다 — PC 동반 편집이 두 번째 편집 창구를
     * 열면서 같은 판정이 화면 없이도 필요해졌고, 복붙하면 *"앱에서는 걸리는데 PC에서는
     * 통과하는"* 자리가 생긴다(R-46).
     */
    private val formGates by lazy {
        com.novelcharacter.app.data.repository.CharacterFormGates(
            app.database, characterRepository, universeRepository, novelRepository,
            app.fieldValueLibraryRepository
        )
    }

    /**
     * 폼이 그릴 필드 목록의 단일 소스 — **구현은 저장소 계층이 든다**
     * ([com.novelcharacter.app.data.repository.CharacterFormFields], R-33).
     * 아래 `getGlobalFieldsList` · `fieldsForNovel`은 이 객체에 위임하는 껍데기다.
     */
    private val formFields by lazy {
        com.novelcharacter.app.data.repository.CharacterFormFields(
            universeRepository, app.defaultFieldTemplateRepository
        )
    }

    /**
     * 출생·사망 사건 → 상태변화·필드 동기화의 **단일 소스** — 연표 탭과 같은 클래스다
     * (종전에는 이 화면과 `TimelineViewModel`에 글자까지 같은 루프가 두 벌 있었다).
     */
    private val eventStateSync = com.novelcharacter.app.util.EventStateChangeSync(
        timelineRepository, characterRepository, novelRepository, universeRepository,
        semanticSyncHelper, logTag = "CharacterViewModel"
    )

    val allCharacters: LiveData<List<Character>> = characterRepository.allCharacters
    val allNovels: LiveData<List<Novel>> = novelRepository.allNovels

    // 데이터 처리 결과 알림 채널 (관계·관계변화·상태변화·삭제 결과 통보)
    private val _result = MutableLiveData<OpResult?>()
    val result: LiveData<OpResult?> = _result
    fun clearResult() { _result.value = null }

    /**
     * **저장 진행 중** — 연타 빗장이 뷰가 아니라 여기 산다 (R-65).
     *
     * 종전에는 [CharacterSaveCoordinator]의 필드였는데 그 객체는 호스트의 `onViewCreated`에서
     * **매번 새로 만들어진다.** 즉 회전 한 번에 빗장이 `false`로 되살아나고 저장 버튼도
     * 레이아웃 기본값(켜짐)으로 돌아왔다 — 그런데 **쓰기 사슬은 `inViewModelScope`라 회전을
     * 넘겨 계속 돈다.** 창이 열려 있는 구간이 특히 길다(중복 이름 창은 사용자 응답을 기다린다).
     * 그 사이 두 번째 저장이 들어가면 신규 캐릭터는 `id = 0`으로 조립되므로 **두 번째 행**이
     * 생긴다. 뷰모델은 회전을 넘겨 살아남으므로 여기 두면 빗장도 함께 넘어간다
     * (`NameSuggestViewModel._depositing`이 같은 사유로 쓰는 배선이다).
     */
    private val _saving = MutableLiveData(false)
    val saving: LiveData<Boolean> = _saving

    /** [CharacterSaveCoordinator]만 부른다 — 빗장의 주인은 그쪽 한 자리다. */
    fun setSaving(value: Boolean) {
        if (value || (!formWrite.isRunning && formWrite.result.value == null)) _saving.value = value
    }

    data class FormSaveReceipt(
        val characterId: Long,
        val imageDeletes: Pair<Int, Int>?,
        val preservedFields: Int = 0,
        val keptGlobalFields: Int = 0
    )

    private val formSaver by lazy {
        com.novelcharacter.app.data.repository.CharacterFormSaver(app.database, characterRepository, universeRepository, novelRepository)
    }
    suspend fun persistForm(character: Character, values: List<CharacterFieldValue>, tags: List<String>,
        coveredIds: Set<Long>, updating: Boolean, crossUniverseId: Long?, leavingUniverse: Boolean,
        colorNames: Map<Long, Map<String, String>> = emptyMap(),
        ownerColors: List<com.novelcharacter.app.util.color.OwnerColorEdits.Edit> = emptyList()) =
        formSaver.save(character, values, tags, coveredIds, updating, crossUniverseId, leavingUniverse, colorNames, ownerColors)

    private val formWrite: com.novelcharacter.app.util.RetainedWrite<FormSaveReceipt> =
        com.novelcharacter.app.util.RetainedWrite(viewModelScope) { running ->
            _saving.value = running || formWrite.result.value != null
        }
    val formSaveResult = formWrite.result.asLiveData()
    fun consumeFormSaveResult(): Result<FormSaveReceipt>? = formWrite.consume().also {
        if (it != null) _saving.value = formWrite.isRunning
    }
    fun startFormSave(block: suspend () -> FormSaveReceipt) = formWrite.start(block)

    private val _currentNovelId = MutableLiveData<Long?>()

    // ===== 다가오는 생일 (반응형: DB 변경 시 자동 갱신) =====
    private val birthChangesLive: LiveData<List<CharacterStateChange>> =
        app.database.characterStateChangeDao().observeChangesWithDate(CharacterStateChange.KEY_BIRTH)

    private val _birthdayTrigger = MediatorLiveData<Unit>().apply {
        addSource(birthChangesLive) { value = Unit }
        addSource(_currentNovelId) { value = Unit }
    }

    val upcomingBirthdays: LiveData<List<BirthdayCharacterItem>> = _birthdayTrigger.switchMap {
        liveData {
            val changes = birthChangesLive.value ?: emptyList()
            val upcoming = BirthdayHelper.filterUpcoming(changes)
            if (upcoming.isEmpty()) {
                emit(emptyList())
                return@liveData
            }
            val charIds = upcoming.map { it.characterId }
            val characters = characterRepository.getCharactersByIds(charIds)
            val charMap = characters.associateBy { it.id }

            val novelId = _currentNovelId.value
            val items = upcoming.mapNotNull { b ->
                val char = charMap[b.characterId] ?: return@mapNotNull null
                // 작품 필터 적용
                if (novelId != null && novelId != -1L && char.novelId != novelId) return@mapNotNull null
                BirthdayCharacterItem(
                    character = char,
                    birthMonth = b.birthMonth,
                    birthDay = b.birthDay,
                    daysUntil = b.daysUntil
                )
            }
            emit(items)
        }
    }

    val filteredCharacters: LiveData<List<Character>> = _currentNovelId.switchMap { novelId ->
        if (novelId == null || novelId == -1L) {
            characterRepository.allCharacters
        } else {
            characterRepository.getCharactersByNovel(novelId)
        }
    }

    private val _searchQuery = MutableLiveData("")
    private val _searchTrigger = MediatorLiveData<Unit>().apply {
        addSource(_searchQuery) { value = Unit }
        addSource(_currentNovelId) { value = Unit }
    }

    /** 작품 스코프 + 텍스트 검색만 적용한 기반 목록 (필터·정렬 이전 단계). */
    private val baseCharacters: LiveData<List<Character>> = _searchTrigger.switchMap {
        val query = _searchQuery.value
        if (query.isNullOrBlank()) {
            filteredCharacters
        } else {
            val novelId = _currentNovelId.value
            if (novelId == null || novelId == -1L) {
                characterRepository.searchCharacters(query)
            } else {
                characterRepository.searchCharacters(query).map { characters ->
                    characters.filter { it.novelId == novelId }
                }
            }
        }
    }

    // ===== 필터 / 정렬 상태 (SharedPreferences 영속) =====
    private val prefs = app.getSharedPreferences("character_list_ui", android.content.Context.MODE_PRIVATE)
    private val gson = Gson()

    private val _sortSpec = MutableLiveData(loadSavedSort())
    val sortSpec: LiveData<CharacterSort> = _sortSpec
    private val _fieldFilters = MutableLiveData(loadSavedFieldFilters())
    val fieldFilters: LiveData<List<FieldFilter>> = _fieldFilters
    private val _tagFilters = MutableLiveData(loadSavedTagFilters())
    val tagFilters: LiveData<Set<String>> = _tagFilters
    // 작품 필터 차원 — 전역 목록에서 작품(novelId)으로 거른다. 내비게이션 스코프(_currentNovelId)와 별개.
    private val _novelFilters = MutableLiveData(loadSavedNovelFilters())
    val novelFilters: LiveData<Set<Long>> = _novelFilters

    // ===== 재계산 캐시 무효화 (Room 테이블 변경 관측) =====
    // baseCharacters는 characters 테이블 LiveData만 관측하므로 필드값/태그/필드정의 편집을 감지하지 못한다
    // (예: saveAllFieldValues는 characters 로우를 건드리지 않음). 아래 에폭은 해당 테이블 변경을 관측해
    //  (1) 메모 캐시가 stale해지는 것을 막고 (2) 편집이 목록에 즉시 반영되도록 recompute를 재트리거한다.
    //  characters 변경/삭제·핀·재정렬은 baseCharacters가 이미 커버하므로 여기서 관측하지 않는다.
    private val fieldValueEpoch = AtomicInteger(0)  // character_field_values
    private val tagEpoch = AtomicInteger(0)         // character_tags
    private val structEpoch = AtomicInteger(0)      // field_definitions / novels / universes (필드정의·작품→세계관 귀속)
    /**
     * duel_matches / duel_axes / duel_counter_verdicts (B-117).
     *
     * **판 하나를 누르면 점수 전체가 다시 정해진다** — BT는 결과 집합의 함수라 한 판이
     * 늘어도 모든 참가자의 강함이 움직인다. 그래서 이 에폭은 *바뀐 캐릭터*가 아니라
     * **정렬 키 캐시 전체**를 버리게 한다(부분 갱신이 성립하지 않는 축이다).
     */
    private val duelEpoch = AtomicInteger(0)

    /** 테이블 변경을 메인 스레드로 옮겨 recompute를 재트리거하는 토큰(onInvalidated가 오프메인이므로 postValue). */
    private val _tableInvalidation = MutableLiveData<Unit>()

    private val invalidationObserver = object : InvalidationTracker.Observer(
        "character_field_values", "character_tags", "field_definitions", "novels", "universes",
        "field_value_entries", "duel_matches", "duel_axes", "duel_counter_verdicts",
        "character_color_overrides"
    ) {
        // Room 쿼리 실행자(오프메인)에서 호출된다. 에폭 bump는 원자적이라 즉시 안전, 재계산은 postValue로 메인 위임.
        override fun onInvalidated(tables: Set<String>) {
            val fieldDefChanged = "field_definitions" in tables
            // field_definitions 삭제는 FK 캐스케이드로 character_field_values를 지우지만 recursive_triggers=OFF라
            // 자식 테이블 무효화 트리거가 안 울린다 → 필드필터·정렬키 캐시가 stale되지 않게 fieldValueEpoch도 함께 올린다.
            // field_value_entries: 별칭 추가/병합은 값 테이블 변경 없이 exact 필터 결과를 바꾼다 (검토 A15).
            // character_color_overrides: 캐릭터의 색은 값 글자를 그대로 두고 색만 바꾼다 — 색 필터·색 정렬·
            // 카드 색 점이 모두 이 에폭을 따르므로 함께 올린다(설계 color_owner_override 5-1).
            if ("character_field_values" in tables || fieldDefChanged ||
                "field_value_entries" in tables || "character_color_overrides" in tables) fieldValueEpoch.incrementAndGet()
            if ("character_tags" in tables) tagEpoch.incrementAndGet()
            if (fieldDefChanged || "novels" in tables || "universes" in tables) structEpoch.incrementAndGet()
            // 대결: 판·축·처분 셋 중 어느 것이 바뀌어도 점수가 통째로 다시 정해진다(위 duelEpoch 주석).
            if ("duel_matches" in tables || "duel_axes" in tables ||
                "duel_counter_verdicts" in tables) duelEpoch.incrementAndGet()
            _tableInvalidation.postValue(Unit)  // listTrigger → recompute()의 120ms 디바운스가 버스트를 흡수
        }
    }

    init {
        app.database.invalidationTracker.addObserver(invalidationObserver)
    }

    // 필드 필터 → 매칭 캐릭터 id 집합. (필터 리스트, character_field_values 에폭) 동일 시 재조회 없이 재사용.
    private val fieldFilterMemo = EpochMemo<List<FieldFilter>, Set<Long>> { filters ->
        FieldFilterHelper.applyFieldFilters(
            app.database.characterFieldValueDao(), app.database.fieldDefinitionDao(),
            app.database.fieldValueEntryDao(), filters, app.database.characterColorOverrideDao()
        ) { withContext(Dispatchers.IO) { runCatching { app.colorPackRepository.dictionary }.getOrNull() } }
    }
    // 태그 필터 → 매칭 캐릭터 id 집합(OR). 타깃 쿼리 사용(전체 스캔 제거). (태그 집합, character_tags 에폭) 키.
    private val tagFilterMemo = EpochMemo<Set<String>, Set<Long>> { tags ->
        val result = HashSet<Long>()
        // 통로를 지난다 — SQLite IN(...) 변수 상한 방어(R-54 · 저장소 공통).
        SqlInChunks.each(tags) { chunk ->
            result.addAll(app.database.characterTagDao().getCharacterIdsByTags(chunk))
        }
        result
    }

    private val listTrigger = MediatorLiveData<Unit>().apply {
        addSource(baseCharacters) { value = Unit }
        addSource(_sortSpec) { value = Unit }
        addSource(_fieldFilters) { value = Unit }
        addSource(_tagFilters) { value = Unit }
        addSource(_novelFilters) { value = Unit }
        addSource(_tableInvalidation) { value = Unit }  // DB 필드값/태그/필드정의 변경 → 재계산
    }

    private var computeJob: Job? = null

    private val _searchResults = MediatorLiveData<List<Character>>().apply {
        addSource(listTrigger) { recompute() }
    }
    /** 최종 목록: 작품 스코프 + 검색 + 필터 + 정렬. Fragment가 관측한다. */
    val searchResults: LiveData<List<Character>> = _searchResults

    /** 필터/정렬 재계산 — 디바운스 후 백그라운드에서 필터·정렬을 적용해 emit. */
    private fun recompute() {
        computeJob?.cancel()
        computeJob = viewModelScope.launch {
            delay(120) // 연속 변경 시 마지막 상태만 계산
            val base = baseCharacters.value ?: emptyList()
            val filters = _fieldFilters.value ?: emptyList()
            val tags = _tagFilters.value ?: emptySet()
            val novelIds = effectiveNovelFilters()
            val sort = _sortSpec.value ?: CharacterSort()
            val result = withContext(Dispatchers.Default) {
                applyFiltersAndSort(base, filters, tags, novelIds, sort)
            }
            _searchResults.value = result
        }
    }

    override fun onCleared() {
        super.onCleared()
        // InvalidationTracker는 옵저버를 강한 참조로 보관하고 AppDatabase는 프로세스 싱글턴 → 반드시 해제(누수 방지).
        app.database.invalidationTracker.removeObserver(invalidationObserver)
        computeJob?.cancel()
    }

    fun setNovelFilter(novelId: Long?) {
        _currentNovelId.value = novelId
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    /** 현재 검색어 반환 (배치 작업 후 갱신 트리거용) */
    fun getSearchQuery(): String = _searchQuery.value ?: ""

    /** LiveData 강제 재평가 트리거 (배치 작업 후 리스트 갱신용) */
    fun refreshList() {
        _searchQuery.value = _searchQuery.value
    }

    // ===== 필터 / 정렬 세터 =====

    fun setSortSpec(sort: CharacterSort) {
        _sortSpec.value = sort
        saveSort(sort)
    }

    fun setFieldFilters(filters: List<FieldFilter>) {
        _fieldFilters.value = filters
        prefs.edit().putString("field_filters_json", FieldFilterHelper.filtersToJson(filters)).apply()
    }

    fun addFieldFilter(filter: FieldFilter) {
        val cur = _fieldFilters.value?.toMutableList() ?: mutableListOf()
        cur.removeAll { FieldFilterHelper.sameTarget(it, filter) }  // 같은 대상 기존 필터 교체(키가 정본 — B-11)
        cur.add(filter)
        setFieldFilters(cur)
    }

    data class ColorDot(val fieldName: String, val value: com.novelcharacter.app.util.color.ColorValue)

    suspend fun colorCardDots(characters: List<Character>): Map<Long, List<ColorDot>> = withContext(Dispatchers.IO) {
        if (characters.isEmpty()) return@withContext emptyMap()
        val fields = app.database.fieldDefinitionDao().getAllFieldsList().filter { field ->
            field.fieldType == FieldType.COLOR && com.novelcharacter.app.data.model.CardDisplayConfig.fromConfig(field.config).show
        }.sortedBy { it.displayOrder }.associateBy { it.id }
        if (fields.isEmpty()) return@withContext emptyMap()
        val catalog = runCatching { app.colorPackRepository.dictionary }.getOrNull()
        val names = app.fieldValueLibraryRepository.entriesForFields(fields.keys)
            .mapValues { (_, entries) -> com.novelcharacter.app.util.color.ColorNames.owned(entries) }
        val ids = characters.map { it.id }
        val entries = characterRepository.getValuesForCharacters(ids)
            .filter { it.fieldDefinitionId in fields }.groupBy { it.characterId }
        // 캐릭터의 색 짝이 먼저다(설계 color_owner_override 5장) — 목록 전체를 한 번에 읽는다.
        val owned = app.fieldValueLibraryRepository.characterColorOverrides(ids)
        entries.mapValues { (_, rows) ->
            rows.sortedBy { fields.getValue(it.fieldDefinitionId).displayOrder }.mapNotNull { row ->
                val field = fields.getValue(row.fieldDefinitionId)
                val mode = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(field.config).mode
                val resolution = com.novelcharacter.app.util.color.ColorResolution.of(
                    mode, owned[row.characterId to field.id].orEmpty()
                ) { label ->
                    names[field.id]?.get(com.novelcharacter.app.util.color.ColorNames.key(label)) ?: catalog?.named(label)?.entry?.rgb
                }
                val token = com.novelcharacter.app.util.color.ColorValue.parseList(row.value, mode).firstNotNullOfOrNull { t ->
                    resolution.resolve(t).takeUnless { it is com.novelcharacter.app.util.color.ColorValue.Unreadable }
                }
                token?.let { ColorDot(field.name, it) }
            }.take(com.novelcharacter.app.data.model.CardDisplayConfig.MAX_ON_CARD)
        }
    }

    fun removeFieldFilter(filter: FieldFilter) {
        setFieldFilters((_fieldFilters.value ?: emptyList()).filterNot { FieldFilterHelper.sameTarget(it, filter) })
    }

    fun setTagFilters(tags: Set<String>) {
        _tagFilters.value = tags
        prefs.edit().putString("tag_filters_json", gson.toJson(tags.toList())).apply()
    }

    fun setNovelFilters(novels: Set<Long>) {
        _novelFilters.value = novels
        prefs.edit().putString("novel_filters_json", gson.toJson(novels.toList())).apply()
    }

    /**
     * 실제 적용되는 작품 필터. 작품 필터는 설계상 **전역 목록 전용** 차원이므로, 이미 한 작품에 스코프된
     * 화면(_currentNovelId != -1)에선 무시한다. 이 가드가 없으면 전역에서 [A]로 필터한 상태로 작품 B 화면에
     * 들어갔을 때 `B in [A]`=false로 목록이 통째로 비고, 스코프 화면은 작품 섹션을 숨겨 필터를 끌 수도 없다.
     * 프리셋 적용 경로도 _novelFilters를 거쳐 recompute로 흐르므로 이 한 곳에서 함께 차단된다.
     */
    private fun effectiveNovelFilters(): Set<Long> {
        val scope = _currentNovelId.value
        val scoped = scope != null && scope != -1L
        return if (scoped) emptySet() else (_novelFilters.value ?: emptySet())
    }

    fun clearAllFilters() {
        setFieldFilters(emptyList())
        setTagFilters(emptySet())
        setNovelFilters(emptySet())
    }

    fun hasActiveFilters(): Boolean =
        !_fieldFilters.value.isNullOrEmpty() || !_tagFilters.value.isNullOrEmpty() ||
            effectiveNovelFilters().isNotEmpty()

    // ===== 필터/정렬 적용 (백그라운드) =====

    // 메모 캐시(fieldFilterMemo·tagFilterMemo·fieldSortCache)는 공유 가변 상태다. recompute는 이전 job을
    // 취소 후 새 job을 띄우는데(cancel-then-relaunch), 취소된 job이 정지점에서 아직 안 풀린 사이 새 job이
    // 같은 캐시(HashMap)를 건드리면 Dispatchers.Default(멀티스레드)에서 경쟁이 생긴다. 이 Mutex로 캐시 접근을
    // 직렬화한다. (락 보유 중 취소되면 다음 정지점에서 CancellationException → withLock이 락 해제, 데드락 없음.)
    private val cacheMutex = Mutex()

    private suspend fun applyFiltersAndSort(
        base: List<Character>,
        filters: List<FieldFilter>,
        tags: Set<String>,
        novelIds: Set<Long>,
        sort: CharacterSort
    ): List<Character> = cacheMutex.withLock {
        var chars = base
        if (novelIds.isNotEmpty()) {
            // 작품 필터(OR) — 선택 작품 중 하나에 속한 캐릭터. 전역 목록에서만 유의미하며 삭제된 id는 무해.
            // NO_NOVEL_ID sentinel은 "작품 미배정"(novelId null) 캐릭터를 선택한다.
            chars = chars.filter {
                com.novelcharacter.app.util.UnassignedFilter.matchesNovel(it.novelId, novelIds)
            }
        }
        if (filters.isNotEmpty()) {
            // 필드 필터 id셋: (필터, character_field_values 에폭) 캐시 — 검색어/정렬만 바뀌면 재조회 없음.
            // stale 잔여 id(삭제 캐릭터 등)는 살아있는 base와의 교집합으로 무해.
            val ids = fieldFilterMemo.get(filters, fieldValueEpoch.get())
            chars = chars.filter { it.id in ids }
        }
        if (tags.isNotEmpty()) {
            // 태그 필터(OR): (태그, character_tags 에폭) 캐시 + 타깃 쿼리(전체 스캔 제거).
            val taggedIds = tagFilterMemo.get(tags, tagEpoch.get())
            chars = chars.filter { it.id in taggedIds }
        }
        sortCharacters(chars, sort)
    }

    private suspend fun sortCharacters(chars: List<Character>, sort: CharacterSort): List<Character> {
        return when (sort.kind) {
            CharacterListPreset.SORT_NAME ->
                chars.sortedWithDir(sort.ascending) { it.name.lowercase() }
            CharacterListPreset.SORT_CREATED ->
                chars.sortedWithDir(sort.ascending) { it.createdAt }
            CharacterListPreset.SORT_RECENT ->
                chars.sortedWithDir(sort.ascending) { it.updatedAt }
            CharacterListPreset.SORT_FIELD ->
                sortByField(chars, sort.fieldKey, sort.ascending, sort.bodySizePartIndex)
            CharacterListPreset.SORT_DUEL ->
                sortByDuel(chars, sort.duelAxisCode, sort.ascending)
            else ->
                // SORT_MANUAL: 핀 최상단 + displayOrder + 이름 (검색 결과도 동일 순서로 정규화)
                chars.sortedWith(
                    compareByDescending<Character> { it.isPinned }
                        .thenBy { it.displayOrder }
                        .thenBy { it.name.lowercase() }
                )
        }
    }

    private fun <R : Comparable<R>> List<Character>.sortedWithDir(
        ascending: Boolean, selector: (Character) -> R
    ): List<Character> = if (ascending) sortedBy(selector) else sortedByDescending(selector)

    /**
     * 커스텀 필드값 정렬. 값 없음/파싱불가는 방향과 무관하게 최후순.
     *
     * 정렬키(DB 조회 + CALCULATED 수식 평가)는 per-id로 [fieldSortCache]에 증분 저장한다. 정체성 키
     * =(fieldKey, partIndex, 작품 스코프, character_field_values 에폭, structEpoch)가 같으면 방향 반전·
     * 검색어·필터 변경에서 키를 재사용(재조회·재평가 0). 후보 중 캐시에 없는 **살아있는 id**는 그 자리에서
     * 계산해 채우므로(도메인 완전성), 검색 해제·필터 제거·스코프 확대·복원으로 보이는 집합이 커져도 새 id가
     * null 키로 최후순에 처박히지 않는다.
     */
    private suspend fun sortByField(
        chars: List<Character>, fieldKey: String?, ascending: Boolean, partIndex: Int?
    ): List<Character> {
        if (fieldKey == null || chars.isEmpty()) return chars

        val scopeSig = _currentNovelId.value ?: -1L
        val fvE = fieldValueEpoch.get()
        val stE = structEpoch.get()

        var cache = fieldSortCache
        if (cache == null || cache.fieldKey != fieldKey || cache.partIndex != partIndex ||
            cache.scopeSig != scopeSig || cache.fvEpoch != fvE || cache.structEpoch != stE
        ) {
            val fieldDefs = getCharacterFieldsForKey(fieldKey)
            if (fieldDefs.isEmpty()) { fieldSortCache = null; return chars }  // 정렬 필드 없음 → base 순서 유지
            val useNumeric = fieldDefs.values.any { FieldValueSorter.isNumericSortType(it.fieldType) }
            val allCalc = fieldDefs.values.all { it.fieldType == FieldType.CALCULATED }
            cache = FieldSortKeyCache(fieldKey, partIndex, scopeSig, fvE, stE, useNumeric, allCalc, fieldDefs)
            fieldSortCache = cache
        }

        // 캐시에 없는 후보 id만 계산(증분). 값 없음은 null로 명시 저장하고 computed에 등록 → 재계산 방지·null 구분.
        // allCalc 키는 c.novelId→세계관→수식에 의존한다. 필드값을 안 건드리는 작품 변경(미배정/무세계관 작품으로의
        // 일괄 이동)은 fvEpoch를 올리지 않으므로, 캐시 계산 시점과 novelId가 달라진 id도 재계산 대상에 포함한다.
        val missing = chars.filter { c ->
            c.id !in cache.computed || (cache.allCalc && cache.novelIdAtCompute[c.id] != c.novelId)
        }
        if (missing.isNotEmpty()) {
            if (cache.useNumeric) {
                val km: Map<Long, Double?> =
                    if (cache.allCalc) computeCalculatedValues(missing, fieldKey)
                    else computeStoredNumeric(missing, cache.fieldDefs, partIndex)
                for (c in missing) {
                    cache.numeric[c.id] = km[c.id]
                    if (cache.allCalc) cache.novelIdAtCompute[c.id] = c.novelId
                    cache.computed.add(c.id)
                }
            } else {
                val stored = characterRepository.getValuesForCharacters(missing.map { it.id })
                    .filter { it.fieldDefinitionId in cache.fieldDefs.keys }
                    .associateBy { it.characterId }
                val colorIds = cache.fieldDefs.values.filter { it.fieldType == FieldType.COLOR }.map { it.id }
                val palette = if (colorIds.isEmpty()) null else withContext(Dispatchers.IO) {
                    runCatching { app.colorPackRepository.dictionary }.getOrNull()
                }
                val named = if (colorIds.isEmpty()) emptyMap() else app.fieldValueLibraryRepository.entriesForFields(colorIds)
                    .mapValues { (_, entries) -> com.novelcharacter.app.util.color.ColorNames.owned(entries) }
                val owned = if (colorIds.isEmpty()) emptyMap()
                    else app.fieldValueLibraryRepository.characterColorOverrides(missing.map { it.id })
                for (c in missing) {
                    val fv = stored[c.id]
                    val ownerFd = fv?.let { cache.fieldDefs[it.fieldDefinitionId] }
                    cache.text[c.id] =
                        if (fv != null && ownerFd != null) FieldValueSorter.textValue(ownerFd, fv.value, owned[c.id to ownerFd.id].orEmpty()) { name ->
                            named[ownerFd.id]?.get(com.novelcharacter.app.util.color.ColorNames.key(name))
                                ?: palette?.named(name)?.entry?.rgb
                        } else null
                    cache.computed.add(c.id)
                }
            }
        }

        return if (cache.useNumeric) chars.sortedWith(nullsLastComparator(ascending) { cache.numeric[it.id] })
        else chars.sortedWith(nullsLastComparator(ascending) { cache.text[it.id] })
    }

    /**
     * 대결 점수 정렬 (B-117). 점수는 [DuelScoreIndex]가 낸 것을 그대로 쓴다 —
     * **순위표가 보이는 그 수**여야 두 화면이 같은 말을 한다.
     *
     * ## 적합은 **축 전체**로 돈다
     * 넘기는 참가자는 목록에 남은 캐릭터가 아니라 **그 축이 매달린 세계관의 캐릭터 전부**다.
     * BT는 결과 집합의 함수라 참가자를 빼면 점수가 달라지고, 좁힌 집합으로 적합하면
     * **검색어를 한 글자 칠 때마다 순위가 흔들린다.** 필터는 *무엇을 보는가*이지
     * *누가 겨뤘는가*가 아니다.
     *
     * ## 다시 적합하는 때
     * [duelEpoch]가 오를 때뿐이다(판·축·처분이 바뀐 때). 검색어·필터·방향 반전은 캐시를
     * 그대로 쓴다 — 필드 정렬 캐시와 같은 규칙이되, 이쪽은 **한 판이 전원의 점수를 움직이므로
     * 증분이 성립하지 않아 통째로 버린다.**
     */
    private suspend fun sortByDuel(
        chars: List<Character>, axisCode: String?, ascending: Boolean
    ): List<Character> {
        if (axisCode.isNullOrEmpty() || chars.isEmpty()) return chars

        val dE = duelEpoch.get()
        var cache = duelSortCache
        if (cache == null || cache.axisCode != axisCode || cache.duelEpoch != dE) {
            val axis = app.database.duelAxisDao().getByCode(axisCode)
            // 축이 사라졌다(지웠거나 다른 기기의 프리셋·엑셀이 들여온 코드다) → base 순서를
            // 지키되 **그 사실을 캐시에 남긴다.** 조용히 되돌리면 사용자는 정렬이 먹은 줄 알고,
            // 목록이 왜 안 바뀌는지 알 길이 없다(개발 의도 2번 — 말없이 버리지 않는다).
            if (axis == null || axis.isImageAxis) {
                duelSortCache = DuelSortCache(axisCode, dE, scores = null)
                return chars
            }
            val participants = characterRepository
                .getCharactersByUniverseList(axis.universeId).map { it.code }
            cache = DuelSortCache(axisCode, dE, duelRepository.scoresOf(axis, participants))
            duelSortCache = cache
        }

        val scores = cache.scores ?: return chars  // 축을 못 찾았다 — 위에서 캐시에 남겼다
        return DuelScoreIndex.sorted(
            chars, ascending, scores, { it.code }, { it.name }
        )
    }

    // ──────────────────────────────────────────────────────────────────────
    // 대표 이미지 추첨의 가중치 (B-104 소비처 ⓑ — 설계 13-5)
    // ──────────────────────────────────────────────────────────────────────

    private val _representativeWeights = MutableLiveData<Map<Long, RepresentativeWeighting.Weights>>(emptyMap())

    /** 캐릭터 id → 그 캐릭터의 추첨 무게표. 기준 축이 없으면 **언제까지나 빈 표**다. */
    val representativeWeights: LiveData<Map<Long, RepresentativeWeighting.Weights>> = _representativeWeights

    /** 마지막으로 계산한 (대결 에폭, 세기) — 같은 값이면 다시 계산하지 않는다. */
    @Volatile private var weightsStamp: Pair<Int, RepresentativeWeighting.Strength>? = null

    /**
     * 대표 추첨의 가중치를 채운다 — **화면 진입 때 부른다.**
     *
     * ## 왜 목록 방출이 아니라 진입인가
     * 무게가 바뀌면 같은 시드가 다른 그림을 고른다. 목록이 갱신될 때마다 다시 계산하면
     * 검색어 한 글자에 썸네일이 흔들리고, 그것이 B-103이 없앤 *"화면마다 다른 그림"*이다.
     * 진입 1회는 이미 시드를 새로 뽑는 자리라(`CharacterAdapter.refreshRandomImages`)
     * 그 한 번의 갱신에 얹으면 눈에 보이는 변화가 하나로 합쳐진다.
     *
     * ## 다시 계산하는 때
     * 대결 에폭이 올랐거나 세기 설정이 바뀌었을 때뿐이다. 그러지 않으면 탭을 오갈 때마다
     * 기준 축을 훑는다 — 정렬 캐시([duelSortCache])와 같은 규칙이다.
     *
     * **세기가 꺼져 있으면 질의조차 열지 않는다**(`RepresentativeWeighting.weights`가 어차피
     * null을 내므로, 훑고 나서 버리는 것은 순전한 낭비다).
     */
    fun loadRepresentativeWeights() {
        val strength = DuelImageBasisPrefs.strength(app)
        val stamp = duelEpoch.get() to strength
        if (weightsStamp == stamp) return
        viewModelScope.launch {
            val weights = withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (strength == RepresentativeWeighting.Strength.OFF) return@withContext emptyMap()
                runCatching {
                    val scan = duelRepository.basisImageScores()
                    val out = HashMap<Long, RepresentativeWeighting.Weights>(scan.byCharacter.size)
                    for ((characterId, entry) in scan.byCharacter) {
                        val w = RepresentativeWeighting.weights(entry.paths, entry.scoreByPath, strength)
                        if (w != null) out[characterId] = w
                    }
                    out
                }.getOrElse {
                    // 무게는 **있으면 좋은 것**이지 목록의 전제가 아니다 — 실패하면 균등으로
                    // 돌아가면 그만이라, 목록 전체를 못 그리게 만들지 않는다.
                    Log.e("CharacterViewModel", "Failed to load representative weights", it)
                    emptyMap()
                }
            }
            weightsStamp = stamp
            _representativeWeights.value = weights
        }
    }

    /**
     * 대결 점수 정렬 캐시. **증분이 없다** — 판 하나가 전원의 점수를 움직이기 때문이다.
     *
     * @property scores null이면 **축을 찾지 못했다**는 뜻이다(지웠거나 남의 기기 것이다).
     *   그 사실 자체를 캐시에 담는 것은 화면이 그것을 말해야 하기 때문이고, 담지 않으면
     *   *"아직 계산 전"*과 구별되지 않는다.
     */
    private class DuelSortCache(
        val axisCode: String,
        val duelEpoch: Int,
        val scores: DuelScoreIndex.AxisScores?
    )
    /**
     * **`@Volatile`인 것이 형제 캐시([fieldSortCache])와 다른 점이다.**
     *
     * 저쪽은 `cacheMutex` 안에서만 읽고 쓰므로 가시성이 자물쇠에 딸려 온다. 이쪽은
     * **쓰기는 자물쇠 안(백그라운드)이고 읽기는 화면(메인 스레드)의 [duelSortNotice]**라
     * 자물쇠를 공유하지 않는다 — 표시하려고 자물쇠를 잡으면 목록 계산이 끝날 때까지
     * 화면이 멈춘다. 표식 하나면 가시성이 서고, 이 값은 참조 하나라 짝이 갈릴 자리도 없다.
     */
    @Volatile private var duelSortCache: DuelSortCache? = null

    /**
     * 대결 정렬이 화면에 말해야 하는 것.
     *
     * **갈래가 둘인 것은 "정렬이 먹지 않았다"와 "먹었는데 몇 명이 빠졌다"가 다른 사실이기
     * 때문이다.** 앞은 고를 축을 바꾸라는 뜻이고 뒤는 판을 더 붙이라는 뜻이라, 한 문구로
     * 뭉치면 사용자가 무엇을 해야 할지 알 수 없다.
     */
    sealed interface DuelSortNotice {
        /** 축을 찾지 못했다 — 정렬이 먹지 않았고 목록은 기본 순서다. */
        object AxisMissing : DuelSortNotice
        /** 축은 찾았다. 점수가 없어 뒤로 간 인원과 점수에서 빠진 판을 말한다. */
        data class Scored(val scores: DuelScoreIndex.AxisScores) : DuelSortNotice
    }

    /**
     * 지금 정렬에 걸린 축이 함께 말해야 하는 것.
     * 정렬이 대결이 아니거나 아직 계산 전이면 null이다(화면이 고지 영역을 감춘다).
     */
    fun duelSortNotice(): DuelSortNotice? {
        val sort = _sortSpec.value ?: return null
        if (sort.kind != CharacterListPreset.SORT_DUEL) return null
        val cache = duelSortCache?.takeIf { it.axisCode == sort.duelAxisCode } ?: return null
        return cache.scores?.let { DuelSortNotice.Scored(it) } ?: DuelSortNotice.AxisMissing
    }

    /** 필드 정렬키 증분 캐시. 정체성(fieldKey/partIndex/scope/fv·struct 에폭)이 바뀌면 통째로 교체된다. */
    private class FieldSortKeyCache(
        val fieldKey: String,
        val partIndex: Int?,
        val scopeSig: Long,
        val fvEpoch: Int,
        val structEpoch: Int,
        val useNumeric: Boolean,
        val allCalc: Boolean,
        val fieldDefs: Map<Long, FieldDefinition>
    ) {
        val numeric = HashMap<Long, Double?>()
        val text = HashMap<Long, String?>()
        val computed = HashSet<Long>()
        /** allCalc 전용 — 각 id의 키를 계산할 때 쓴 novelId. 이후 novelId가 바뀌면 그 id만 재계산한다. */
        val novelIdAtCompute = HashMap<Long, Long?>()
    }
    private var fieldSortCache: FieldSortKeyCache? = null

    /** 값 있는 항목은 방향대로, null(값 없음)은 항상 뒤로. 동값은 이름 오름차순 안정화. (SortComparators 위임 — 테스트 가능) */
    private fun <R : Comparable<R>> nullsLastComparator(
        ascending: Boolean, selector: (Character) -> R?
    ): Comparator<Character> = SortComparators.nullsLast(ascending, { it.name.lowercase() }, selector)

    private suspend fun computeStoredNumeric(
        chars: List<Character>, fieldDefs: Map<Long, FieldDefinition>, partIndex: Int?
    ): Map<Long, Double?> {
        val stored = characterRepository.getValuesForCharacters(chars.map { it.id })
            .filter { it.fieldDefinitionId in fieldDefs.keys }
            .associateBy { it.characterId }
        return chars.associate { c ->
            val fv = stored[c.id]
            val ownerFd = fv?.let { fieldDefs[it.fieldDefinitionId] }
            c.id to (if (fv != null && ownerFd != null) FieldValueSorter.numericValue(ownerFd, fv.value, partIndex) else null)
        }
    }

    /** CALCULATED 필드: 캐릭터별 세계관 필드맵으로 라이브 평가(ExcelExporter/Stats와 동일 방식). */
    private suspend fun computeCalculatedValues(chars: List<Character>, fieldKey: String): Map<Long, Double?> {
        val valuesByChar = characterRepository.getValuesForCharacters(chars.map { it.id }).groupBy { it.characterId }
        val universeFieldsCache = mutableMapOf<Long, List<FieldDefinition>>()
        val novelUniverseCache = mutableMapOf<Long, Long?>()
        val result = mutableMapOf<Long, Double?>()
        for (c in chars) {
            val novelId = c.novelId
            val uid = if (novelId == null) null
                else novelUniverseCache.getOrPut(novelId) { novelRepository.getNovelById(novelId)?.universeId }
            if (uid == null) { result[c.id] = null; continue }
            val uFields = universeFieldsCache.getOrPut(uid) { universeRepository.getFieldsByUniverseList(uid) }
            val calcFd = uFields.firstOrNull { it.key == fieldKey && it.fieldType == FieldType.CALCULATED }
            if (calcFd == null) { result[c.id] = null; continue }
            val formula = try { org.json.JSONObject(calcFd.config).stringOr("formula", "") } catch (_: Exception) { "" }
            if (formula.isBlank()) { result[c.id] = null; continue }
            val idToKey = uFields.associate { it.id to it.key }
            val fieldMap = valuesByChar[c.id].orEmpty()
                .mapNotNull { fv -> idToKey[fv.fieldDefinitionId]?.let { k -> k to fv.value } }
                .toMap()
            val v = try { FormulaEvaluator(fieldMap, uFields).evaluate(formula) } catch (_: Exception) { Double.NaN }
            result[c.id] = if (v.isFinite()) v else null
        }
        return result
    }

    /** 정렬 대상 fieldKey에 해당하는 캐릭터 필드정의(세계관별) 수집. */
    private suspend fun getCharacterFieldsForKey(fieldKey: String): Map<Long, FieldDefinition> {
        val result = mutableMapOf<Long, FieldDefinition>()
        for (uid in scopedUniverseIds()) {
            universeRepository.getFieldsByUniverseList(uid).filter { it.key == fieldKey }.forEach { result[it.id] = it }
        }
        return result
    }

    private suspend fun scopedUniverseIds(): List<Long> {
        val novelId = _currentNovelId.value
        return if (novelId != null && novelId != -1L) {
            listOfNotNull(novelRepository.getNovelById(novelId)?.universeId)
        } else {
            universeRepository.getAllUniversesList().map { it.id }
        }
    }

    // ===== 필터/정렬 UI 제공 데이터 =====

    /** 현재 스코프의 정렬 가능 필드 (전체 스코프는 (key,type) 병합). CALCULATED 포함. */
    suspend fun getSortableFields(): List<SortableField> {
        val seen = LinkedHashMap<String, SortableField>()
        for (uid in scopedUniverseIds()) {
            for (fd in universeRepository.getFieldsByUniverseList(uid)) {
                val mk = "${fd.key}|${fd.type}"
                if (mk !in seen) {
                    val parts = if (fd.fieldType == FieldType.BODY_SIZE) {
                        val sic = StructuredInputConfig.fromConfig(fd.config)
                        if (sic.enabled && sic.parts.isNotEmpty()) sic.parts.map { it.label }
                        else listOf("가슴(B)", "허리(W)", "엉덩이(H)")
                    } else emptyList()
                    seen[mk] = SortableField(fd.key, fd.name, fd.fieldType, parts)
                }
            }
        }
        return seen.values.toList()
    }

    /**
     * 현재 스코프의 **대결 축**(B-117) — 정렬 UI가 고를 대상.
     *
     * **캐릭터 축만 든다.** 이미지 축의 참가자는 이미지 경로라 캐릭터 목록을 줄 세울 수 없다 —
     * 목록에 올려 두면 골랐을 때 아무 일도 일어나지 않고, 그것은 원칙 02가 금지하는 겉핥기다.
     *
     * 판 수를 함께 드는 것은 **아직 한 판도 안 한 축을 고르면 목록이 그대로**이기 때문이다.
     * 고르기 전에 알 수 있으면 사용자가 "정렬이 고장 났다"고 읽지 않는다.
     */
    suspend fun getSortableDuelAxes(): List<SortableDuelAxis> {
        val result = ArrayList<SortableDuelAxis>()
        for (uid in scopedUniverseIds()) {
            val universeName = universeRepository.getUniverseById(uid)?.name.orEmpty()
            for (axis in duelRepository.axesForTarget(uid, DuelAxis.TARGET_CHARACTER)) {
                result.add(
                    SortableDuelAxis(
                        code = axis.code,
                        name = axis.name,
                        universeName = universeName,
                        matches = duelRepository.matchCount(axis.id)
                    )
                )
            }
        }
        return result
    }

    /** 필터 UI용 세계관 목록 (작품 선택 시 그 세계관만, 전체면 모두). */
    suspend fun getScopedUniverses(): List<Universe> {
        val novelId = _currentNovelId.value
        return if (novelId != null && novelId != -1L) {
            val uid = novelRepository.getNovelById(novelId)?.universeId
            if (uid != null) listOfNotNull(universeRepository.getUniverseById(uid)) else emptyList()
        } else {
            universeRepository.getAllUniversesList()
        }
    }

    /**
     * 이 작품이 속한 세계관 (B-123 — 이름 견본을 뜰 범위이자 시트가 이름 결을 부르는 이름).
     *
     * 작품 미지정이거나 세계관에 연결되지 않은 작품이면 null이고, 그때 이름 추천은 **견본 없이**
     * 간다 — 견본이 없다고 기능이 서지 않으면 세계관을 아직 안 만든 사용자가 못 쓴다.
     */
    suspend fun universeForNovel(novelId: Long?): Universe? {
        val uid = novelId?.let { novelRepository.getNovelById(it)?.universeId } ?: return null
        return universeRepository.getUniverseById(uid)
    }

    /** 필터 UI용 필드 목록 (CALCULATED 제외 — DB 값이 없어 필터 불가). */
    suspend fun getFilterableFields(universeId: Long): List<FieldDefinition> =
        universeRepository.getFieldsByUniverseList(universeId).filter { it.fieldType != FieldType.CALCULATED }

    /** 필터 UI용 특정 필드의 유니크 값 목록 — 토큰화·trim·별칭 접기 (GlobalSearch와 동일 규칙, 검토 A16). */
    suspend fun getFieldValues(fieldDefId: Long): List<String> {
        val fd = app.database.fieldDefinitionDao().getFieldById(fieldDefId)
        val rows = app.database.characterFieldValueDao().getValuesByFieldDef(fieldDefId)
        if (fd == null) {
            return rows.filter { it.value.isNotBlank() }.map { it.value.trim() }.distinct().sorted()
        }
        val resolver = com.novelcharacter.app.util.FieldValueResolver(
            app.database.fieldValueEntryDao().getByField(fieldDefId))
        return rows.flatMap { com.novelcharacter.app.util.FieldValueTokenizer.tokenize(fd, it.value) }
            .map { resolver.canonical(it) }
            .distinct()
            .sorted()
    }

    // ===== 프리셋 =====

    val presets: LiveData<List<CharacterListPreset>> = app.characterListPresetRepository.allPresets

    fun saveAsPreset(name: String) = viewModelScope.launch {
        try {
            app.characterListPresetRepository.insertPreset(currentPreset(name))
            // 개수 한도는 권고다(B-75) — 저장은 이미 됐고, 넘었을 때만 그 사실과 정리 경로를 덧붙인다.
            val message =
                if (app.characterListPresetRepository.exceedsRecommended()) {
                    app.getString(R.string.preset_limit_advisory, PresetLimit.RECOMMENDED_MAX)
                } else {
                    app.getString(R.string.result_preset_saved, name)
                }
            reportResult(_result, OpResult.success(OpResult.CAT_PRESET, message))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to save preset", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_PRESET,
                app.getString(R.string.result_preset_save_failed), e.message))
        }
    }

    /**
     * 이 이름을 이미 쓰고 있는 프리셋 — 저장·개명 창이 겹침을 묻는 근거다(B-191).
     * `name`이 유니크 색인이라 색인 한 번의 조회이고, 전량 적재를 하지 않는다.
     */
    suspend fun presetNamed(name: String): CharacterListPreset? =
        app.characterListPresetRepository.getPresetByName(name)

    /** '다른 이름으로 저장'이 채워 줄 이름 — 이름 목록만 뜬다(필터 JSON 본문을 싣지 않는다). */
    suspend fun suggestPresetName(name: String): String =
        PresetNameConflict.suggestAlternative(name, app.characterListPresetRepository.getAllNames())

    fun applyPreset(preset: CharacterListPreset) {
        val tags = try {
            (gson.fromJson(preset.tagsJson, Array<String>::class.java) ?: arrayOf()).toSet()
        } catch (_: Exception) { emptySet() }
        setTagFilters(tags)
        setNovelFilters(parseNovelIds(preset.novelIdsJson))
        setFieldFilters(FieldFilterHelper.filtersFromJson(preset.fieldFiltersJson))
        setSortSpec(CharacterSort(
            preset.sortKind, preset.sortFieldKey, preset.sortAscending,
            preset.bodySizePartIndex, preset.sortDuelAxisCode
        ))
    }

    /** 이름만 변경 — 저장된 필터/정렬 내용은 유지. */
    fun renamePreset(preset: CharacterListPreset, newName: String) = viewModelScope.launch {
        try {
            app.characterListPresetRepository.updatePreset(preset.copy(name = newName))
            reportResult(_result, OpResult.success(OpResult.CAT_PRESET,
                app.getString(R.string.result_preset_updated, newName)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to rename preset", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_PRESET,
                app.getString(R.string.result_preset_update_failed), e.message))
        }
    }

    /** 현재 필터/정렬 상태로 프리셋 내용을 덮어쓰기 — 이름 유지. */
    fun overwritePreset(preset: CharacterListPreset) = viewModelScope.launch {
        try {
            app.characterListPresetRepository.updatePreset(
                currentPreset(preset.name).copy(id = preset.id, isDefault = preset.isDefault)
            )
            reportResult(_result, OpResult.success(OpResult.CAT_PRESET,
                app.getString(R.string.result_preset_updated, preset.name)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to overwrite preset", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_PRESET,
                app.getString(R.string.result_preset_update_failed), e.message))
        }
    }

    /**
     * 이름이 겹쳐 '덮어쓰기'를 고른 자리 — **id를 지킨 채** 내용만 바꾼다(확정 15장 1번 ⓐ).
     * 지우고-다시-넣으면 그 프리셋을 가리키던 참조가 끊긴다.
     */
    fun overwritePresetById(id: Long, name: String) = viewModelScope.launch {
        try {
            val existing = app.characterListPresetRepository.getPresetById(id)
            if (existing == null) {
                // 그새 사라졌다면 덮어쓸 것이 없다 — 새로 저장하는 것이 사용자의 뜻에 가깝다.
                saveAsPreset(name)
                return@launch
            }
            app.characterListPresetRepository.updatePreset(
                currentPreset(name).copy(id = existing.id, isDefault = existing.isDefault)
            )
            reportResult(_result, OpResult.success(OpResult.CAT_PRESET,
                app.getString(R.string.result_preset_updated, name)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to overwrite preset", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_PRESET,
                app.getString(R.string.result_preset_update_failed), e.message))
        }
    }

    fun deletePreset(id: Long, name: String) = viewModelScope.launch {
        try {
            app.characterListPresetRepository.deletePreset(id)
            reportResult(_result, OpResult.success(OpResult.CAT_PRESET,
                app.getString(R.string.result_preset_deleted, name)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to delete preset", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_PRESET,
                app.getString(R.string.result_preset_delete_failed), e.message))
        }
    }

    private fun currentPreset(name: String): CharacterListPreset {
        val sort = _sortSpec.value ?: CharacterSort()
        return CharacterListPreset(
            name = name,
            tagsJson = gson.toJson((_tagFilters.value ?: emptySet()).toList()),
            novelIdsJson = gson.toJson((_novelFilters.value ?: emptySet()).toList()),
            fieldFiltersJson = FieldFilterHelper.filtersToJson(_fieldFilters.value ?: emptyList()),
            sortKind = sort.kind,
            sortFieldKey = sort.fieldKey,
            sortAscending = sort.ascending,
            bodySizePartIndex = sort.bodySizePartIndex,
            sortDuelAxisCode = sort.duelAxisCode
        )
    }

    // ===== 상태 영속화 =====

    private fun loadSavedSort(): CharacterSort {
        val kind = prefs.getString("sort_kind", CharacterListPreset.SORT_MANUAL) ?: CharacterListPreset.SORT_MANUAL
        return CharacterSort(
            kind = kind,
            fieldKey = prefs.getString("sort_field_key", null),
            ascending = prefs.getBoolean("sort_ascending", true),
            bodySizePartIndex = prefs.getInt("sort_body_part", -1).takeIf { it >= 0 },
            duelAxisCode = prefs.getString("sort_duel_axis", null)
        )
    }

    private fun saveSort(sort: CharacterSort) {
        prefs.edit()
            .putString("sort_kind", sort.kind)
            .putString("sort_field_key", sort.fieldKey)
            .putBoolean("sort_ascending", sort.ascending)
            .putInt("sort_body_part", sort.bodySizePartIndex ?: -1)
            .putString("sort_duel_axis", sort.duelAxisCode)
            .apply()
    }

    private fun loadSavedFieldFilters(): List<FieldFilter> =
        FieldFilterHelper.filtersFromJson(prefs.getString("field_filters_json", "{}") ?: "{}")

    private fun loadSavedTagFilters(): Set<String> {
        val json = prefs.getString("tag_filters_json", null) ?: return emptySet()
        return try {
            (gson.fromJson(json, Array<String>::class.java) ?: arrayOf()).toSet()
        } catch (_: Exception) { emptySet() }
    }

    private fun loadSavedNovelFilters(): Set<Long> = parseNovelIds(prefs.getString("novel_filters_json", null))

    /** JSON 배열 문자열 → 작품 id 집합. 손상/누락 시 빈 집합. */
    private fun parseNovelIds(json: String?): Set<Long> {
        if (json.isNullOrBlank()) return emptySet()
        return try {
            (gson.fromJson(json, LongArray::class.java) ?: LongArray(0)).toSet()
        } catch (_: Exception) { emptySet() }
    }

    fun getCharacterById(id: Long): LiveData<Character?> = characterRepository.getCharacterByIdLive(id)

    fun getEventsForCharacter(characterId: Long): LiveData<List<TimelineEvent>> =
        timelineRepository.getEventsForCharacter(characterId)

    internal val eventReferenceCounts get() = timelineRepository.eventReferenceCounts

    internal fun observeCharacterEventRoles(characterId: Long) = timelineRepository.observeCharacterEventRoles(characterId)

    suspend fun getEventsForCharacterSuspend(characterId: Long): List<TimelineEvent> =
        timelineRepository.getEventsForCharacterList(characterId)

    suspend fun getCharacterByIdSuspend(id: Long): Character? = characterRepository.getCharacterById(id)

    /**
     * 삭제 확인 다이얼로그용 — 함께 영구 삭제되는 데이터 범위 집계.
     *
     * **일괄 삭제와 같은 함수로 센다**(id 하나짜리 목록) — 종전에는 여기와
     * [CharacterRepository.getBatchDeleteImpact]가 각자 세어 단건은 사건 연계를,
     * 일괄은 이미지를 서로 빼먹은 채 갈려 있었다. 같은 조작의 두 진입이 다른 범위를
     * 고지하면 어느 한쪽은 반드시 거짓말이다(R-4).
     */
    suspend fun getCharacterDeleteImpact(character: Character): CharacterRepository.DeleteImpact =
        characterRepository.getBatchDeleteImpact(listOf(character.id))

    suspend fun getCharactersForEvent(eventId: Long): List<Character> =
        timelineRepository.getCharactersForEvent(eventId)

    suspend fun getNovelById(id: Long): Novel? = novelRepository.getNovelById(id)

    suspend fun getAllNovelsList(): List<Novel> = novelRepository.getAllNovelsList()

    fun insertCharacter(character: Character) = viewModelScope.launch {
        try {
            characterRepository.insertCharacter(character)
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to insert character", e)
        }
    }

    fun updateCharacter(character: Character) = viewModelScope.launch {
        try {
            characterRepository.updateCharacter(character)
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to update character", e)
        }
    }

    fun deleteCharacter(character: Character) = viewModelScope.launch {
        try {
            characterRepository.deleteCharacter(character)
            // 삭제 후 switchMap 재평가를 강제하여 캐시된 LiveData 갱신
            _searchQuery.value = _searchQuery.value
            reportResult(_result, OpResult.success(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_character_deleted, character.name)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to delete character", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_character_delete_failed), e.message))
        }
    }

    // ===== FieldDefinition =====
    /** 키로 찾은 캐릭터 필드 정의 — 구역(세계관·전역)을 가리지 않는다(상태변화 행의 이름 찾기). */
    suspend fun getCharacterFieldsByKeys(keys: Collection<String>): List<FieldDefinition> =
        keys.flatMap { universeRepository.getCharacterFieldsByKey(it) }

    suspend fun getFieldsByUniverseList(universeId: Long): List<FieldDefinition> =
        universeRepository.getFieldsByUniverseList(universeId)

    /**
     * 전역 구역(무소속)의 필드 — 세계관 소속이 없는 캐릭터의 폼이 쓴다 (B-119 확장,
     * 2026.08.07 사용자 확정: "전역필드라면 세계관 소속이 없더라도 가지게").
     * 템플릿은 있는데 그림자가 없으면 저장소가 심는다(마이그레이션 54 직후 한 번).
     */
    suspend fun getGlobalFieldsList(): List<FieldDefinition> = formFields.globalFields()

    /**
     * **캐릭터 폼이 그릴 필드 목록 — 어느 목록인가의 단일 소스** (R-33, 2026.08.22).
     *
     * 세계관이 있으면 그 세계관의 필드를, 없으면(작품 미선택 = 완전 무소속 · 세계관 없는
     * 작품) **전역 구역의 필드**를 준다. 뒤엣것이 B-119 확장의 사용자 확정이다
     * (2026.08.07 — *"전역필드라면 세계관 소속이 없더라도 가지게"*).
     *
     * **왜 함수로 세웠나.** 이 판정이 두 화면에 손으로 두 벌 적혀 있었고 **실제로 갈렸다**:
     * 캐릭터 편집 화면은 두 갈래 모두 [getGlobalFieldsList]로 이어 줬는데 **보충(랜덤) 탭은
     * 두 갈래 모두 `emptyList()`였다.** 그래서 무소속 캐릭터를 보충 탭에서 열면 동적 필드
     * 구역이 통째로 비고 [✨ AI 추천]까지 숨었는데, 같은 캐릭터를 편집 화면에서 열면
     * 정상이었다. 어시스턴트의 *'필수 빈칸 N'* 카드는 그 구역의 필수 필드를 세므로,
     * 사용자는 채울 칸이 있다는 안내를 보고 들어와 **빈 화면**을 만났다.
     * 보충 탭의 KDoc은 그때도 *"CharacterEditFragment.loadNovels와 동일한 흐름"*이라
     * 적고 있었다 — **적어 두는 것으로는 안 지켜진다.**
     *
     * @param novel 고른 작품. `null`이면 작품 미선택(완전 무소속)이다.
     */
    suspend fun fieldsForNovel(novel: Novel?): List<FieldDefinition> = formFields.forNovel(novel)

    /** 세계관 밖 정의를 가리키는 보관 값을 화면에 드러내기 위한 조회 (N2) */
    suspend fun getFieldsByIds(ids: List<Long>): List<FieldDefinition> =
        universeRepository.getFieldsByIds(ids)

    /**
     * 체형 필드의 🎲 생성 축·프리셋을 저장한다 (B-93 — 실루엣 편집기에서 부른다).
     *
     * **저장 직전에 그 필드를 다시 읽는다** — 화면이 들고 있는 사본은 창을 여는 동안
     * 낡을 수 있고, 그 사본을 통째로 되쓰면 그사이 필드 설정 창에서 바뀐 컵 표·규칙이
     * 조용히 옛 값으로 되돌아간다. 축만 얹고 나머지는 방금 읽은 것을 그대로 둔다.
     *
     * 실패를 삼키지 않는다 — 부르는 쪽이 결과를 보고 화면을 세운다(성공했다고 먼저
     * 그리면 저장되지 않은 축을 보여 주게 된다).
     *
     * @return 저장된 필드 정의(실패면 null). **호스트가 들고 있는 사본을 이것으로 갈아야
     *   한다** — 갈지 않으면 편집기를 닫았다 다시 여는 것만으로 옛 축이 되살아난다.
     */
    suspend fun saveBodyGeneration(
        fieldId: Long,
        generation: com.novelcharacter.app.data.model.BodyAnalysisConfig.GenerationPreset
    ): FieldDefinition? = try {
        val field = universeRepository.getFieldsByIds(listOf(fieldId)).firstOrNull()
        if (field == null) null else {
            val body = com.novelcharacter.app.data.model.BodyAnalysisConfig
                .fromConfig(field.config).copy(generation = generation)
            val updated = field.copy(
                config = com.novelcharacter.app.data.model.BodyAnalysisConfig
                    .applyToConfig(field.config, body)
            )
            universeRepository.updateField(updated)
            updated
        }
    } catch (e: Exception) {
        Log.e("CharacterViewModel", "saveBodyGeneration failed", e)
        null
    }

    // ===== CharacterFieldValue =====
    suspend fun getValuesByCharacterList(characterId: Long): List<CharacterFieldValue> =
        characterRepository.getValuesByCharacterList(characterId)

    suspend fun getFieldValuesForNovel(novelId: Long, fieldDefId: Long): List<String> =
        characterRepository.getFieldValuesForNovel(novelId, fieldDefId)

    suspend fun getFieldValuesForUniverse(universeId: Long, fieldDefId: Long): List<String> =
        characterRepository.getFieldValuesForUniverse(universeId, fieldDefId)

    /** 여러 캐릭터의 전체 필드값 일괄 조회 (백분위 배치 계산용) */
    suspend fun getValuesForCharacters(characterIds: List<Long>): List<CharacterFieldValue> =
        characterRepository.getValuesForCharacters(characterIds)

    /** 세계관 전체 필드값 일괄 조회 (자동완성 배치 로드용) */
    /** 자동완성 폴백용 — 폼이 그리는 필드의 값만 (구역을 묻지 않는다 — B-129 확장). */
    suspend fun getFieldValuesForFields(fieldDefIds: Collection<Long>): List<CharacterFieldValue> =
        characterRepository.getFieldValuesForFields(fieldDefIds)

    // ===== AI 필드 추천 컨텍스트 (CharacterFieldAiSuggester) =====

    /**
     * 첨부 이미지 경로들의 라이브러리 태그 합집합 — 경로는 저장 규약대로 absolutePath 그대로 조회.
     * 조회 실패는 null — '태그 없음'(빈 목록)과 구별해 호출측이 결손을 고지한다 (변수 제어).
     */
    suspend fun getImageTagsForPaths(paths: List<String>): List<String>? =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                if (paths.isEmpty()) return@withContext emptyList()
                val metaIds = SqlInChunks.flat(paths) { db.imageMetaDao().getByPaths(it) }
                    .map { it.id }
                if (metaIds.isEmpty()) return@withContext emptyList()
                // `DISTINCT`는 조각 안에서만 성립하므로 접는 일은 여기서 한다(R-54).
                SqlInChunks.flat(metaIds) { db.imageTagDao().getDistinctTagsForImages(it) }
                    .distinct()
            } catch (e: Exception) {
                Log.e("CharacterViewModel", "Failed to load image tags for AI context", e)
                null
            }
        }

    /** 활성(미탈퇴) 소속 세력명 목록. 조회 실패는 null (빈 목록과 구별 — 결손 고지용) */
    suspend fun getFactionNamesForCharacter(characterId: Long): List<String>? =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val activeFactionIds = FactionStanding.currentFactionIds(
                    db.factionMembershipDao().getMembershipsByCharacterList(characterId)
                )
                if (activeFactionIds.isEmpty()) return@withContext emptyList()
                val nameById = SqlInChunks.flat(activeFactionIds) { db.factionDao().getByIds(it) }
                    .associate { it.id to it.name }
                activeFactionIds.mapNotNull { nameById[it] }
            } catch (e: Exception) {
                Log.e("CharacterViewModel", "Failed to load factions for AI context", e)
                null
            }
        }

    /** "상대이름 – 관계유형" 요약 목록. 조회 실패는 null (빈 목록과 구별 — 결손 고지용) */
    suspend fun getRelationshipSummariesForCharacter(characterId: Long): List<String>? =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val relationships = db.characterRelationshipDao().getRelationshipsForCharacterList(characterId)
                if (relationships.isEmpty()) return@withContext emptyList()
                val otherIds = relationships
                    .map { if (it.characterId1 == characterId) it.characterId2 else it.characterId1 }
                    .distinct()
                val nameById = SqlInChunks.flat(otherIds) { db.characterDao().getCharactersByIds(it) }
                    .associate { it.id to it.displayName }
                relationships.mapNotNull { rel ->
                    val otherId = if (rel.characterId1 == characterId) rel.characterId2 else rel.characterId1
                    val otherName = nameById[otherId] ?: return@mapNotNull null
                    "$otherName – ${rel.relationshipType}"
                }
            } catch (e: Exception) {
                Log.e("CharacterViewModel", "Failed to load relationships for AI context", e)
                null
            }
        }

    /**
     * 대결 축별 이 캐릭터의 자리 — AI 프롬프트 컨텍스트용 (B-104 소비처 ⓔ).
     * 조회 실패는 null (빈 목록과 구별 — 결손 고지용).
     *
     * ## 점수는 순위표의 그 수다
     * [DuelRepository.scoresOf]를 타므로 순위표·목록 정렬·통계와 **같은 진입점**
     * ([DuelCounterRelations.analyzeTwoPass])에서 나온다. 다른 경로로 내면 프롬프트가
     * 사용자에게 보이는 것과 다른 수를 말한다(설계 9-1의 갈라짐이 네 번째 소비처에서 재발한다).
     * 넘기는 참가자도 같은 이유로 **그 세계관의 캐릭터 전부**다 — 좁히면 점수 자체가 달라진다.
     *
     * ## 한 판도 안 치른 축은 **적합조차 하지 않는다**
     * [DuelScoreIndex]의 계약 2가 그런 참가자를 이미 값 없음으로 두므로 적합을 돌려도 결과가
     * 같은데, 적합은 축 하나당 목표 규모에서 수십~수백 ms다(설계 6장 실측표). 판 수 조회는
     * 색인 탄 COUNT 하나라, **상한을 새로 만드는 대신 계약이 이미 정해 둔 것을 앞당겨 읽는다.**
     * 그래서 이 경로가 도는 적합 수는 축 수가 아니라 **이 캐릭터가 실제로 겨룬 축 수**다.
     */
    suspend fun getDuelStandingsForCharacter(characterId: Long): List<DuelAiContext.Standing>? =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val character = characterRepository.getCharacterById(characterId)
                    ?: return@withContext emptyList()
                val novelId = character.novelId ?: return@withContext emptyList()
                val universeId = novelRepository.getNovelById(novelId)?.universeId
                    ?: return@withContext emptyList()
                // 이미지 축은 참가자가 이미지 경로라 캐릭터 코드로 집을 수 없다 — 대상이 다르다.
                val axes = duelRepository.axesForTarget(universeId, DuelAxis.TARGET_CHARACTER)
                    .filter { duelRepository.matchCountFor(it.id, character.code) > 0 }
                if (axes.isEmpty()) return@withContext emptyList()
                val participants = characterRepository
                    .getCharactersByUniverseList(universeId).map { it.code }
                DuelAiContext.standingsOf(
                    character.code,
                    axes.map { duelRepository.scoresOf(it, participants) }
                )
            } catch (e: Exception) {
                Log.e("CharacterViewModel", "Failed to load duel standings for AI context", e)
                null
            }
        }

    // ===== AI 필드 추천 실행 (AiFieldSuggestSheet → 여기서 수행) =====
    // 실행을 VM 스코프에 두는 이유: 뷰 수명 스코프에서는 회전이 요청을 취소해
    // 유료 응답이 폐기되고, 파괴된 액티비티의 진행 다이얼로그 dismiss가 크래시를 냈다.
    // VM은 회전을 생존하므로 요청·결과가 화면 재생성을 넘어 전달된다.

    /** AI 추천 1회 실행분 — 결과 표시(검토 다이얼로그)에 필요한 전부 */
    data class AiSuggestRun(
        val targets: List<com.novelcharacter.app.ai.CharacterFieldAiSuggester.FieldSpec>,
        val singleMode: Boolean,
        val outcome: com.novelcharacter.app.ai.CharacterFieldAiSuggester.SuggestOutcome,
        /**
         * 요청 시점의 대상 캐릭터 id (미저장 신규는 -1) — A-3 오적용 차단의 검출 축.
         * 보충(랜덤) 탭은 요청 도중 캐릭터가 바뀔 수 있어, 결과 표시 전에 지금 화면의
         * 캐릭터와 비교해 다르면 적용 대신 선택지(돌아가 적용/버리기)를 연다.
         * 편집 화면은 캐릭터가 화면 수명 동안 고정이라 언제나 일치한다(동작 불변).
         */
        val targetCharacterId: Long = -1L,
        /**
         * 이 실행에 함께 보낸 이미지 경로 (A-7). **보완 재요청이 같은 그림을 다시 쓴다** —
         * 다시 고르게 하면 사용자가 이미 정한 선택을 되풀이시키는 마찰이고(원칙 04),
         * 아무것도 안 보내면 같은 검토 화면 안에서 근거가 조용히 바뀐다.
         * base64가 아니라 **경로**를 들고 있는 이유: 유료 응답을 들고 회전을 넘기는
         * 객체라 수 MB의 바이트를 얹으면 그 자체가 비용이다(다시 읽는 편이 싸다).
         */
        val imagePaths: List<String> = emptyList(),
        val context: com.novelcharacter.app.ai.CharacterFieldAiSuggester.CharacterAiContext? = null
    )

    val aiSuggestRunning = MutableLiveData(false)
    private data class SavedFieldReview(val run: AiSuggestRun,
        val state: FieldSuggestionReviewState.Snapshot, val inFlight: Boolean)
    private val fieldSlot = ReviewSlot(application, SavedFieldReview::class.java)
    private val fieldOwner = com.novelcharacter.app.ai.FieldReviewOwner("character")
    fun needsNewFieldReviewChoice() = fieldOwner.needsChoice && aiSuggestResult.value == null && aiSuggestRunning.value != true
    fun savedNewFieldReviews(): List<Pair<String, String>> = fieldSlot.savedKeys("character:")
        .filter { fieldOwner.isNewKey(it) }.map { it to fieldSlot.preview(it)?.run?.context?.name.orEmpty() }
    fun chooseNewFieldReview(key: String?) { fieldOwner.choose(key) }
    private var fieldCheckpoint: AiSuggestRun? = null
    private fun saveFieldReview(run: AiSuggestRun, inFlight: Boolean = false): Boolean {
        fieldCheckpoint = run
        return fieldSlot.save(SavedFieldReview(run, aiReviewState.snapshot(), inFlight))
    }
    val aiSuggestResult = ReviewLiveData<AiSuggestRun> { it?.let { saveFieldReview(it, aiSuggestRunning.value == true) } }
    internal var fieldSuggesterFactory: (com.novelcharacter.app.ai.AiService) -> CharacterFieldAiSuggester =
        { CharacterFieldAiSuggester(it) }
    /** The same AI entry opens the saved review before provider checks or new billing. */
    fun recoverAiSuggest(characterId: Long): Boolean {
        if (aiSuggestRunning.value == true) {
            if (aiSuggestResult.value != null) aiSuggestResult.value = fieldCheckpoint else runningReviewNotice()
            return true
        }
        if (aiSuggestResult.value != null) { restoreAiSuggestResult(); return true }
        val saved = fieldSlot.read(fieldOwner.key(characterId))
        if (fieldSlot.failed) return true
        saved ?: return false
        aiReviewState.restore(saved.state)
        aiSuggestResult.value = saved.run.let { if (!saved.inFlight) it else
            it.copy(outcome=it.outcome.copy(failures=it.outcome.failures + INTERRUPTED_REVIEW)) }
        recoveredReviewNotice()
        return true
    }
    private fun runningReviewNotice() = android.widget.Toast.makeText(app,
        R.string.ai_field_running,android.widget.Toast.LENGTH_SHORT).show()
    private fun recoveredReviewNotice() = android.widget.Toast.makeText(app,
        "보관한 AI 검토를 다시 열었습니다. 새 요청은 보내지 않았습니다. 요청 당시 대상과 원문을 확인한 뒤 적용하세요.",
        android.widget.Toast.LENGTH_LONG).show()
    private val INTERRUPTED_REVIEW = "이전 실행이 중단되었습니다. 받은 결과는 보관했습니다. 응답을 받지 못한 요청도 과금되었을 수 있으므로 다시 요청하기 전에 사용량을 확인하세요."

    /** 지금까지 끝낸 요청 수 대 총 요청 수 — 결정형 진행도(R-26)의 재료. */
    val aiSuggestProgress = MutableLiveData(0 to 0)

    /**
     * 취소 깃발 — 실행이 뷰 밖(ViewModel)에 있으므로 깃발도 뷰 밖에 있어야 한다.
     * 진행 다이얼로그의 손잡이가 이 깃발을 들면 회전으로 그 창이 사라질 때 실행이 취소를
     * 영영 못 본다(이미지 일괄 태깅이 B-136에서 이미 겪은 자리 — `aiTagCancelled`와 같은 규약).
     */
    @Volatile
    private var aiSuggestCancelled = false

    /** 취소 요청. 즉시 중단이 아니라 **더 시작하지 않음**이다 — 청크 하나는 끝까지 받는다. */
    fun cancelAiSuggestRun() { aiSuggestCancelled = true }

    /**
     * **검토 중 사용자가 만든 상태** — 유료 응답과 다른 채널이다.
     *
     * 응답([aiSuggestResult])만 회전을 넘고 검토 상태는 다이얼로그 지역 변수에만 살아서,
     * 회전으로 관측자가 같은 회차를 다시 흘리면 시트가 **원본으로 통째로 재조립**됐다 —
     * 꺼 둔 체크가 되켜지고 [보완]으로 손수 고친 값이 사라진다. 사용자가 방금 한 판단이
     * 말없이 되돌아가는 자리다(개발 의도 2번). 이미지 축이 B-136에서 같은 갈래를 이미
     * 세웠고(응답은 ViewModel이, 검토 상태는 회전을 넘는 자리가 든다), 그 KDoc이 적어 둔
     * 위험 문장이 캐릭터 축에만 남아 있었다.
     *
     * **LiveData가 아니어야 한다** — 같은 채널에 되쓰면 관측자가 다시 울려 창이 두 번 뜬다.
     */
    /**
     * 필드 추천 검토 창의 회차 상태 — **체크는 [com.novelcharacter.app.util.AiCheckState]가
     * 든다**(규칙을 두 벌로 적으면 갈린다. `touched` → `seeded` 수정이 한쪽에만 적용되는
     * 것이 그 모양이다). 여기가 더 드는 것은 *손수 고친 제안*뿐이다.
     */
    val aiReviewState = FieldSuggestionReviewState().apply {
        onChanged = { fieldCheckpoint?.let { saveFieldReview(it, aiSuggestRunning.value == true) } }
    }
    val aiBriefingDrafts = mutableMapOf<Long, String>()

    /** Only current names, related work/world and relevant field vocabulary; no memo/prose export. */
    suspend fun speechTerms(context: com.novelcharacter.app.ai.CharacterFieldAiSuggester.CharacterAiContext,
        characterId: Long, fields: List<FieldDefinition>): List<com.novelcharacter.app.speech.SpeechVocabulary.Term> {
        val terms=mutableListOf<com.novelcharacter.app.speech.SpeechVocabulary.Term>()
        fun add(text:String, rank:Int) { terms.add(com.novelcharacter.app.speech.SpeechVocabulary.Term(text,rank)) }
        add(context.name,0);context.aliases.forEach {add(it,0)}
        context.factions.forEach {add(it,1)}
        val character=if(characterId>0) characterRepository.getCharacterById(characterId) else null
        character?.novelId?.let { id ->
            novelRepository.getNovelById(id)?.let { novel ->
                add(novel.title,1)
                novel.universeId?.let {universeRepository.getUniverseById(it)?.let { world->add(world.name,1)}}
            }
            characterRepository.getCharactersByNovelList(id).forEach {add(it.name,2)}
        }
        if(characterId>0) app.nameBankRepository.getEntriesUsedByCharacter(characterId).forEach {add(it.name,1)}
        val specs=fields.mapNotNull {com.novelcharacter.app.ai.CharacterFieldAiSuggester.fieldSpecOf(it,"")}
        withFieldUsage(specs).forEach { spec ->
            spec.options.forEach {add(it,3)}
            spec.usageExamples.forEach {add(it,3)}
            spec.canonicalByVariant.keys.forEach {add(it,4)}
        }
        return terms
    }

    /**
     * 서술형 **일괄** 검토 창의 회차 체크 — 형제(위)와 같은 부류다. 종전에는 이 창만 체크를
     * 다이얼로그의 지역 `CheckBox` 맵에 두어, 회전하면 껐던 필드가 전부 다시 켜졌다.
     * 키가 필드 id인 것은 그 창이 id로 항목을 세기 때문이다.
     */
    val aiNarrativeBulkReviewState = NarrativeReviewState().apply {
        onChanged = { bulkCheckpoint?.let { saveBulkReview(it, aiNarrativeBulkRunning.value == true) } }
    }
    val aiNarrativeReviewState = NarrativeReviewState().apply {
        onChanged = { narrativeCheckpoint?.let { saveNarrativeReview(it, aiNarrativeRunning.value == true) } }
    }

    fun clearAiSuggestResult() {
        if (aiSuggestRunning.value == true) { runningReviewNotice(); return }
        val inputs=(fieldCheckpoint?.targets.orEmpty().map { it.key } + "__bulk")
            .map { "field-refine:${aiReviewState.sessionId}:$it" }
        if (!fieldSlot.clear(inputs)) return
        fieldCheckpoint = null
        fieldOwner.clear()
        aiSuggestResult.value = null
        aiReviewState.clear()
    }

    /**
     * **적용이 실패했을 때 검토로 돌려보낸다** — 유료 응답을 잃지 않기 위한 자리 (B-163의 규약).
     *
     * 종전에는 세 자리(전체 [적용] · 1건 [적용] · 보완 확정)가 **적용을 부르기 전에**
     * [clearAiSuggestResult]를 불렀다. 그런데 적용은 실패할 수 있다 — 대상 필드가 그 사이
     * 지워졌거나 회전 직후 폼이 아직 재구축 중이면 한 건도 못 넣고 *'적용된 항목이 없습니다'*만
     * 뜬다(그 갈래의 주석이 스스로 그 경우를 적고 있다). 그때는 **결제한 응답이 이미 사라진
     * 뒤**라 검토로 돌아갈 길이 없어 사용자가 같은 요청을 다시 결제해야 했고, 화면은
     * '적용 실패'만 말하고 *응답을 잃었다*는 말은 하지 않았다.
     *
     * **형제 축 셋은 정반대였다** — 사건·이미지·값 라이브러리는 *"비우는 것은 적용이 성공한
     * 뒤다"*를 지키고 `tools/check_ai_review_retention.sh`가 그것을 잠근다. 캐릭터 축만 밖에 있었다.
     *
     * 값을 **다시 흘려** 관측자가 시트를 되열게 한다. 지우지 않으므로 [aiReviewState]
     * (꺼 둔 체크·손수 고친 값)가 그대로 살아 있다 — 지운 뒤 되살리는 쪽은 그것을 잃는다.
     */
    fun restoreAiSuggestResult() {
        aiSuggestResult.value = aiSuggestResult.value
    }

    /**
     * AI 필드 추천 실행. 이미 실행 중이면 false를 반환한다 — 호출측이 반드시 사용자에게
     * 알릴 것(무통보 무시 금지). 결과는 [aiSuggestResult]로 전달되며, 소비(clear)는
     * 결과 다이얼로그의 액션 시점에 하므로 검토 중 회전에도 결과가 생존한다.
     */
    fun runAiSuggest(
        aiContext: com.novelcharacter.app.ai.CharacterFieldAiSuggester.CharacterAiContext,
        targets: List<com.novelcharacter.app.ai.CharacterFieldAiSuggester.FieldSpec>,
        singleMode: Boolean,
        /**
         * 근거 강도 하한을 적용할지. **지시를 달아 다시 요청한 경우는 false** —
         * 사용자가 이 필드를 콕 집어 다시 물은 것이므로, 설정이 그 답을 가로채면
         * 돈만 내고 아무것도 못 받는다(자율성: 구체적 요청이 일반 설정을 이긴다).
         */
        applyConfidenceFilter: Boolean = true,
        /** 요청 대상 캐릭터 id — [AiSuggestRun.targetCharacterId]로 그대로 실린다 */
        targetCharacterId: Long = -1L,
        /** 함께 보낼 이미지 경로 (A-7) — 고르기는 [com.novelcharacter.app.util.AiImageAttach]가 이미 끝냈다 */
        imagePaths: List<String> = emptyList(),
        carryOver: AiSuggestRun? = null
    ): Boolean {
        if (aiSuggestRunning.value == true) return false
        if (aiSuggestResult.value != null && carryOver == null) {
            restoreAiSuggestResult()
            return false
        }
        if (carryOver == null && recoverAiSuggest(targetCharacterId)) return false
        val initial = carryOver ?: AiSuggestRun(targets, singleMode,
            CharacterFieldAiSuggester.SuggestOutcome(emptyList(), 0, emptyList(), emptyList(), 0, 0,
                targets.map { CharacterFieldAiSuggester.MissingField(it.key, it.name,
                    CharacterFieldAiSuggester.MissingCause.NOT_RETURNED) }), targetCharacterId, imagePaths, aiContext)
        if (!fieldSlot.beginRequest()) return false
        val request = aiReviewState.beginRequest(targets.map { it.key }, initial.outcome.suggestions)
        if (!saveFieldReview(initial, true)) { fieldSlot.endRequest(); return false }
        aiSuggestCancelled = false
        val aiService = com.novelcharacter.app.ai.AiService(getApplication())
        // **총량을 먼저 센다** — 진행 창은 `aiSuggestRunning`을 보고 서면서 이 값으로 총량을
        // 정하므로, 순서가 뒤집히면 첫 순간에 총량 0(불확정 막대)으로 떴다가 곧바로 바뀐다
        // (ImageManagerViewModel.runImageTagSuggest와 같은 규약).
        aiSuggestProgress.value = 0 to com.novelcharacter.app.ai.CharacterFieldAiSuggester.requestCountFor(
            targets.size, aiService.effectiveMaxTokens()
        )
        aiSuggestRunning.value = true
        viewModelScope.launch {
            var completed = false
            try {
                val suggester = fieldSuggesterFactory(aiService)
                val settings = com.novelcharacter.app.ai.AiPromptSettings(getApplication())
                val floor = if (applyConfidenceFilter) settings.minConfidence else null
                val prepared = com.novelcharacter.app.util.AiImagePreparer.prepare(
                    imagePaths, getApplication<android.app.Application>().filesDir
                )
                val enrichedTargets = withFieldUsage(targets)
                val outcome = suggester.suggest(
                    aiContext, enrichedTargets, floor, settings.creativity, prepared.images,
                    // 사용자가 고친 메시지 양식 (2026.08.20). 손댄 적이 없으면 기본 양식이다.
                    settings.asTemplateSource(),
                    onProgress = { done, total, _, _ -> aiSuggestProgress.value = done to total },
                    isCancelled = { aiSuggestCancelled || fieldSlot.failed },
                    onCheckpoint = { partial ->
                        val noticed=partial.copy(failures=partial.failures + imageNotices(prepared))
                        val merged = if (carryOver == null) noticed else FieldSuggestionReviewState.merge(carryOver.outcome, noticed)
                        if (aiReviewState.receive(request, partial))
                            saveFieldReview(initial.copy(outcome=merged, targets=carryOver?.targets ?: enrichedTargets), true)
                        else aiReviewState.changed()
                    }
                ) { failure ->
                    com.novelcharacter.app.ai.AiErrorMessages.of(getApplication(), failure)
                }
                val noticed = outcome.copy(failures = outcome.failures + imageNotices(prepared))
                val merged = if (carryOver == null) noticed else
                    com.novelcharacter.app.ai.FieldSuggestionReviewState.merge(carryOver.outcome, noticed)
                if (!aiReviewState.receive(request, outcome)) {
                    aiReviewState.changed()
                    return@launch
                }
                val specs = if (carryOver == null) enrichedTargets else {
                    val byKey = enrichedTargets.associateBy { it.key }
                    carryOver.targets.map { byKey[it.key] ?: it }
                }
                aiSuggestResult.value = AiSuggestRun(
                    specs, carryOver?.singleMode ?: singleMode, merged,
                    targetCharacterId, imagePaths, aiContext
                )
                completed = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val failure = app.getString(R.string.ai_error_unknown)
                val previous = fieldCheckpoint?.outcome ?: carryOver?.outcome
                val outcome = previous?.copy(failures = previous.failures + failure) ?:
                    com.novelcharacter.app.ai.CharacterFieldAiSuggester.SuggestOutcome(
                        emptyList(), 0, listOf(failure), emptyList(), 0, 0,
                        targets.map { com.novelcharacter.app.ai.CharacterFieldAiSuggester.MissingField(
                            it.key, it.name, com.novelcharacter.app.ai.CharacterFieldAiSuggester.MissingCause.NOT_RETURNED) })
                aiSuggestResult.value = carryOver?.copy(outcome=outcome) ?:
                    AiSuggestRun(targets, singleMode, outcome, targetCharacterId, imagePaths, aiContext)
                completed = true
            } finally {
                fieldSlot.endRequest()
                aiSuggestRunning.value = false
                aiSuggestProgress.value = 0 to 0
                if (completed) fieldCheckpoint?.let { saveFieldReview(it) }
            }
        }
        return true
    }

    /**
     * 싣지 못한 이미지를 **사유별 개수로** 결과 고지에 얹는다 (R-14 · A-7).
     *
     * 앱 밖에서 파일이 지워졌거나 폴더 왕복이 경로를 바꾼 자리라 사전 확인이 원리적으로
     * 불가능하다 — 그래서 사후 고지가 유일한 경로이고, 빠뜨리면 사용자는 붙인 줄 알았던
     * 그림이 빠진 채 결과를 받는다.
     *
     * **사유를 둘로 가른다** (B-141): 못 읽은 것과 앱 저장소 밖이라 막힌 것은 **처방이
     * 다르다.** 뭉뚱그리면 멀쩡히 있는 파일을 두고 *"읽지 못했습니다"*라고 말하게 된다.
     *
     * 짧은 값 경로와 서술형 경로가 **이 함수 하나를 쓴다** — 종전에는 같은 조립이 두 벌로
     * 적혀 있어, 한쪽만 고치면 같은 사건을 두 화면이 다르게 말할 자리였다.
     */
    private fun imageNotices(
        prepared: com.novelcharacter.app.util.AiImagePreparer.Prepared
    ): List<String> {
        if (prepared.skipped <= 0 && prepared.blocked <= 0) return emptyList()
        val app = getApplication<android.app.Application>()
        val out = ArrayList<String>(2)
        if (prepared.skipped > 0) {
            out.add(app.getString(com.novelcharacter.app.R.string.ai_image_skipped, prepared.skipped))
        }
        if (prepared.blocked > 0) {
            out.add(app.getString(com.novelcharacter.app.R.string.ai_image_blocked, prepared.blocked))
        }
        return out
    }

    /**
     * 대상 스펙에 값 라이브러리의 **기존 사용값**을 싣는다 — 모델이 이 작품의 표기 기조를
     * 모른 채 어긋난 값을 만들어 내는 문제(일관성)의 교정 경로다.
     *
     * 캐릭터 전체를 훑지 않고 `field_value_entries`를 필드 단위로 1쿼리 배치 조회한다:
     * 라이브러리가 이미 필드별 중복 없는 카탈로그이고 사용 빈도까지 들고 있어,
     * 캐릭터 수백 명에서도 비용이 값 종수에만 비례한다(받쳐주는 확장성).
     * 조회 실패는 추천 자체를 막지 않는다 — 용례 없이 종전대로 진행한다.
     */
    private suspend fun withFieldUsage(
        targets: List<com.novelcharacter.app.ai.CharacterFieldAiSuggester.FieldSpec>
    ): List<com.novelcharacter.app.ai.CharacterFieldAiSuggester.FieldSpec> {
        val ids = targets.filter { it.libraryEligible && it.fieldId > 0 }.map { it.fieldId }
        if (ids.isEmpty()) return targets
        val byField = try {
            app.fieldValueLibraryRepository.entriesForFields(ids)
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to load field value library for AI suggest", e)
            return targets
        }
        // 예시 개수는 사용자 설정. 0이어도 조회를 건너뛰지 않는다 — 별칭 접기·restricted 검증은
        // 토큰 절약 설정이 끌 수 있는 것이 아니다(정확성).
        val exampleLimit = com.novelcharacter.app.ai.AiPromptSettings(getApplication()).usageExampleCount
        return targets.map { spec ->
            val entries = byField[spec.fieldId] ?: return@map spec
            com.novelcharacter.app.ai.CharacterFieldAiSuggester.withLibraryUsage(spec, entries, exampleLimit)
        }
    }

    // ===== 서술형 필드 AI 작성 (NarrativeWriteSheet → 여기서 수행) =====
    // 추천 경로와 같은 이유로 VM 스코프에서 실행한다 — 긴 글은 응답이 더 오래 걸려
    // 회전으로 유료 응답이 폐기될 확률이 오히려 높다.

    /** 서술형 작성 1회 실행분 — 결과 검토에 필요한 전부 */
    data class AiNarrativeRun(
        val fieldId: Long,
        val fieldName: String,
        val mode: com.novelcharacter.app.ai.NarrativeFieldAiWriter.Mode,
        /** 실행 시점의 원문 — 이어쓰기 결과를 이어 붙이고, 원문과 나란히 보여주는 데 쓴다. */
        val originalValue: String,
        val outcome: com.novelcharacter.app.ai.NarrativeFieldAiWriter.WriteOutcome
    )

    val aiNarrativeRunning = MutableLiveData(false)
    private data class SavedNarrativeReview(val run: AiNarrativeRun, val request: NarrativeRequest,
        val state: NarrativeReviewState.Snapshot, val inFlight: Boolean)
    private val narrativeSlot = ReviewSlot(application, SavedNarrativeReview::class.java)
    private var narrativeCheckpoint: AiNarrativeRun? = null
    private fun saveNarrativeReview(run: AiNarrativeRun, inFlight: Boolean = false): Boolean {
        narrativeCheckpoint = run
        val request = narrativeRequest ?: return false
        return narrativeSlot.save(SavedNarrativeReview(run, request, aiNarrativeReviewState.snapshot(), inFlight))
    }
    val aiNarrativeResult = ReviewLiveData<AiNarrativeRun> { it?.let { saveNarrativeReview(it) } }
    fun recoverAiNarrative(characterId: Long): Boolean {
        if (aiNarrativeRunning.value == true) { runningReviewNotice(); return true }
        if (aiNarrativeResult.value != null) { aiNarrativeResult.value=aiNarrativeResult.value; return true }
        val saved = narrativeSlot.read("character:$characterId:narrative")
        if (narrativeSlot.failed) return true
        saved ?: return false
        narrativeRequest=saved.request; aiNarrativeReviewState.restore(saved.state)
        aiNarrativeResult.value=saved.run.let { if (!saved.inFlight) it else
            it.copy(outcome=it.outcome.copy(failures=it.outcome.failures + INTERRUPTED_REVIEW)) }
        recoveredReviewNotice()
        return true
    }
    fun clearAiNarrativeResult() {
        val inputs=listOfNotNull(narrativeRequest?.fieldId).map { "narrative-refine:${aiNarrativeReviewState.sessionId}:$it" }
        if (!narrativeSlot.clear(inputs)) return
        narrativeCheckpoint=null
        aiNarrativeResult.value = null
        aiNarrativeReviewState.clear()
        narrativeRequest = null
    }

    /**
     * 서술형 작성 실행. 이미 실행 중이면 false — 호출측이 반드시 사용자에게 알린다.
     * 결과 소비(clear)는 검토 다이얼로그의 액션 시점이라 검토 중 회전에도 결과가 생존한다.
     */
    fun runAiNarrative(
        aiContext: com.novelcharacter.app.ai.CharacterFieldAiSuggester.CharacterAiContext,
        fieldId: Long,
        characterId: Long,
        spec: com.novelcharacter.app.ai.NarrativeFieldAiWriter.FieldSpec,
        mode: com.novelcharacter.app.ai.NarrativeFieldAiWriter.Mode,
        length: com.novelcharacter.app.ai.NarrativeFieldAiWriter.Length,
        variants: Int,
        /** 함께 보낼 이미지 경로 (A-7) — 외모 묘사가 이 기능의 최대 수혜자다 */
        imagePaths: List<String> = emptyList()
    ): Boolean {
        if (aiNarrativeRunning.value == true || aiNarrativeResult.value != null) return false
        if (recoverAiNarrative(characterId)) return false
        narrativeRequest = NarrativeRequest(aiContext, fieldId, characterId, spec, mode, length, imagePaths, variants)
        if (!narrativeSlot.beginRequest()) return false
        if (!saveNarrativeReview(AiNarrativeRun(fieldId, spec.name, mode, spec.currentValue,
            NarrativeFieldAiWriter.WriteOutcome(emptyList(),0,emptyList(),emptyList(),false,0,0)), true)) {
            narrativeSlot.endRequest(); return false
        }
        aiNarrativeRunning.value = true
        viewModelScope.launch {
            try {
                val writer = com.novelcharacter.app.ai.NarrativeFieldAiWriter(
                    com.novelcharacter.app.ai.AiService(getApplication())
                )
                val enriched = withStyleSamples(spec, fieldId, characterId)
                val promptSettings = com.novelcharacter.app.ai.AiPromptSettings(getApplication())
                val creativity = promptSettings.creativity
                val prepared = com.novelcharacter.app.util.AiImagePreparer.prepare(
                    imagePaths, getApplication<android.app.Application>().filesDir
                )
                val outcome = writer.write(
                    aiContext, enriched, mode, length, variants, creativity, prepared.images,
                    promptSettings.asTemplateSource()
                ) { failure ->
                    com.novelcharacter.app.ai.AiErrorMessages.of(getApplication(), failure)
                }
                // 고지 조립은 짧은 값 경로와 공유한다 — 같은 사건을 두 화면이 다르게 말하지 않게.
                val noticed = outcome.copy(failures = outcome.failures + imageNotices(prepared))
                aiNarrativeResult.value =
                    AiNarrativeRun(fieldId, spec.name, mode, spec.currentValue, noticed)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                aiNarrativeResult.value = AiNarrativeRun(fieldId, spec.name, mode, spec.currentValue,
                    com.novelcharacter.app.ai.NarrativeFieldAiWriter.WriteOutcome(emptyList(),0,
                        listOf("서술형 요청을 마치지 못했습니다. 연결과 AI 설정을 확인하세요."),emptyList(),false,0,0))
            } finally {
                narrativeSlot.endRequest()
                aiNarrativeRunning.value = false
            }
        }
        return true
    }

    private data class NarrativeRequest(
        val context: com.novelcharacter.app.ai.CharacterFieldAiSuggester.CharacterAiContext,
        val fieldId: Long,
        val characterId: Long,
        val spec: com.novelcharacter.app.ai.NarrativeFieldAiWriter.FieldSpec,
        val mode: com.novelcharacter.app.ai.NarrativeFieldAiWriter.Mode,
        val length: com.novelcharacter.app.ai.NarrativeFieldAiWriter.Length,
        val imagePaths: List<String>,
        val variants: Int = NarrativeFieldAiWriter.DEFAULT_VARIANTS
    )
    private var narrativeRequest: NarrativeRequest? = null
    private var narrativeBulkRequests = emptyMap<Long, NarrativeRequest>()

    fun narrativeOwner(bulk: Boolean): Long? =
        (if(bulk) narrativeBulkRequests.values.firstOrNull() else narrativeRequest)?.characterId
    fun narrativeTargetName(bulk: Boolean): String =
        (if(bulk) narrativeBulkRequests.values.firstOrNull() else narrativeRequest)?.context?.name.orEmpty()
    fun narrativeOriginal(fieldId: Long): String = narrativeBulkRequests[fieldId]?.spec?.currentValue.orEmpty()
    fun narrativeImageCount(fieldId: Long, bulk: Boolean): Int =
        (if(bulk) narrativeBulkRequests[fieldId] else narrativeRequest)?.imagePaths?.size ?: 0

    /** Append new alternatives to one field. Existing candidates, edits and selections survive failure. */
    fun refineAiNarrative(fieldId: Long, candidate: Int, instruction: String, bulk: Boolean): Boolean {
        if (aiNarrativeRunning.value == true || aiNarrativeBulkRunning.value == true) return false
        val request = (if (bulk) narrativeBulkRequests[fieldId] else narrativeRequest) ?: return false
        val previous = if (bulk) aiNarrativeBulkResult.value?.items?.firstOrNull { it.fieldId == fieldId }?.outcome
            else aiNarrativeResult.value?.outcome
        previous ?: return false
        val draft = previous.drafts.getOrNull(candidate)
        val state = if (bulk) aiNarrativeBulkReviewState else aiNarrativeReviewState
        val text = draft?.let {state.current(fieldId, candidate, it.text)} ?: request.spec.currentValue
        if (draft != null && text.isBlank()) return false
        val requestSlot=if(bulk) bulkSlot else narrativeSlot
        if(!requestSlot.beginRequest()) return false
        val saved = if (bulk) aiNarrativeBulkResult.value?.let { saveBulkReview(it, true) } == true
            else aiNarrativeResult.value?.let { saveNarrativeReview(it, true) } == true
        if (!saved) { requestSlot.endRequest(); return false }
        if (bulk) { aiNarrativeBulkProgress.value = 0 to 1; aiNarrativeBulkRunning.value = true }
        else aiNarrativeRunning.value = true
        viewModelScope.launch {
            try {
                val writer = com.novelcharacter.app.ai.NarrativeFieldAiWriter(com.novelcharacter.app.ai.AiService(getApplication()))
                val settings = com.novelcharacter.app.ai.AiPromptSettings(getApplication())
                val prepared = com.novelcharacter.app.util.AiImagePreparer.prepare(request.imagePaths,
                    getApplication<android.app.Application>().filesDir)
                val spec = withStyleSamples(request.spec.copy(currentValue=text, userInstruction=instruction),
                    fieldId, request.characterId)
                val next = writer.write(request.context, spec,
                    if(draft == null) request.mode else com.novelcharacter.app.ai.NarrativeFieldAiWriter.Mode.POLISH, request.length,
                    if(draft == null) request.variants else NarrativeFieldAiWriter.DEFAULT_VARIANTS,
                    settings.creativity, prepared.images, settings.asTemplateSource()) {
                    com.novelcharacter.app.ai.AiErrorMessages.of(getApplication(), it)
                }
                val merged = com.novelcharacter.app.ai.NarrativeReviewState.merge(previous,
                    next.copy(failures=next.failures + imageNotices(prepared)))
                if (bulk) {
                    val run = aiNarrativeBulkResult.value
                    aiNarrativeBulkResult.value = run?.copy(items=run.items.map {
                        if (it.fieldId == fieldId) it.copy(outcome=merged) else it
                    })
                } else aiNarrativeResult.value = aiNarrativeResult.value?.copy(outcome=merged)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val failed = previous.copy(failures=previous.failures + app.getString(R.string.ai_error_unknown))
                if (bulk) {
                    val run = aiNarrativeBulkResult.value
                    aiNarrativeBulkResult.value = run?.copy(items=run.items.map {
                        if (it.fieldId == fieldId) it.copy(outcome=failed) else it
                    })
                } else aiNarrativeResult.value = aiNarrativeResult.value?.copy(outcome=failed)
            } finally {
                requestSlot.endRequest()
                if (bulk) { aiNarrativeBulkRunning.value=false; aiNarrativeBulkProgress.value=0 to 0 }
                else aiNarrativeRunning.value=false
            }
        }
        return true
    }

    // ===== 서술형 필드 일괄 초안 (B-45) =====

    /** 일괄 초안 1필드분 결과 — 실패한 필드도 담는다(빠지면 사용자가 뭘 잃었는지 모른다). */
    data class AiNarrativeBulkItem(
        val fieldId: Long,
        val fieldName: String,
        val outcome: com.novelcharacter.app.ai.NarrativeFieldAiWriter.WriteOutcome
    ) {
        val hasDraft: Boolean get() = outcome.drafts.isNotEmpty()
    }

    /**
     * 일괄 초안 1회 실행분.
     *
     * [notRequested]는 **보내지도 않은 필드들**이다 — 결정적 실패를 만나 남은 요청을
     * 접었을 때 생긴다. 빈 목록으로 두면 그 필드들이 *"AI가 못 썼다"*와 구별되지 않는데,
     * 실제로는 *"아직 시도조차 안 했다"*라 교정 경로가 정반대다(설정을 고치고 다시 돌린다).
     */
    data class AiNarrativeBulkRun(
        val items: List<AiNarrativeBulkItem>,
        val notRequested: List<String>,
        val length: com.novelcharacter.app.ai.NarrativeFieldAiWriter.Length,
        /**
         * 실행 자체가 도중에 깨진 사유 — 정상 종료면 null.
         *
         * **이것이 없으면 중간에 끊긴 실행과 *"AI가 그만큼만 답했다"*가 구별되지 않는다.**
         * 이미 받은 초안은 [items]에 그대로 남으므로 사용자는 그것을 여전히 쓸 수 있고,
         * 왜 나머지가 없는지만 알면 된다.
         */
        val runFailure: String? = null,
        val pendingIds: List<Long> = emptyList(),
        val uncertainIds: List<Long> = emptyList()
    )

    val aiNarrativeBulkRunning = MutableLiveData(false)

    /** 지금까지 몇 필드를 끝냈는가 — 진행 표시용(필드마다 요청 하나라 체감이 길다). */
    val aiNarrativeBulkProgress = MutableLiveData(0 to 0)

    /**
     * 일괄 초안 결과 — **이미 결제한 응답이라 회전을 넘긴다** (R-38).
     *
     * 여기 걸린 돈이 다른 AI 경로보다 크다: 필드 하나에 요청 하나라 필드 5개면 응답 5건이
     * 이 한 값에 들어 있다. 검토 중 회전으로 날리면 **다섯 번을 다시 결제**한다.
     */
    private data class SavedBulkReview(val run: AiNarrativeBulkRun,
        val requests: Map<Long, NarrativeRequest>, val state: NarrativeReviewState.Snapshot, val inFlight: Boolean)
    private val bulkSlot = ReviewSlot(application, SavedBulkReview::class.java)
    private var bulkCheckpoint: AiNarrativeBulkRun? = null
    private fun saveBulkReview(run: AiNarrativeBulkRun, inFlight: Boolean = false): Boolean {
        bulkCheckpoint=run
        return bulkSlot.save(SavedBulkReview(run, narrativeBulkRequests, aiNarrativeBulkReviewState.snapshot(), inFlight))
    }
    val aiNarrativeBulkResult = ReviewLiveData<AiNarrativeBulkRun> { it?.let { saveBulkReview(it) } }
    fun recoverAiNarrativeBulk(characterId: Long): Boolean {
        if (aiNarrativeBulkRunning.value == true) { runningReviewNotice(); return true }
        if (aiNarrativeBulkResult.value != null) { aiNarrativeBulkResult.value=aiNarrativeBulkResult.value; return true }
        val saved=bulkSlot.read("character:$characterId:narrative-bulk")
        if (bulkSlot.failed) return true
        saved ?: return false
        narrativeBulkRequests=saved.requests; aiNarrativeBulkReviewState.restore(saved.state)
        val uncertain=saved.run.uncertainIds.mapNotNull { id -> saved.requests[id]?.let {
            AiNarrativeBulkItem(id,it.spec.name,NarrativeFieldAiWriter.WriteOutcome(emptyList(),0,
                listOf(INTERRUPTED_REVIEW),emptyList(),false,0,0))
        } }
        aiNarrativeBulkResult.value=saved.run.copy(items=saved.run.items + uncertain.filter { item ->
            saved.run.items.none { it.fieldId==item.fieldId } }, uncertainIds=emptyList(),
            runFailure=if(saved.inFlight) INTERRUPTED_REVIEW else saved.run.runFailure)
        recoveredReviewNotice()
        return true
    }
    fun pendingNarrativeItems() = aiNarrativeBulkResult.value?.pendingIds.orEmpty().mapNotNull { id ->
        narrativeBulkRequests[id]?.let { com.novelcharacter.app.ui.common.NarrativeReviewDialog.PendingItem(
            id,it.spec.name,it.imagePaths.size) }
    }
    /** 회차가 끝났다 — 체크 상태의 수명도 결과와 같다(남겨 두면 다음 회차가 옛 판단을 쓴다). */
    fun clearAiNarrativeBulkResult() {
        val inputs=narrativeBulkRequests.keys.map { "narrative-refine:${aiNarrativeBulkReviewState.sessionId}:$it" }
        if (!bulkSlot.clear(inputs)) return
        bulkCheckpoint=null
        aiNarrativeBulkResult.value = null
        aiNarrativeBulkReviewState.clear()
        narrativeBulkRequests = emptyMap()
    }

    /**
     * 취소 깃발 — 실행이 뷰 밖에 있으므로 깃발도 뷰 밖에 있어야 한다(위 `aiSuggestCancelled`와
     * 같은 규약). 필드 하나에 요청 하나라 필드 여러 개를 걸면 순차 대기가 가장 길게 체감되는
     * 경로이고, 그동안 취소할 길이 없었다.
     */
    @Volatile
    private var aiNarrativeBulkCancelled = false

    /** 취소 요청. 즉시 중단이 아니라 **더 시작하지 않음**이다 — 지금 도는 필드는 끝까지 받는다. */
    fun cancelAiNarrativeBulkRun() { aiNarrativeBulkCancelled = true }

    /**
     * 일괄 초안 실행 — 대상마다 요청 하나를 **순차로** 보낸다.
     *
     * 순차인 이유는 둘이다. ① 결정적 실패(키 없음·한도 초과)를 만나면 남은 필드를 보내지
     * 않아야 하는데, 병렬로 띄우면 그 판정이 서기 전에 이미 다 나가 **같은 실패를 필드 수만큼
     * 결제한다.** ② 프로바이더의 분당 요청 제한에 스스로 걸리지 않는다.
     *
     * **부분 성공을 반드시 들고 나온다** — 3번째에서 죽어도 1·2번의 응답은 이미 결제된 것이라
     * 버리지 않는다(R-38 ②가 이미 겪은 자리다).
     *
     * @return 이미 실행 중이면 false — 호출측이 알린다(무통보 무시 금지).
     */
    fun runAiNarrativeBulk(
        aiContext: com.novelcharacter.app.ai.CharacterFieldAiSuggester.CharacterAiContext,
        characterId: Long,
        targets: List<com.novelcharacter.app.ai.NarrativeFieldAiWriter.BulkDraftTarget>,
        length: com.novelcharacter.app.ai.NarrativeFieldAiWriter.Length,
        imagePaths: List<String> = emptyList()
    ): Boolean {
        if (aiNarrativeBulkRunning.value == true || aiNarrativeBulkResult.value != null) return false
        if (targets.isEmpty() || recoverAiNarrativeBulk(characterId)) return false
        narrativeBulkRequests=targets.associate { it.fieldId to NarrativeRequest(aiContext,it.fieldId,
            characterId,it.spec,NarrativeFieldAiWriter.Mode.DRAFT,length,imagePaths,NarrativeFieldAiWriter.BULK_DRAFT_VARIANTS) }
        val initial=AiNarrativeBulkRun(emptyList(),targets.map { it.spec.name },length,
            pendingIds=targets.map { it.fieldId })
        if (!saveBulkReview(initial, true)) return false
        return executeNarrativePending(initial, initial.pendingIds)
    }

    /** Only the explicitly selected, never-sent IDs may enter this loop. */
    fun resumeAiNarrativeBulk(selectedIds: Set<Long>): Boolean {
        if (aiNarrativeBulkRunning.value == true || aiNarrativeRunning.value == true) return false
        val run=aiNarrativeBulkResult.value ?: return false
        val selected=com.novelcharacter.app.ai.NarrativeResumePlan.select(run.pendingIds,
            run.items.map { it.fieldId }, run.uncertainIds, selectedIds)
        if (selected.isEmpty() || selected.any { it !in narrativeBulkRequests }) return false
        if (!saveBulkReview(run, true)) return false
        return executeNarrativePending(run, selected)
    }

    private fun executeNarrativePending(initial: AiNarrativeBulkRun, ids: List<Long>): Boolean {
        if(!bulkSlot.beginRequest()) return false
        aiNarrativeBulkCancelled=false
        aiNarrativeBulkProgress.value=0 to ids.size
        aiNarrativeBulkRunning.value=true
        viewModelScope.launch {
            var run=initial.copy(runFailure=null)
            try {
                val writer=NarrativeFieldAiWriter(com.novelcharacter.app.ai.AiService(getApplication()))
                val settings=com.novelcharacter.app.ai.AiPromptSettings(getApplication())
                for ((index,id) in ids.withIndex()) {
                    if (aiNarrativeBulkCancelled || bulkSlot.failed) break
                    val request=narrativeBulkRequests.getValue(id)
                    val spec=withStyleSamples(request.spec,id,request.characterId)
                    val prepared=com.novelcharacter.app.util.AiImagePreparer.prepare(request.imagePaths,app.filesDir)
                    val pending=run.pendingIds.filter { it!=id }
                    val sending=run.copy(pendingIds=pending,uncertainIds=listOf(id),
                        notRequested=pending.map { narrativeBulkRequests.getValue(it).spec.name })
                    // Persist before dispatch: a killed in-flight request is never called 'not sent'.
                    if (!saveBulkReview(sending,true)) break
                    run=sending
                    val outcome=writer.write(request.context,spec,request.mode,request.length,
                        NarrativeFieldAiWriter.BULK_DRAFT_VARIANTS,settings.creativity,prepared.images,
                        settings.asTemplateSource()) { com.novelcharacter.app.ai.AiErrorMessages.of(getApplication(),it) }
                    run=run.copy(items=run.items + AiNarrativeBulkItem(id,request.spec.name,
                        outcome.copy(failures=outcome.failures + imageNotices(prepared))),uncertainIds=emptyList())
                    if (!saveBulkReview(run,true)) break
                    aiNarrativeBulkProgress.value=(index+1) to ids.size
                    if (outcome.terminalFailure) break
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                run=run.copy(runFailure=INTERRUPTED_REVIEW)
                throw e
            } catch (_: Exception) {
                run=run.copy(runFailure="서술형 요청을 마치지 못했습니다. 연결과 AI 설정을 확인하세요.")
            } finally {
                val uncertain=run.uncertainIds.map { id -> AiNarrativeBulkItem(id,
                    narrativeBulkRequests.getValue(id).spec.name,NarrativeFieldAiWriter.WriteOutcome(
                        emptyList(),0,listOf(INTERRUPTED_REVIEW),emptyList(),false,0,0)) }
                aiNarrativeBulkResult.value=run.copy(items=run.items+uncertain,uncertainIds=emptyList())
                bulkSlot.endRequest()
                aiNarrativeBulkRunning.value=false
                aiNarrativeBulkProgress.value=0 to 0
            }
        }
        return true
    }

    /**
     * 서술형 스펙에 **문체 참고**를 싣는다 — 짧은 값 추천의 '기존 사용값'에 대응하는 서술형판.
     * 값 목록으로는 어투·시점·문장 길이 같은 문체를 전할 수 없어서 같은 필드에 다른 캐릭터가
     * 쓴 글을 소수 싣는다.
     *
     * 자기 자신은 제외한다 — 원문은 이미 [원문] 절에 실리므로 참고로 또 넣으면 토큰만 쓰고
     * 후보가 원문 쪽으로 쏠린다. 개수는 사용자 설정이며 0이면 조회 자체를 건너뛴다
     * (여기서는 정확성에 걸린 것이 없어 짧은 값 경로와 달리 완전히 끌 수 있다).
     * 조회 실패는 작성 자체를 막지 않는다.
     */
    private suspend fun withStyleSamples(
        spec: com.novelcharacter.app.ai.NarrativeFieldAiWriter.FieldSpec,
        fieldId: Long,
        characterId: Long
    ): com.novelcharacter.app.ai.NarrativeFieldAiWriter.FieldSpec {
        val limit = com.novelcharacter.app.ai.AiPromptSettings(getApplication()).styleSampleCount
        if (limit <= 0 || fieldId <= 0) return spec
        val values = try {
            app.database.characterFieldValueDao().getValuesByFieldDef(fieldId)
                .filter { it.characterId != characterId && it.value.isNotBlank() }
                .map { it.value }
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to load style samples for AI narrative", e)
            return spec
        }
        return spec.copy(
            styleSamples = com.novelcharacter.app.ai.NarrativeFieldAiWriter.selectStyleSamples(values, limit)
        )
    }

    /** restricted 입력 모드 위반 검출 — (필드, 위반 토큰) 목록 (검토 A8: 코디네이터 공통 가드용) */
    suspend fun findRestrictedViolations(
        values: List<CharacterFieldValue>
    ): List<Pair<FieldDefinition, List<String>>> = formGates.findRestrictedViolations(values)

    /** restricted 위반 토큰을 라이브러리에 수동 등재 — '추가하고 저장' 교정 경로 */
    suspend fun addRestrictedValuesToLibrary(violations: List<Pair<FieldDefinition, List<String>>>) =
        formGates.addRestrictedValuesToLibrary(violations)

    // ===== 이름은행 연계 (B-124) =====

    /**
     * 저장된 캐릭터 이름을 이름은행과 대조해 사용 링크를 맞춘다 (ⓑ — Q7 확정: 자동 + 고지).
     *
     * 판정은 순수 계층([com.novelcharacter.app.util.NameBankMatch])이 하고 여기서는 **읽고
     * 쓰기만** 한다. 조회와 쓰기가 한 트랜잭션인 이유는 *풀고 거는 것이 한 사실*이라서다 —
     * 갈라지면 이름을 바꾼 저장이 옛 링크만 풀고 새 링크를 못 건 상태로 남을 수 있다.
     *
     * **실패해도 저장을 되돌리지 않는다** — 캐릭터는 이미 저장됐고 은행 링크는 부가 정보다.
     * 다만 조용히 넘기지도 않는다: 호출측이 [NameBankLinkOutcome]으로 결과를 받아 한 줄 고지한다.
     *
     * @param requestedEntryId 편집 폼의 [은행] 시트에서 고른 엔트리(ⓐ). 없으면 자동 대조만.
     */
    suspend fun applyNameBankLink(
        characterId: Long,
        savedName: String,
        requestedEntryId: Long?
    ): NameBankLinkOutcome = app.database.withTransaction {
        val candidates = app.nameBankRepository.findByName(savedName)
        val linked = app.nameBankRepository.getEntriesUsedByCharacter(characterId)
        // **이름으로 거르기 전의 실물을 넘긴다** — 그래야 판정이 *사라졌다*와 *이름을 고쳐
        // 적어 무의미해졌다*를 가른다(둘을 뭉뚱그리면 화면이 없는 사실을 말한다).
        val requested = requestedEntryId?.let { id ->
            candidates.firstOrNull { it.id == id }
                ?: app.nameBankRepository.getByIds(listOf(id)).firstOrNull()
        }
        val plan = com.novelcharacter.app.util.NameBankMatch.planOnSave(
            savedName = savedName,
            characterId = characterId,
            requested = requested,
            candidates = candidates,
            currentlyLinked = linked
        )
        for (id in plan.releaseEntryIds) app.nameBankRepository.markNameBankAsAvailable(id)
        val linkedName = plan.linkEntryId?.let { id ->
            app.nameBankRepository.markNameBankAsUsed(id, characterId)
            candidates.firstOrNull { it.id == id }?.name
        }
        NameBankLinkOutcome(
            linkedName = linkedName,
            releasedCount = plan.releaseEntryIds.size,
            requestedTaken = plan.requestedTaken,
            requestedMissing = plan.requestedMissing
        )
    }

    /**
     * [은행] 선택 시트의 재료 (ⓐ) — 은행 전체와 *누가 쓰는가*의 이름표.
     *
     * **미사용만 주지 않는다.** 사용 중인 것도 보여야 사용자가 *"내가 등록한 이름이 왜 없지"*를
     * 겪지 않는다(원칙 04). 고를 수는 있고 사용 표시만 안 옮긴다 — 그 판정은 `NameBankMatch`다.
     */
    suspend fun nameBankPickerData(): Pair<List<com.novelcharacter.app.data.model.NameBankEntry>, Map<Long, String>> {
        val entries = app.database.nameBankDao().getAllNamesList()
        val usedIds = entries.mapNotNull { it.usedByCharacterId }.toSet()
        val names = if (usedIds.isEmpty()) emptyMap() else
            characterRepository.getAllCharactersList()
                .filter { it.id in usedIds }
                .associate { it.id to it.name }
        return entries to names
    }

    /** 역방향 담기 (ⓐ) — 폼의 이름을 은행에 넣는다. 성별은 GENDER 역할 필드의 현재 값을 그대로 싣는다. */
    suspend fun saveNameToBank(name: String, gender: String) {
        app.nameBankRepository.insertNameBankEntry(
            com.novelcharacter.app.data.model.NameBankEntry(name = name.trim(), gender = gender.trim())
        )
    }

    /**
     * 이 캐릭터의 **사망 이력 연동** 현재 값 — 폼이 토글 버튼을 세울 때 읽는다.
     *
     * 캐릭터별 행이 없으면 사망연도 필드 설정을 따른다([DeathWhileAliveLink.enabled]).
     */
    suspend fun deathWhileAliveLinkedFor(
        characterId: Long,
        fields: List<com.novelcharacter.app.data.model.FieldDefinition>
    ): Boolean = semanticSyncHelper.isDeathWhileAliveLinked(characterId, fields)

    /**
     * 폼이 그린 토글을 **저장 뒤에** 반영한다 (요청 ③④).
     *
     * **저장 뒤인 근거는 [CharacterSaveCoordinator.syncNameBankLink]와 같다** — 신규 캐릭터는
     * 그 전까지 id가 없어 걸 자리가 없다. 그래서 값·본체가 들어간 다음 토글을 적고, 켬이면
     * 동기화를 한 번 더 돌려 그 자리에서 이력이 서게 한다.
     *
     * **값이 그대로면 아무것도 하지 않는다** — 흔한 경로가 그쪽이고(토글을 건드리지 않은
     * 저장), 그때 동기화를 또 돌리면 모든 저장이 질의를 두 벌 친다.
     *
     * @param linked 폼의 토글 값. `null`이면 토글이 없었다(사망연도 필드가 폼에 없거나 설정이 끔).
     */
    suspend fun applyDeathWhileAliveLink(characterId: Long, linked: Boolean?) {
        if (linked == null || characterId <= 0) return
        val universeId = getUniverseIdForCharacter(characterId)
        val fields = universeRepository.getFieldsForCharacterScope(universeId)
        if (semanticSyncHelper.isDeathWhileAliveLinked(characterId, fields) == linked) return
        semanticSyncHelper.setDeathWhileAliveLinked(characterId, linked)
        if (linked) {
            // 켬은 **다음 동기화가** 이력을 세운다 — 여기서 그 한 번을 돌린다.
            // (끔은 [SemanticFieldSyncHelper.setDeathWhileAliveLinked]가 이미 자동 등록분을 거뒀다.)
            semanticSyncHelper.syncFieldToStateChange(
                characterId, fields, characterRepository.getValuesByCharacterList(characterId)
            )
        }
    }

    /** restricted 필드의 허용 값 미리보기 (다이얼로그 안내용) */
    suspend fun allowedValuesPreview(fieldDefId: Long, limit: Int = 10): List<String> =
        app.database.fieldValueEntryDao().getByField(fieldDefId).map { it.value }.take(limit)

    /**
     * 값 라이브러리 제안 배치 조회 — 필드별 비숨김 엔트리 (usageCount 내림차순).
     *
     * **구역을 묻지 않는다**(B-129 확장) — 종전의 세계관 단위 질의는 전역 구역에서
     * 원리적으로 빈 목록이었다. 근거는 `FieldValueLibraryRepository.suggestionsForFields`.
     */
    suspend fun getLibrarySuggestionsForFields(
        fieldDefIds: Collection<Long>
    ): Map<Long, List<com.novelcharacter.app.data.model.FieldValueEntry>> =
        app.fieldValueLibraryRepository.suggestionsForFields(fieldDefIds)

    suspend fun saveAllFieldValues(characterId: Long, values: List<CharacterFieldValue>) {
        characterRepository.saveAllFieldValues(characterId, values)
        // **무소속도 동기화한다** — `null`은 전역 구역이라는 뜻이다(B-119 확장).
        // 종전의 `if (universeId != null)` 가드가 무소속 캐릭터를 통째로 빼고 있었다.
        semanticSyncHelper.syncFieldToStateChange(
            characterId, getUniverseIdForCharacter(characterId), values
        )
    }

    /** @return 폼이 커버하지 않아 보존된 필드값 개수 (N2 — 호출부가 고지에 쓴다) */
    suspend fun updateCharacterWithFields(
        character: Character,
        values: List<CharacterFieldValue>,
        coveredFieldDefinitionIds: Set<Long>? = null
    ): Int {
        val preserved = characterRepository.updateCharacterWithFields(
            character, values, coveredFieldDefinitionIds
        )
        // **폼이 그린 칸의 범위를 함께 넘긴다** — 그 안에서 빈 채로 돌아온 시맨틱 필드는
        // *사용자가 비운 것*이다(값 저장 규약이 이미 그렇게 읽는다). 안 넘기면 생일을
        // 지워도 `__birth`가 남아 알림·홈 배너·위젯이 계속 울린다.
        //
        // **무소속(`universeId == null`)도 지난다** — 전역 구역의 필드로 돈다. 종전 가드가
        // 그 캐릭터들을 빼고 있어, 무소속에서는 생일을 *적어도* `__birth`가 안 생기고
        // *지워도* 남았다(양쪽 다 이 한 자리에 걸려 있었다).
        semanticSyncHelper.syncFieldToStateChange(
            character.id, getUniverseIdForCharacter(character.id), values,
            clearableFieldIds = coveredFieldDefinitionIds
        )
        return preserved
    }

    /**
     * 세계관을 떠나 무소속이 되는 저장 (B-128 반대 방향).
     *
     * 세력 소속·스냅샷을 건드리지 않는 것이 [updateCharacterAcrossUniverse]와 다른 점이다 —
     * 이탈은 이동이 아니고, 확정이 정한 것은 값의 처분뿐이다.
     *
     * **시맨틱 동기화는 이탈 뒤에도 돈다 — 무소속에는 전역 구역이 있다**(B-119 확장).
     * 종전 주석은 *"세계관 스코프가 있어야 성립하므로 부르지 않는다"*였는데, 그 전제가 낡았다.
     * 이탈은 값을 전역 필드로 **이관하므로**(`GlobalScopeFieldMove`), 이관 뒤의 값이 곧
     * 이 캐릭터의 현재 사실이고 파생 이력은 그 값에서 나와야 한다.
     *
     * ⚠️ **여기서는 *비움*을 판정하지 않는다**(`clearableFieldIds`를 넘기지 않는다). 폼이 그린
     * 칸의 id는 **떠나기 전 세계관의 것**이고 값은 방금 전역 필드로 옮겨 갔으므로, 그대로
     * 넘기면 [SemanticClearPlan]이 교집합을 못 찾아 아무 판정도 못 한다 — 넘기는 시늉만 된다.
     * 그래서 이 경로는 **세우기만 한다.** 남은 자리: 이탈 저장에서 생일을 함께 비우면 `__birth`가
     * 남는다(형제 [updateCharacterWithFields]는 그것을 막는다). 옮긴 id를 저장소가 돌려주면
     * 그때 닫을 수 있다.
     *
     * @return 이어 준 수 · 보관한 수 · 폼 밖이라 보존된 수 — 호출부가 고지에 쓴다.
     */
    suspend fun updateCharacterLeavingUniverse(
        character: Character,
        values: List<CharacterFieldValue>,
        coveredFieldDefinitionIds: Set<Long>?
    ): com.novelcharacter.app.data.repository.CharacterRepository.LeaveUniverseResult {
        val result =
            characterRepository.updateCharacterLeavingUniverse(character, values, coveredFieldDefinitionIds)
        // 이관된 **최종 값**으로 돈다 — 넘겨받은 `values`는 옛 세계관 필드를 가리킨다.
        val stored = characterRepository.getValuesByCharacterList(character.id)
        semanticSyncHelper.syncFieldToStateChange(character.id, null, stored)
        return result
    }

    private suspend fun getUniverseIdForCharacter(characterId: Long): Long? {
        val character = characterRepository.getCharacterById(characterId) ?: return null
        val novelId = character.novelId ?: return null
        val novel = novelRepository.getNovelById(novelId) ?: return null
        return novel.universeId
    }

    /** 작품 id → 세계관 id (없으면 null). 편집화면 세계관 이동 감지용. */
    suspend fun universeIdForNovel(novelId: Long?): Long? {
        val id = novelId ?: return null
        return novelRepository.getNovelById(id)?.universeId
    }

    /** 세계관 이동 시 유실될 필드값·세력 소속 수를 미리 센다(확인 다이얼로그·고지용, 파괴 없음). */
    suspend fun countCrossUniverseLoss(characterId: Long, newUniverseId: Long) =
        characterRepository.countCrossUniverseLoss(characterId, newUniverseId)

    /**
     * 편집화면에서 다른 세계관으로 이동 저장. 같은 이름 필드는 이관, 대응 없는 값·세력은 스냅샷(되돌리기) 후 제거.
     * 저장된 최종 값으로 시맨틱 필드 동기화까지 정규 경로로 수행한다.
     */
    suspend fun updateCharacterAcrossUniverse(
        character: Character,
        values: List<CharacterFieldValue>,
        newUniverseId: Long
    ): com.novelcharacter.app.data.repository.UniverseMoveCounts {
        val counts = characterRepository.updateCharacterAcrossUniverse(character, values, newUniverseId)
        val stored = characterRepository.getValuesByCharacterList(character.id)
        semanticSyncHelper.syncFieldToStateChange(character.id, newUniverseId, stored)
        return counts
    }

    // ===== 나이-출생연도 불일치 감지 =====

    /**
     * 저장 전 나이-출생연도 불일치를 감지한다.
     * 둘 다 값이 있고 standardYear와 맞지 않을 때만 conflict 반환.
     * @param novelId 캐릭터가 속한 작품 ID (신규 캐릭터용 — DB 조회 없이 직접 전달)
     * @param characterId 기존 캐릭터 ID (연동 확인용, 신규면 -1)
     */
    suspend fun detectAgeLinkageConflict(
        novelId: Long?,
        characterId: Long,
        fieldValues: List<CharacterFieldValue>
    ): AgeLinkageConflict? = formGates.detectAgeLinkageConflict(novelId, characterId, fieldValues)

    /**
     * 기준연도 변경 옵션 선택 시: novel.standardYear 업데이트 + 다른 캐릭터 일괄 재계산.
     */
    suspend fun applyStandardYearChange(novelId: Long, oldStdYear: Int, newStdYear: Int) {
        val novel = novelRepository.getNovelById(novelId) ?: return
        val updatedNovel = novel.copy(standardYear = newStdYear)
        novelRepository.updateNovel(updatedNovel)
        standardYearSyncHelper.onStandardYearChanged(updatedNovel, oldStdYear, newStdYear)
    }

    private val standardYearSyncHelper = StandardYearSyncHelper(characterRepository, universeRepository)

    // ===== 어시스턴트 교정(Phase A2) — 저장된 캐릭터를 정규 경로로 그 자리에서 고친다 =====

    /** 나이-출생연도 교정 선택지(편집화면 다이얼로그의 라디오 순서와 동일: 0/1/2). */
    enum class AgeResolution { BIRTH_YEAR, AGE, STANDARD_YEAR }

    /**
     * 저장된 캐릭터의 나이-출생연도 모순을 라이브로 재검출한다(스냅샷이 낡았을 수 있으므로).
     * 이미 해결됐으면 null.
     */
    suspend fun detectAgeLinkageConflictForCharacter(characterId: Long): AgeLinkageConflict? =
        formGates.detectAgeLinkageConflictForCharacter(characterId)

    /**
     * 모순을 사용자가 고른 방식으로 교정한다. 편집화면과 동일 규칙을 정규 메서드로만 반영:
     * 출생/나이 변경은 [saveAllFieldValues](내부에서 semanticSync 실행), 기준연도 변경은
     * [applyStandardYearChange](작품 전체 재계산). 직접 sync를 손대지 않아 편집 경로와 로직이 일치한다.
     */
    suspend fun resolveAgeLinkage(characterId: Long, conflict: AgeLinkageConflict, choice: AgeResolution) {
        // 단일 트랜잭션 — 필드 저장/시맨틱 동기화, 기준연도 변경 시 작품 전체 재계산이 원자적으로 커밋된다.
        // 어시스턴트 교정이 프래그먼트 스코프에서 실행돼 중간 취소돼도 부분 적용으로 캐스트가 어긋나지 않게(P1-B).
        app.database.withTransaction {
            when (choice) {
                AgeResolution.BIRTH_YEAR -> {
                    val values = characterRepository.getValuesByCharacterList(characterId).toMutableList()
                    upsertFieldValueInList(values, characterId, conflict.birthYearFieldId, conflict.suggestedBirthYear.toString())
                    saveAllFieldValues(characterId, values)
                }
                AgeResolution.AGE -> {
                    val values = characterRepository.getValuesByCharacterList(characterId).toMutableList()
                    upsertFieldValueInList(values, characterId, conflict.ageFieldId, conflict.expectedAge.toString())
                    saveAllFieldValues(characterId, values)
                }
                AgeResolution.STANDARD_YEAR -> {
                    applyStandardYearChange(conflict.novelId, conflict.currentStdYear, conflict.suggestedStdYear)
                }
            }
        }
    }

    private fun upsertFieldValueInList(
        values: MutableList<CharacterFieldValue>, characterId: Long, fieldDefId: Long, value: String
    ) {
        val idx = values.indexOfFirst { it.fieldDefinitionId == fieldDefId }
        if (idx >= 0) {
            values[idx] = values[idx].copy(value = value)
        } else {
            values.add(CharacterFieldValue(characterId = characterId, fieldDefinitionId = fieldDefId, value = value))
        }
    }

    /**
     * 미배정 캐릭터를 작품에 배정한다 — **이동 셈을 돌려준다**(캐릭터가 없으면 null).
     *
     * 정규 경로(`batchChangeNovel`)를 지나므로 세계관이 바뀌면 고아 필드값·세력 소속 정리와
     * `updatedAt` 갱신까지 일관 처리된다. 캐릭터가 이미 삭제됐으면 `null`이다 — 호출부가
     * *"성공"* 오알림을 내지 않도록.
     *
     * **종전에는 `Boolean`이었고 그것이 결함이었다.** `batchChangeNovel`은
     * [UniverseMoveCounts]를 내는데(이관·제거·보관 수) 이 함수가 그것을 **버렸다.**
     * 미배정 캐릭터는 세계관을 떠나며 남긴 값을 들고 있을 수 있고(B-128이 일부러 보존하는
     * 정상 상태다), 작품에 배정하는 순간 그 값이 새 세계관 정의로 이관되거나 **제거된다.**
     * 화면은 *"OO을(를) '작품'에 배정했습니다"*만 말했으니 **유실이 조용히 삼켜졌다.**
     *
     * 일괄 편집 쪽은 같은 저장소 함수를 부르면서 그 셈을 끝까지 나른다 —
     * `BatchEditViewModel.changeNovel`의 주석이 *"counts.move를 반드시 전달 — 누락하면 …
     * 유실이 조용히 삼켜진다(변수 제어)"*라고 적어 두었다. 도우미 경로만 그 밖이었다.
     */
    suspend fun assignNovel(characterId: Long, novelId: Long): com.novelcharacter.app.data.repository.UniverseMoveCounts? {
        if (characterRepository.getCharacterById(characterId) == null) return null
        return characterRepository.batchChangeNovel(listOf(characterId), novelId)
    }

    /** 캐릭터가 속한 세계관의 관계 유형 목록을 반환 (세계관 미배정 시 기본 유형) */
    suspend fun getRelationshipTypesForCharacter(characterId: Long): List<String> {
        val universeId = getUniverseIdForCharacter(characterId) ?: return Universe.DEFAULT_RELATIONSHIP_TYPES
        val universe = universeRepository.getUniverseById(universeId) ?: return Universe.DEFAULT_RELATIONSHIP_TYPES
        return universe.getRelationshipTypes()
    }

    suspend fun insertCharacterSuspend(character: Character): Long =
        characterRepository.insertCharacter(character)

    // ===== CharacterStateChange =====
    fun getChangesByCharacter(characterId: Long): LiveData<List<CharacterStateChange>> =
        characterRepository.getChangesByCharacter(characterId)

    suspend fun getChangesUpToYear(characterId: Long, year: Int): List<CharacterStateChange> =
        characterRepository.getChangesUpToYear(characterId, year)

    suspend fun getChangesByCharacterList(characterId: Long): List<CharacterStateChange> =
        characterRepository.getChangesByCharacterList(characterId)

    fun insertStateChange(change: CharacterStateChange) = viewModelScope.launch {
        try {
            characterRepository.insertStateChange(change)
            syncStateChangeToField(change)
            reportResult(_result, OpResult.success(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_state_change_added)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to insert state change", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_state_change_add_failed), e.message))
        }
    }

    fun updateStateChange(change: CharacterStateChange) = viewModelScope.launch {
        try {
            characterRepository.updateStateChange(change)
            syncStateChangeToField(change)
            reportResult(_result, OpResult.success(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_state_change_updated)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to update state change", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_state_change_update_failed), e.message))
        }
    }

    private suspend fun syncStateChangeToField(change: CharacterStateChange) {
        if (change.fieldKey != CharacterStateChange.KEY_BIRTH && change.fieldKey != CharacterStateChange.KEY_DEATH) return
        val universeId = getUniverseIdForCharacter(change.characterId) ?: return
        semanticSyncHelper.syncStateChangeToField(change.characterId, universeId, change)
    }

    fun deleteStateChange(change: CharacterStateChange) = viewModelScope.launch {
        try {
            characterRepository.deleteStateChange(change)
            reportResult(_result, OpResult.success(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_state_change_deleted)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to delete state change", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_state_change_delete_failed), e.message))
        }
    }

    // ===== 명대사 (사용자 요청 2026.08.20) =====

    fun getQuotesByCharacter(characterId: Long): LiveData<List<CharacterQuote>> =
        characterRepository.getQuotesByCharacter(characterId)

    /** 이 캐릭터의 명대사 수 — 상세 화면의 개별 통계가 쓴다(원칙 02: 모든 자료가 분석에 든다). */
    suspend fun countQuotes(characterId: Long): Int =
        characterRepository.getQuotesByCharacterList(characterId).size

    fun insertQuote(quote: CharacterQuote) = viewModelScope.launch {
        try {
            characterRepository.insertQuote(quote)
            reportResult(_result, OpResult.success(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_quote_added)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to insert quote", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_quote_add_failed), e.message))
        }
    }

    fun updateQuote(quote: CharacterQuote) = viewModelScope.launch {
        try {
            characterRepository.updateQuote(quote)
            reportResult(_result, OpResult.success(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_quote_updated)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to update quote", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_quote_update_failed), e.message))
        }
    }

    fun deleteQuote(quote: CharacterQuote) = viewModelScope.launch {
        try {
            characterRepository.deleteQuote(quote)
            reportResult(_result, OpResult.success(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_quote_deleted)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to delete quote", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_quote_delete_failed), e.message))
        }
    }

    /**
     * 드래그로 바뀐 차례를 쓴다.
     *
     * **성공을 알리지 않는다** — 화면에서 이미 줄이 옮겨져 있어 알림이 사실을 더하지 않고,
     * 한 번 끌 때마다 스낵바가 뜨면 그 자체가 마찰이다(원칙 04). 실패는 반드시 말한다:
     * 그때는 **화면과 저장된 것이 갈려** 사용자가 모르면 다음에 열었을 때 차례가 되돌아 있다.
     */
    fun updateQuoteOrders(quotes: List<CharacterQuote>) = viewModelScope.launch {
        try {
            characterRepository.updateQuoteOrders(quotes)
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to reorder quotes", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_quote_reorder_failed), e.message))
        }
    }

    // ===== Relationships =====
    fun getRelationshipsForCharacter(characterId: Long): LiveData<List<CharacterRelationship>> =
        characterRepository.getRelationshipsForCharacter(characterId)

    fun insertRelationship(relationship: CharacterRelationship) = viewModelScope.launch {
        try {
            characterRepository.insertRelationship(relationship)
            reportResult(_result, OpResult.success(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_added)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to insert relationship", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_add_failed), e.message))
        }
    }

    fun updateRelationship(relationship: CharacterRelationship) = viewModelScope.launch {
        try {
            characterRepository.updateRelationship(relationship)
            reportResult(_result, OpResult.success(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_updated)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to update relationship", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_update_failed), e.message))
        }
    }

    fun deleteRelationshipById(id: Long) = viewModelScope.launch {
        try {
            characterRepository.deleteRelationshipById(id)
            reportResult(_result, OpResult.success(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_deleted)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to delete relationship", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_delete_failed), e.message))
        }
    }

    suspend fun getRelationshipsForCharacterList(characterId: Long): List<CharacterRelationship> =
        characterRepository.getRelationshipsForCharacterList(characterId)

    suspend fun getRelationshipById(id: Long): CharacterRelationship? =
        characterRepository.getRelationshipById(id)

    /**
     * 관계 등록 창의 **호칭 추천 재료** — 이미 쓰고 있는 짝(많이 쓴 것 먼저).
     *
     * 실패하면 빈 목록이다 — 추천은 편의이고, 그것이 없다고 관계를 못 적게 만들지 않는다.
     */
    suspend fun getRelationshipLabelPairsInUse(): List<RelationshipLabels.Pair> = try {
        characterRepository.getRelationshipLabelPairsInUse().map {
            RelationshipLabels.Pair(it.labelA.orEmpty(), it.labelB.orEmpty())
        }
    } catch (e: Exception) {
        Log.e("CharacterViewModel", "Failed to load relationship label pairs", e)
        emptyList()
    }

    fun updateRelationshipOrders(relationships: List<CharacterRelationship>) = viewModelScope.launch {
        try {
            characterRepository.updateRelationshipOrders(relationships)
            // 재정렬은 초고빈도 조작 — 성공 무통보, 실패만 알림 (원칙 04)
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to update relationship orders", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_reorder_failed), e.message))
        }
    }

    suspend fun getAllCharactersList(): List<Character> =
        characterRepository.getAllCharactersList()

    suspend fun getAllCharactersByName(name: String): List<Character> =
        characterRepository.getAllCharactersByName(name)

    suspend fun getCharactersByNovelList(novelId: Long): List<Character> =
        characterRepository.getCharactersByNovelList(novelId)

    suspend fun getCharactersByUniverseList(universeId: Long): List<Character> =
        characterRepository.getCharactersByUniverseList(universeId)

    // ===== RelationshipChanges =====
    fun getRelationshipChanges(relationshipId: Long): LiveData<List<CharacterRelationshipChange>> =
        characterRepository.getRelationshipChanges(relationshipId)

    suspend fun getRelationshipChangesList(relationshipId: Long): List<CharacterRelationshipChange> =
        characterRepository.getRelationshipChangesList(relationshipId)

    fun insertRelationshipChange(change: CharacterRelationshipChange) = viewModelScope.launch {
        try {
            characterRepository.insertRelationshipChange(change)
            reportResult(_result, OpResult.success(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_change_added)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to insert relationship change", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_change_add_failed), e.message))
        }
    }

    fun updateRelationshipChange(change: CharacterRelationshipChange) = viewModelScope.launch {
        try {
            characterRepository.updateRelationshipChange(change)
            reportResult(_result, OpResult.success(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_change_updated)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to update relationship change", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_change_update_failed), e.message))
        }
    }

    fun deleteRelationshipChange(change: CharacterRelationshipChange) = viewModelScope.launch {
        try {
            characterRepository.deleteRelationshipChange(change)
            reportResult(_result, OpResult.success(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_change_deleted)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to delete relationship change", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_RELATIONSHIP,
                app.getString(R.string.result_relationship_change_delete_failed), e.message))
        }
    }

    suspend fun getEventsForNovelList(novelId: Long): List<TimelineEvent> =
        timelineRepository.getEventsByNovelList(novelId)

    // ===== Tags =====
    fun getTagsByCharacter(characterId: Long): LiveData<List<CharacterTag>> =
        characterRepository.getTagsByCharacter(characterId)

    suspend fun getTagsByCharacterList(characterId: Long): List<CharacterTag> =
        characterRepository.getTagsByCharacterList(characterId)

    suspend fun getAllDistinctTags(): List<String> =
        characterRepository.getAllDistinctTags()

    fun deleteAllTagsByCharacter(characterId: Long) = viewModelScope.launch {
        try {
            characterRepository.deleteAllTagsByCharacter(characterId)
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to delete tags", e)
        }
    }

    fun insertTags(tags: List<CharacterTag>) = viewModelScope.launch {
        try {
            characterRepository.insertTags(tags)
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to insert tags", e)
        }
    }

    suspend fun deleteAllTagsByCharacterSuspend(characterId: Long) =
        characterRepository.deleteAllTagsByCharacter(characterId)

    suspend fun insertTagsSuspend(tags: List<CharacterTag>) =
        characterRepository.insertTags(tags)

    suspend fun replaceAllTagsSuspend(characterId: Long, tags: List<CharacterTag>) =
        characterRepository.replaceAllTagsForCharacter(characterId, tags)


    fun updateCharacterDisplayOrders(orderedIds: List<Long>) = viewModelScope.launch {
        try {
            characterRepository.updateCharacterDisplayOrders(orderedIds)
            // 재정렬은 초고빈도 조작 — 성공 무통보, 실패만 알림 (원칙 04)
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to update display orders", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_character_reorder_failed), e.message))
        }
    }

    fun togglePin(character: Character) = viewModelScope.launch {
        try {
            characterRepository.setPinned(character.id, !character.isPinned)
            // 핀 토글은 초고빈도 조작 — 성공 무통보, 실패만 알림 (원칙 04)
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to toggle pin", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_CHARACTER,
                app.getString(R.string.result_character_pin_failed), e.message))
        }
    }

    fun recordRecentActivity(characterId: Long, name: String) = viewModelScope.launch {
        try {
            recentActivityDao.upsert(
                RecentActivity(entityType = RecentActivity.TYPE_CHARACTER, entityId = characterId, title = name)
            )
            recentActivityDao.trimToMax(RecentActivity.MAX_ENTRIES)
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to record recent activity", e)
        }
    }

    // ===== 편집창 추천 이미지 (G3) =====

    /** 추천 후보 묶음: 미배정 라이브러리 이미지 + 링크 확장용 전체 메타. */
    data class RecommendationData(
        val candidates: List<com.novelcharacter.app.util.ImageRecommendationHelper.Candidate>,
        val metas: List<com.novelcharacter.app.util.ImageLinkResolver.Meta>
    )

    /**
     * 추천 후보 1회 페치(D9): 전 엔티티(캐릭터·작품·세계관)의 imagePaths 소유 집합을 1회 구성한 뒤,
     * 소유자 0이면서 파일이 존재하는 라이브러리(meta) 이미지에 태그를 조인해 돌려준다.
     * 이후 태그 변경·attach 시 재매칭은 인메모리로만 수행한다(호출부 계약 — 오픈 동기 비용 0).
     */
    suspend fun getRecommendationCandidates(): RecommendationData = withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            // 경로 정규화의 단일 소스 (B-106 ⓐ) — 실패 시 원본을 들고 간다.
            fun canonical(p: String): String =
                com.novelcharacter.app.util.ImagePathMatch.canonical(p)

            val gson = com.google.gson.Gson()
            val owned = HashSet<String>()
            fun collect(json: String) {
                if (json.isBlank() || json == "[]") return
                val parsed = try { gson.fromJson(json, Array<String>::class.java) } catch (_: Exception) { null }
                parsed?.forEach { owned.add(canonical(it)) }
            }
            for (c in db.characterDao().getAllCharactersList()) collect(c.imagePaths)
            for (n in db.novelDao().getAllNovelsList()) collect(n.imagePaths)
            for (u in db.universeDao().getAllUniversesList()) collect(u.imagePaths)

            // 존재 필터를 확장용 metas에도 적용 — 링크 그룹에 소실 파일이 있어도
            // 첨부 확장이 죽은 경로를 캐릭터에 끌어들이지 않는다
            val existingMetas = db.imageMetaDao().getAllList().filter { java.io.File(it.path).exists() }
            val tagsByImage = db.imageTagDao().getAllList().groupBy({ it.imageId }, { it.tag })
            val candidates = existingMetas.mapNotNull { meta ->
                if (canonical(meta.path) in owned) return@mapNotNull null
                com.novelcharacter.app.util.ImageRecommendationHelper.Candidate(
                    path = meta.path,
                    tags = tagsByImage[meta.id]?.toSet() ?: emptySet(),
                    linkGroupId = meta.linkGroupId,
                    importedAt = meta.importedAt
                )
            }
            RecommendationData(
                candidates = candidates,
                metas = existingMetas.map { com.novelcharacter.app.util.ImageLinkResolver.Meta(it.path, it.linkGroupId) }
            )
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to load recommendation candidates", e)
            RecommendationData(emptyList(), emptyList())
        }
    }

    // ===== 편집창 라이브러리 피커 =====

    /**
     * 피커에 필요한 것 묶음 — 목록 + 링크 확장용 전체 메타(첨부 시 그룹을 함께 끌어온다).
     *
     * 행 타입은 순수 계층 [com.novelcharacter.app.util.LibraryPickerRow]다 — 선별 규칙이
     * 프로브 범위 밖 화면에 갇히지 않도록 떼어 두었다(그 파일 KDoc 참조).
     */
    data class LibraryPickerData(
        val images: List<com.novelcharacter.app.util.LibraryPickerRow>,
        val metas: List<com.novelcharacter.app.util.ImageLinkResolver.Meta>
    )

    /**
     * 라이브러리 전체를 1회 페치한다 — 이후 검색·필터는 [ImageFilterHelper]로 인메모리 처리한다
     * (추천 스트립과 같은 계약: 오픈 때 한 번만 읽는다).
     *
     * 소유자 이름은 캐릭터·작품·세계관 셋을 모두 훑어 모은다. **파일이 없는 meta는 제외**한다 —
     * 고를 수 없는 것을 보여 주면 고른 뒤에 실패한다.
     */
    suspend fun getLibraryImages(): LibraryPickerData = withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            // 경로 정규화의 단일 소스 (B-106 ⓐ) — 실패 시 원본을 들고 간다.
            fun canonical(p: String): String =
                com.novelcharacter.app.util.ImagePathMatch.canonical(p)

            val gson = com.google.gson.Gson()
            // canonical 경로 → (소유자 이름, 종류). 한 이미지에 여럿이 붙을 수 있다.
            val owners = HashMap<String, MutableList<Pair<String, com.novelcharacter.app.util.ImageFilterHelper.OwnerKind>>>()
            fun collect(json: String, name: String, kind: com.novelcharacter.app.util.ImageFilterHelper.OwnerKind) {
                if (json.isBlank() || json == "[]") return
                val parsed = try { gson.fromJson(json, Array<String>::class.java) } catch (_: Exception) { null }
                parsed?.forEach { raw ->
                    owners.getOrPut(canonical(raw)) { mutableListOf() }.add(name to kind)
                }
            }
            for (c in db.characterDao().getAllCharactersList()) {
                collect(c.imagePaths, c.name, com.novelcharacter.app.util.ImageFilterHelper.OwnerKind.CHARACTER)
            }
            for (n in db.novelDao().getAllNovelsList()) {
                collect(n.imagePaths, n.title, com.novelcharacter.app.util.ImageFilterHelper.OwnerKind.NOVEL)
            }
            for (u in db.universeDao().getAllUniversesList()) {
                collect(u.imagePaths, u.name, com.novelcharacter.app.util.ImageFilterHelper.OwnerKind.UNIVERSE)
            }

            val existingMetas = db.imageMetaDao().getAllList().filter { java.io.File(it.path).exists() }
            val tagsByImage = db.imageTagDao().getAllList().groupBy({ it.imageId }, { it.tag })

            val images = existingMetas.map { meta ->
                val own = owners[canonical(meta.path)].orEmpty()
                com.novelcharacter.app.util.LibraryPickerRow(
                    path = meta.path,
                    tags = tagsByImage[meta.id].orEmpty(),
                    ownerNames = own.map { it.first },
                    ownerKinds = own.mapTo(HashSet()) { it.second },
                    linkGroupId = meta.linkGroupId,
                    importedAt = meta.importedAt
                )
            }
            // 정렬 규칙도 순수 계층이 든다 — 추천과 같은 결이라 두 목록에서 같은 이미지가
            // 다른 자리에 있지 않다.
            val sorted = com.novelcharacter.app.util.LibraryPickerRows.sorted(images)

            LibraryPickerData(
                images = sorted,
                metas = existingMetas.map { com.novelcharacter.app.util.ImageLinkResolver.Meta(it.path, it.linkGroupId) }
            )
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to load library images", e)
            LibraryPickerData(emptyList(), emptyList())
        }
    }

    // ===== Event CRUD (캐릭터 화면에서 사건 생성용) =====
    private val db = app.database

    fun insertEvent(
        event: TimelineEvent,
        characterIds: List<Long>,
        novelIds: List<Long> = emptyList(),
        fieldSubmission: EventFieldValueMerge.Submission? = null
    ) = viewModelScope.launch {
        try {
            val newEventId = db.withTransaction {
                val eventId = timelineRepository.insertEvent(event)
                timelineRepository.updateEventCharacters(eventId, characterIds)
                timelineRepository.updateEventNovels(eventId, novelIds)
                if (fieldSubmission != null) {
                    // 폼의 권한은 렌더한 필드까지(R-5/S-6) — 커버 밖 기존 값은 건드리지 않는다
                    EventFieldValueMerge.saveWithinCover(db.eventFieldValueDao(), eventId, fieldSubmission)
                }
                eventId
            }
            if (fieldSubmission != null) app.fieldValueLibraryRepository.harvestForEvent(newEventId)
            eventStateSync.sync(event, characterIds)
            reportResult(_result, OpResult.success(OpResult.CAT_EVENT,
                app.getString(R.string.result_event_added)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to insert event", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_EVENT,
                app.getString(R.string.result_event_save_failed), e.message))
        }
    }

    fun updateEvent(
        event: TimelineEvent,
        characterIds: List<Long>,
        novelIds: List<Long> = emptyList(),
        fieldSubmission: EventFieldValueMerge.Submission? = null
    ) = viewModelScope.launch {
        try {
            var preservedFieldValues = 0
            db.withTransaction {
                timelineRepository.updateEvent(event)
                timelineRepository.updateEventCharacters(event.id, characterIds)
                timelineRepository.updateEventNovels(event.id, novelIds)
                if (fieldSubmission != null) {
                    // 폼의 권한은 렌더한 필드까지(R-5/S-6) — 커버 밖 기존 값은 건드리지 않는다
                    preservedFieldValues =
                        EventFieldValueMerge.saveWithinCover(db.eventFieldValueDao(), event.id, fieldSubmission)
                }
            }
            // 고지는 커밋 직후, 수확보다 먼저 — 보존은 이미 사실이 됐으므로 수확 실패에 연좌되면 안 된다
            notifyPreservedEventFieldValues(preservedFieldValues)
            if (fieldSubmission != null) app.fieldValueLibraryRepository.harvestForEvent(event.id)
            eventStateSync.sync(event, characterIds)
            reportResult(_result, OpResult.success(OpResult.CAT_EVENT,
                app.getString(R.string.result_event_updated)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to update event", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_EVENT,
                app.getString(R.string.result_event_update_failed), e.message))
        }
    }

    fun updateEventAndShiftOthers(
        event: TimelineEvent,
        characterIds: List<Long>,
        novelIds: List<Long>,
        shiftDirection: ShiftDirection,
        delta: Int,
        originalNovelIds: List<Long>,
        originalUniverseId: Long?,
        fieldSubmission: EventFieldValueMerge.Submission? = null
    ) = viewModelScope.launch {
        try {
            val oldYear = event.year - delta
            var preservedFieldValues = 0
            db.withTransaction {
                timelineRepository.updateEvent(event)
                timelineRepository.updateEventCharacters(event.id, characterIds)
                timelineRepository.updateEventNovels(event.id, novelIds)
                if (fieldSubmission != null) {
                    // 폼의 권한은 렌더한 필드까지(R-5/S-6) — 커버 밖 기존 값은 건드리지 않는다
                    preservedFieldValues =
                        EventFieldValueMerge.saveWithinCover(db.eventFieldValueDao(), event.id, fieldSubmission)
                }

                val scopeEvents = when {
                    originalNovelIds.isNotEmpty() ->
                        originalNovelIds.flatMap { timelineRepository.getEventsByNovelList(it) }
                            .distinctBy { it.id }
                    originalUniverseId != null -> timelineRepository.getEventsByUniverseList(originalUniverseId)
                    else -> timelineRepository.getAllEventsList()
                }.filter { it.id != event.id }

                val eventsToShift = scopeEvents.filter { e ->
                    when (shiftDirection) {
                        ShiftDirection.AFTER -> e.year >= oldYear
                        ShiftDirection.BEFORE -> e.year <= oldYear
                    }
                }

                if (eventsToShift.isNotEmpty()) {
                    val shifted = eventsToShift.mapNotNull { e ->
                        val newYear = e.year.toLong() + delta.toLong()
                        if (newYear in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) {
                            e.copy(year = newYear.toInt())
                        } else null
                    }
                    timelineRepository.updateAllEvents(shifted)

                    // 연표 탭과 **같은 통로**로 한 벌에 동기화한다(단일 소스) — 종전에는
                    // 사건마다 참여 캐릭터를 단건으로 묻고 캐릭터마다 다섯 질의를 쳤다.
                    eventStateSync.syncShifted(shifted)
                }
            }
            // 고지는 커밋 직후, 수확보다 먼저 — 보존은 이미 사실이 됐으므로 수확 실패에 연좌되면 안 된다
            notifyPreservedEventFieldValues(preservedFieldValues)
            if (fieldSubmission != null) app.fieldValueLibraryRepository.harvestForEvent(event.id)
            eventStateSync.sync(event, characterIds)
            reportResult(_result, OpResult.success(OpResult.CAT_EVENT,
                app.getString(R.string.result_event_updated)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to shift events", e)
            // 연쇄 이동은 트랜잭션 하나라 실패하면 **사건 수정 자체가 안 된 것**이다 —
            // 수정 실패 문구를 그대로 쓴다(별도 문구를 두면 같은 사실을 두 가지로 말한다).
            reportResult(_result, OpResult.failure(OpResult.CAT_EVENT,
                app.getString(R.string.result_event_update_failed), e.message))
        }
    }

    /**
     * 커버 밖이라 지우지 않고 남긴 사건 필드값을 알린다(원칙 04 — 유실은 막았으니
     * '존재를 알 수 없는 데이터'가 되지 않게). 다이얼로그는 이미 닫혔으므로 Toast 경로를 쓴다.
     */
    private fun notifyPreservedEventFieldValues(count: Int) {
        if (count <= 0) return
        toastAndLogResult(OpResult.success(OpResult.CAT_EVENT,
            app.getString(R.string.event_field_values_preserved, count)))
    }

    suspend fun getNovelIdsForEvent(eventId: Long) = timelineRepository.getNovelIdsForEvent(eventId)
    /**
     * 사건 폼이 그릴 필드 — **무소속이면 전역 구역이다**(B-258).
     *
     * 캐릭터 화면이 여는 사건 편집 시트도 같은 목록을 봐야 한다 —
     * 갈래의 정본 설명은 [com.novelcharacter.app.ui.timeline.TimelineViewModel.getEventFieldsForUniverse]에 있다.
     */
    suspend fun getEventFieldsForUniverse(universeId: Long?) =
        if (universeId == null) {
            app.defaultFieldTemplateRepository
                .globalFields(com.novelcharacter.app.data.model.FieldDefinition.ENTITY_EVENT)
        } else {
            db.fieldDefinitionDao().getFieldsByUniverseList(universeId, com.novelcharacter.app.data.model.FieldDefinition.ENTITY_EVENT)
        }
    suspend fun getEventFieldValuesForEvent(eventId: Long) =
        db.eventFieldValueDao().getValuesByEventList(eventId)

    /**
     * 사건 편집 자리에서 만든 사건 필드를 심는다(P5) — 연표판([com.novelcharacter.app.ui.timeline.TimelineViewModel])과 같은 규칙.
     * 쓰기를 [viewModelScope]에서 돌리는 이유도 같다(호출자 취소가 삽입을 지우지 않게).
     */
    suspend fun insertEventField(field: com.novelcharacter.app.data.model.FieldDefinition): Long =
        viewModelScope.async { universeRepository.insertField(field) }.await()

    /**
     * 사건 편집 창이 **겹침 검사에 쓸 이웃 사건**을 묻는 통로 — 연표 탭과 같은 세 갈래다
     * (작품 → 세계관 → 전체). 이 화면에서도 사건을 편집할 수 있으므로 같은 통로가 필요하다.
     */
    suspend fun getEventsByNovelList(novelId: Long) = timelineRepository.getEventsByNovelList(novelId)
    suspend fun getEventsByUniverseList(universeId: Long) = timelineRepository.getEventsByUniverseList(universeId)
    suspend fun getAllEventsList() = timelineRepository.getAllEventsList()

    /**
     * 사건 삭제 — 캐릭터 화면에서도 연표 탭과 **같은 경로**로 지운다.
     *
     * 종전에는 사건을 지우려면 반드시 연표 탭으로 가야 했다(원칙 04 — 조작 마찰).
     * 저장소가 휴지통 스냅샷을 남기고, 출생·사망 사건이면 캐릭터 쪽 상태변화 정리를
     * **스냅샷 뒤·삭제 앞에 같은 트랜잭션 안에서** 실행한다(TimelineViewModel과 동일 규약).
     * 순서가 바뀌면 스냅샷이 이미 지워진 이력을 담지 못해 사건만 되살아난다.
     */
    fun deleteEvent(event: TimelineEvent) = viewModelScope.launch {
        try {
            timelineRepository.deleteEvent(event) {
                if (event.eventType == TimelineEvent.TYPE_BIRTH ||
                    event.eventType == TimelineEvent.TYPE_DEATH
                ) {
                    cleanupStateChangesForDeletedEvent(event)
                }
            }
            reportResult(_result, OpResult.success(OpResult.CAT_EVENT,
                app.getString(R.string.result_event_deleted)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to delete event", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_EVENT,
                app.getString(R.string.result_event_delete_failed), e.message))
        }
    }

    /** 출생/사망 사건 삭제 전, 연결된 캐릭터의 상태변화 + 파생 필드값 정리 (TimelineViewModel과 동일). */
    private suspend fun cleanupStateChangesForDeletedEvent(event: TimelineEvent) {
        for (charId in timelineRepository.getCharacterIdsForEvent(event.id)) {
            try {
                val character = characterRepository.getCharacterById(charId) ?: continue
                val novel = character.novelId?.let { novelRepository.getNovelById(it) } ?: continue
                val universeId = novel.universeId ?: continue
                when (event.eventType) {
                    TimelineEvent.TYPE_BIRTH -> semanticSyncHelper.onBirthEventDeleted(charId, universeId)
                    TimelineEvent.TYPE_DEATH -> semanticSyncHelper.onDeathEventDeleted(charId, universeId)
                }
            } catch (e: Exception) {
                Log.w("CharacterViewModel", "Failed to cleanup state changes for character $charId", e)
            }
        }
    }

    /**
     * 이 캐릭터와 사건의 **연결만** 끊는다 — 사건 자체는 남는다.
     *
     * 사건은 여러 캐릭터가 공유하므로 캐릭터 화면의 '삭제'가 곧 전역 삭제가 되면
     * 다른 캐릭터의 연표에서도 사라진다. 둘을 다른 동작으로 갈라 둔다.
     */
    fun unlinkEventFromCharacter(eventId: Long, characterId: Long) = viewModelScope.launch {
        try {
            timelineRepository.unlinkCharacterFromEvent(eventId, characterId)
            reportResult(_result, OpResult.success(OpResult.CAT_EVENT,
                app.getString(R.string.result_event_unlinked)))
        } catch (e: Exception) {
            Log.e("CharacterViewModel", "Failed to unlink event", e)
            reportResult(_result, OpResult.failure(OpResult.CAT_EVENT,
                app.getString(R.string.result_event_unlink_failed), e.message))
        }
    }

    suspend fun getCharacterIdsForEvent(eventId: Long): List<Long> =
        timelineRepository.getCharacterIdsForEvent(eventId)
}
