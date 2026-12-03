package kr.opsalert

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kr.opsalert.classifier.ClassifiedBy
import kr.opsalert.classifier.ConditionSpec
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.Tier
import kr.opsalert.classifier.TagKind
import kr.opsalert.classify.CategoryChoice
import kr.opsalert.classify.ClassificationService
import kr.opsalert.classify.TagService
import kr.opsalert.classify.TaggingRequest
import kr.opsalert.classify.TaggingService
import kr.opsalert.classify.VarCondition
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.MessageSource
import kr.opsalert.data.repo.MessageRepository
import kr.opsalert.data.repo.SettingsRepository
import kr.opsalert.sms.IncomingMessage
import kr.opsalert.sms.IngestPipeline
import kr.opsalert.sms.IngestResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TaggingFlowTest {
    private lateinit var db: AppDatabase
    private lateinit var pipeline: IngestPipeline
    private lateinit var tagging: TaggingService
    private val sender = "15880000"
    private lateinit var graph: TestGraph

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .addCallback(AppDatabase.seedCallback).allowMainThreadQueries().build()
        val settings = SettingsRepository(context)
        settings.currentSenders().forEach { settings.removeSender(it) }
        settings.addSender(sender)
        graph = TestGraph(db, settings)
        pipeline = graph.pipeline
        tagging = graph.tagging
    }

    @After
    fun tearDown() = db.close()

    private var clock = 1000L
    private suspend fun ingest(body: String) =
        pipeline.ingest(IncomingMessage(sender, "[Web발신]\n$body", ++clock, clock, MessageSource.SMS)) as IngestResult.Stored

    @Test
    fun taggingMovesMessagesLearnsTagsAndAppliesThemToNewMessages() = runBlocking {
        val a = ingest("[W][10:00:00] [rnexia01] IRS QDepth DUIP1 : 5000 (FS Usage 3 %)")
        ingest("[W][10:00:05] [rnexia01] IRS QDepth DUIP1 : 6000 (FS Usage 3 %)")
        // 세 자리가 달라 자동으로 합쳐지지 않고 따로 미분류 템플릿이 된 문자
        ingest("[W][10:00:09] [rnexia01] IRS QDepth DEID2 : 7000 (Fs usage 4 %)")
        assertEquals(2, db.templateDao().allEnabled().size)

        val draft = tagging.load(a.classification.templateId)!!
        val keys = draft.suggestions.map { it.key.display }
        assertTrue(keys.toString(), keys.containsAll(listOf("서버:rnexia01", "서버군:rnexia*")))
        // 현상은 카테고리 추천, 숫자는 이름 붙은 변수
        assertEquals("큐적체", draft.categoryHints.first().name)
        assertTrue(draft.varDefs.map { it.name }.toString(), "큐길이" in draft.varDefs.map { it.name })

        // 다른 자리를 변수로 바꾸면 다른 미분류 문자 1건도 맞는다
        val edited = draft.template.pattern.replace("DUIP1", "<*>").replace("(FS Usage", "<*> <*>")
        assertEquals(1, tagging.preview(draft.template.id, edited))

        val accepted = draft.suggestions.filter { it.preselected }
        val result = tagging.save(
            TaggingRequest(
                templateId = draft.template.id,
                pattern = edited,
                category = CategoryChoice.New("IRS 큐", Level.M),
                levelOverride = null,
                accepted = accepted,
                rejected = draft.suggestions - accepted.toSet(),
                customTags = listOf("결제"),
                moveMatching = true,
            ),
        )
        assertEquals(1, result.moved)
        assertEquals(1, db.templateDao().allEnabled().size) // 흡수된 미분류 템플릿은 삭제
        val rows = db.messageDao().observeRecent().first()
        assertEquals(3, rows.size)
        assertTrue(rows.all { it.categoryName == "IRS 큐" && it.level == Level.M && it.classifiedBy == ClassifiedBy.TEMPLATE })
        assertTrue(rows.all { r -> listOf("HOST|rnexia01", "CUSTOM|결제").all { it in r.tags.orEmpty() } })
        // "큐" 카테고리를 만들면 큐 급증 조건이 함께 생긴다
        assertTrue(db.conditionDao().all().any { it.condition.name == "큐 급증" && it.condition.categoryId == rows.first().categoryId })
        // 큐 이름(DUIP1/DEID2)이 대상 구분
        assertEquals(setOf("DUIP1", "DEID2"), rows.map { it.targetKey }.toSet())

        // ③ 자동 태그(서버군) 조건: 같은 서버군의 다른 서버에서 온 새 문자는 H
        val group = db.tagDao().find(TagKind.HOST_GROUP, "rnexia*")!!
        graph.monitor.save(ConditionSpec(0, "rnexia 전부 H", tier = Tier.CATEGORY, tagIds = setOf(group.id), level = Level.H))
        val live = ingest("[W][11:00:00] [rnexia07] IRS QDepth DUIP3 : 9000 (FS Usage 5 %)")
        assertEquals(result.templateId, live.classification.templateId)
        assertEquals(Level.H, live.classification.level)
        assertEquals(ClassifiedBy.CONDITION, live.classification.classifiedBy)
        val liveTags = db.tagDao().tagsForMessage(db.messageDao().observeRecent().first().first().id).map { it.key.display }
        assertTrue(liveTags.toString(), "서버군:rnexia*" in liveTags && "서버:rnexia01" !in liveTags)

        // 학습된 태그는 다음 새 유형 추천에서 맨 앞에 체크된 채로 나온다
        val other = ingest("[W][12:00:00] [rnexia03] 디스크 점검 필요")
        val next = tagging.load(other.classification.templateId)!!.suggestions
        assertEquals("서버군:rnexia*", next.first().key.display)
        assertTrue(next.first().knownTagId != null)
    }

    @Test
    fun movingTemplateWithPastMessagesRecomputesLevelAndCategoryDeleteReleasesMessages() = runBlocking {
        val m = ingest("[W][10:00:00] DOSPR SG_DAT_TBS USAGE : 91.0% (FREE:1,000.5MB)")
        val tid = m.classification.templateId
        tagging.moveTemplates(listOf(tid), CategoryChoice.New("테이블스페이스", Level.L), movePast = true)
        val row = db.messageDao().observeRecent().first().single()
        assertEquals("테이블스페이스", row.categoryName)
        assertEquals(Level.L, row.level)

        val catId = row.categoryId
        assertFalse("템플릿이 남아 있으면 삭제 불가", tagging.deleteCategory(catId))
        tagging.moveTemplates(listOf(tid), null, movePast = false)
        assertTrue(tagging.deleteCategory(catId))
        assertEquals(CategoryEntity.UNCLASSIFIED_ID, db.messageDao().observeRecent().first().single().categoryId)
    }

    @Test
    fun keywordTagAndDeletedTagIsNotSuggestedAgain() = runBlocking {
        val m = ingest("[W][10:00:00] (nlogi01) 로그컬렉터 프로세스 Down: lc_rcv")
        assertTrue(tagging.addKeywordTag("로그수집", "로그컬렉터"))
        val tags = db.tagDao().tagsForMessage(db.messageDao().observeRecent().first().single().id)
        assertEquals(listOf("태그:로그수집"), tags.map { it.key.display })

        val host = db.tagDao().find(TagKind.CUSTOM, "로그수집")!!
        tagging.deleteTag(host.id)
        assertTrue(db.tagDao().tagsForMessage(db.messageDao().observeRecent().first().single().id).isEmpty())
        val again = tagging.load(m.classification.templateId)!!.suggestions.map { it.key.display }
        assertTrue(again.toString(), "서버:nlogi01" in again)
    }

    @Test
    fun queueDoublingWithinFifteenMinutesIsHAndRepeatsAreGrouped() = runBlocking {
        val first = ingest("[W][10:00:00] [rnexia01] IRS QDepth DUIP1 : 1000 (FS Usage 3 %)")
        tagging.moveTemplates(listOf(first.classification.templateId), CategoryChoice.New("큐적체", Level.L), movePast = true)
        assertEquals(Level.L, db.messageDao().get(first.messageId)!!.level)

        val min = 60_000L
        clock += 5 * min
        val small = ingest("[W][10:05:00] [rnexia01] IRS QDepth DUIP1 : 1500 (FS Usage 3 %)")
        assertEquals(Level.L, small.judgement.level)
        clock += 5 * min
        val doubled = ingest("[W][10:10:00] [rnexia01] IRS QDepth DUIP1 : 3200 (FS Usage 3 %)")
        assertEquals(Level.H, doubled.judgement.level)
        assertEquals(kr.opsalert.classifier.AlertState.NOTIFIED, doubled.judgement.state)
        assertTrue(doubled.judgement.note, doubled.judgement.note.contains("큐 급증"))
        // 다른 큐는 따로 센다: DEID2 의 첫 값은 비교 대상이 없어 L
        val other = ingest("[W][10:10:30] [rnexia01] IRS QDepth DEID2 : 9999 (FS Usage 3 %)")
        assertEquals(Level.L, other.judgement.level)
        // 같은 큐가 계속 늘면(2배) 다시 H 판정이지만 값이 1.5배 안 되면 묶음
        clock += 5 * min
        val again = ingest("[W][10:15:00] [rnexia01] IRS QDepth DUIP1 : 4000 (FS Usage 3 %)")
        assertEquals(again.judgement.note, Level.L, again.judgement.level)
    }

    @Test
    fun variableConditionFromTaggingScreenAndUserTagSuppression() = runBlocking {
        val a = ingest("[W][10:00:00] DOSPR SPRM_DAT_TBS USAGE : 91.0% (FREE:1,000.5MB)")
        val draft = tagging.load(a.classification.templateId)!!
        assertEquals(listOf("사용률", "여유공간"), draft.varDefs.map { it.name })
        tagging.save(
            TaggingRequest(
                templateId = draft.template.id, pattern = draft.template.pattern,
                category = CategoryChoice.New("테이블스페이스", Level.L), levelOverride = null,
                accepted = emptyList(), rejected = emptyList(), customTags = listOf("작업"), moveMatching = false,
                varConditions = mapOf("사용률" to VarCondition(kr.opsalert.classifier.ValueOp.GE, 98.0, level = Level.M)),
            ),
        )
        val cat = db.categoryDao().findByName("테이블스페이스")!!
        assertEquals(1, tagging.load(draft.template.id)!!.varConditions.size)
        val high = ingest("[W][10:01:00] DOSPR SPRM_DAT_TBS USAGE : 99.0% (FREE:100.5MB)")
        assertEquals(Level.M, high.judgement.level)

        // ② 사용자 태그 "작업" 억제: M 알림을 막는다 (H는 기본으로 안 막음)
        val work = db.tagDao().find(TagKind.CUSTOM, "작업")!!
        graph.monitor.save(ConditionSpec(0, "작업중", kind = kr.opsalert.classifier.CondKind.SUPPRESS, tier = Tier.USER_TAG, tagIds = setOf(work.id)))
        val muted = ingest("[W][10:02:00] DOSPR SPRM_DAT_TBS USAGE : 99.5% (FREE:50.5MB)")
        assertEquals(Level.L, muted.judgement.level)
        assertEquals(kr.opsalert.classifier.AlertState.SUPPRESSED, muted.judgement.state)
        assertEquals(cat.id, muted.classification.categoryId)

        // 조건 미리보기: 지난 문자로 하루 몇 번
        val spec = graph.monitor.specs().first { it.name == "사용률 조건" }
        val p = graph.monitor.preview(spec, now = clock + 1)
        assertEquals(2, p.fired)
    }
}
