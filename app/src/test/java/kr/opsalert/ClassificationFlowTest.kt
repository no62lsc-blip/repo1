package kr.opsalert

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kr.opsalert.classifier.ClassifiedBy
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.MatchKind
import kr.opsalert.classifier.TemplateMiner
import kr.opsalert.classify.BulkImporter
import kr.opsalert.classify.CategoryChoice
import kr.opsalert.classify.ClassificationService
import kr.opsalert.classify.PreparedImport
import kr.opsalert.classify.TagService
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.MessageSource
import kr.opsalert.data.db.TemplateEntity
import kr.opsalert.data.repo.MessageRepository
import kr.opsalert.data.repo.SettingsRepository
import kr.opsalert.sms.IncomingMessage
import kr.opsalert.sms.IngestPipeline
import kr.opsalert.sms.IngestResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ClassificationFlowTest {
    private lateinit var db: AppDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var service: ClassificationService
    private lateinit var tagService: TagService
    private lateinit var pipeline: IngestPipeline
    private lateinit var graph: TestGraph
    private val sender = "15880000"

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .addCallback(AppDatabase.seedCallback)
            .allowMainThreadQueries()
            .build()
        settings = SettingsRepository(context)
        settings.currentSenders().forEach { settings.removeSender(it) }
        settings.addSender("1588-0000")
        graph = TestGraph(db, settings)
        tagService = graph.tags
        service = graph.classifier
        pipeline = graph.pipeline
    }

    @After
    fun tearDown() = db.close()

    private fun msg(body: String, t: Long, from: String = sender) =
        IncomingMessage(from, "[Web발신]\n$body", t, t, MessageSource.SMS)

    @Test
    fun seedCreatesUnclassifiedCategoryAndLevelConfigs() = runBlocking {
        val c = db.categoryDao().get(CategoryEntity.UNCLASSIFIED_ID)!!
        assertEquals("미분류", c.name)
        assertTrue(c.isSystem)
        assertEquals(Level.H, c.defaultLevel)
        assertEquals(3, db.levelConfigDao().observeAll().first().size)
        // ① 전체 대량 발생 조건이 기본으로 들어 있다
        val burst = db.conditionDao().all().single()
        assertEquals("전체 대량 발생", burst.condition.name)
        assertEquals(kr.opsalert.classifier.Tier.ALL, burst.condition.tier)
    }

    @Test
    fun unknownSenderIsIgnoredAndNothingIsStored() = runBlocking {
        assertEquals(IngestResult.FilteredOut, pipeline.ingest(msg("x 1", 1, from = "01012345678")))
        assertEquals(0, db.messageDao().observeCount().first())
    }

    @Test
    fun newTypeGoesToUnclassifiedAtLevelHAndRepeatsMatchExactly() = runBlocking {
        val first = pipeline.ingest(msg("[W][10:00:00] DBALPHA TS_A USAGE : 90% (FREE:1MB)", 1)) as IngestResult.Stored
        assertEquals(CategoryEntity.UNCLASSIFIED_ID, first.classification.categoryId)
        assertEquals(Level.H, first.classification.level)
        assertEquals(kr.opsalert.classifier.AlertState.NOTIFIED, first.judgement.state)
        assertEquals(ClassifiedBy.UNMATCHED, first.classification.classifiedBy)

        val second = pipeline.ingest(msg("[W][10:05:00] DBALPHA TS_A USAGE : 95% (FREE:2MB)", 2)) as IngestResult.Stored
        assertEquals(MatchKind.EXACT, second.classification.matchKind)
        assertEquals(first.classification.templateId, second.classification.templateId)
        assertEquals(2L, db.templateDao().allEnabled().single().hitCount)
        // 미분류도 같은 유형·대상은 묶는다
        assertEquals(kr.opsalert.classifier.AlertState.GROUPED, second.judgement.state)
    }

    @Test
    fun duplicateMessageIsNotStoredTwiceAndDoesNotCountTwice() = runBlocking {
        val m = msg("[W][10:00:00] hello 1", 5)
        pipeline.ingest(m)
        assertEquals(IngestResult.Duplicate, pipeline.ingest(m))
        assertEquals(1, db.messageDao().observeCount().first())
        assertEquals(1L, db.templateDao().allEnabled().single().hitCount)
    }

    @Test
    fun hostVariantsAreAbsorbedIntoOneUnclassifiedTemplate() = runBlocking {
        pipeline.ingest(msg("[W][10:00:00] (col01) 로그컬렉터 프로세스 Down: agent10", 1))
        pipeline.ingest(msg("[W][10:01:00] (col04) 로그컬렉터 프로세스 Down: agent11", 2))
        pipeline.ingest(msg("[W][10:02:00] (col02) 로그컬렉터 프로세스 Down: agent12", 3))
        val t = db.templateDao().allEnabled().single()
        assertEquals("[W][<TS>] (col<*>) 로그컬렉터 프로세스 Down: agent<*>", t.pattern)
        assertEquals(3L, t.hitCount)
    }

    @Test
    fun categoryDefaultLevelAndConditionsDecideLevel() = runBlocking {
        val cat = db.categoryDao().insert(CategoryEntity(name = "테이블스페이스", color = 0, defaultLevel = Level.L))
        db.templateDao().insert(
            TemplateEntity(sender = sender, pattern = "[W][<TS>] <*> USAGE : <NUM>", categoryId = cat, firstSeen = 0, lastSeen = 0),
        )
        graph.monitor.save(
            kr.opsalert.classifier.ConditionSpec(
                0, "95% 이상", tier = kr.opsalert.classifier.Tier.CATEGORY, categoryId = cat, useValue = true,
                valueRules = listOf(kr.opsalert.classifier.ValueRule("사용률", kr.opsalert.classifier.ValueOp.GE, 95.0)),
                level = Level.H,
            ),
        )

        val low = pipeline.ingest(msg("[W][10:00:00] DB1 USAGE : 80%", 1)) as IngestResult.Stored
        assertEquals(Level.L, low.classification.level)
        assertEquals(ClassifiedBy.TEMPLATE, low.classification.classifiedBy)
        assertEquals(kr.opsalert.classifier.AlertState.NONE, low.judgement.state)

        val high = pipeline.ingest(msg("[W][10:00:01] DB2 USAGE : 97%", 2)) as IngestResult.Stored
        assertEquals(Level.H, high.classification.level)
        assertEquals(ClassifiedBy.CONDITION, high.classification.classifiedBy)
        val stored = db.messageDao().get(high.messageId)!!
        assertEquals("DB2", stored.targetKey)
        assertTrue(stored.decisionNote!!, stored.decisionNote!!.contains("사용률 97 ≥ 95"))
    }

    @Test
    fun blackoutMutesAlertsAndEndsOnStop() = runBlocking {
        val cat = db.categoryDao().insert(CategoryEntity(name = "큐적체", color = 0, defaultLevel = Level.M))
        db.templateDao().insert(TemplateEntity(sender = sender, pattern = "[W][<TS>] 큐 <*> <NUM> 건", categoryId = cat, firstSeen = 0, lastSeen = 0))
        val blackouts = kr.opsalert.classify.BlackoutService(db)
        val id = blackouts.startNow("작업 100분", 100, setOf(cat), muteH = false)

        val muted = pipeline.ingest(msg("[W][10:00:00] 큐 Q1 10 건", 1)) as IngestResult.Stored
        assertEquals(kr.opsalert.classifier.AlertState.SUPPRESSED, muted.judgement.state)
        assertTrue(muted.judgement.note, muted.judgement.note.contains("블랙아웃 작업 100분"))
        // 미분류(H)는 H를 끄지 않는 블랙아웃에 걸리지 않는다
        val unknown = pipeline.ingest(msg("[W][10:00:01] 처음 보는 문자 입니다", 2)) as IngestResult.Stored
        assertEquals(kr.opsalert.classifier.AlertState.NOTIFIED, unknown.judgement.state)

        blackouts.stop(blackouts.get(id)!!, now = 0)
        val after = pipeline.ingest(msg("[W][10:00:02] 큐 Q2 10 건", 3)) as IngestResult.Stored
        assertEquals(kr.opsalert.classifier.AlertState.NOTIFIED, after.judgement.state)
    }

    @Test
    fun partialWildcardTemplateKeepsServerNumberAsTarget() = runBlocking {
        val cat = db.categoryDao().insert(CategoryEntity(name = "장기수행", color = 0, defaultLevel = Level.L))
        db.templateDao().insert(
            TemplateEntity(sender = sender, pattern = "[W][<TS>] saab<*>LongTran : FTE_APP <*> <NUM> 초", categoryId = cat, firstSeen = 0, lastSeen = 0),
        )
        val a = pipeline.ingest(msg("[W][08:27:06] saab03LongTran : FTE_APP tem1101b 0.589 초", 1)) as IngestResult.Stored
        assertEquals(ClassifiedBy.TEMPLATE, a.classification.classifiedBy)
        val stored = db.messageDao().get(a.messageId)!!
        assertTrue(stored.targetKey.orEmpty(), stored.targetKey.orEmpty().startsWith("03"))
        // 다른 접두어는 정확히 맞지 않는다: 유사 일치로 들어와도 다른 대상으로 센다
        assertTrue(kr.opsalert.classifier.TokenPattern.matches("saab<*>LongTran", "saab07LongTran"))
        val b = pipeline.ingest(msg("[W][08:27:07] fooo03LongTran : FTE_APP tem1101b 0.5 초", 2)) as IngestResult.Stored
        val bt = db.messageDao().get(b.messageId)!!.targetKey.orEmpty()
        assertTrue(bt, bt != stored.targetKey)
    }

    @Test
    fun taggedTemplatesAreNeverAutoGeneralized() = runBlocking {
        val cat = db.categoryDao().insert(CategoryEntity(name = "큐", color = 0, defaultLevel = Level.H))
        db.templateDao().insert(
            TemplateEntity(sender = sender, pattern = "[W][<TS>] 큐 queue1 대기 <NUM>", categoryId = cat, firstSeen = 0, lastSeen = 0),
        )
        // 고정 토큰 4개 중 2개만 일치 -> 유사 일치도 아님 -> 새 미분류 템플릿
        val r = pipeline.ingest(msg("[W][10:00:00] 큐 queueX 지연 5", 1)) as IngestResult.Stored
        assertEquals(CategoryEntity.UNCLASSIFIED_ID, r.classification.categoryId)
        assertEquals("[W][<TS>] 큐 queue1 대기 <NUM>", db.templateDao().allEnabled().first { it.categoryId == cat }.pattern)
    }

    @Test
    fun bulkCommitCreatesCategoriesTemplatesAndMessages() = runBlocking {
        val messages = listOf(
            "[W][10:00:00] DBA TS_1 USAGE : 90% (FREE:1MB)",
            "[W][10:01:00] DBA TS_1 USAGE : 91% (FREE:1MB)",
            "[W][10:02:00] (col01) 로그컬렉터 프로세스 Down: agent1",
            "[W][10:03:00] (col02) 로그컬렉터 프로세스 Down: agent2",
            "[W][10:04:00] 전혀 다른 단발성 문자",
        ).mapIndexed { i, b -> msg(b, 1000L + i).copy(sender = sender) }
        val clusters = TemplateMiner().mine(messages.mapIndexed { i, m -> TemplateMiner.Input(i.toLong(), m.sender, m.body) })
        assertEquals(3, clusters.size)
        val usage = clusters.indexOfFirst { "USAGE" in it.pattern }
        val down = clusters.indexOfFirst { "Down" in it.pattern }

        val prepared = PreparedImport(messages, emptyMap(), clusters, scanned = 5, alreadyStored = 0)
        val importer = graph.importer()
        val result = importer.commit(
            prepared,
            mapOf(
                usage to CategoryChoice.New("테이블스페이스", Level.L),
                down to CategoryChoice.New("프로세스 다운", Level.H),
            ),
        )
        assertEquals(5, result.stored)
        assertEquals(3, result.templatesCreated)
        assertEquals(2, result.categoriesCreated)
        // 지정하지 않은 단발성 문자는 미분류 = H
        assertEquals(mapOf(Level.L to 2, Level.H to 3), result.byLevel)

        // 다시 커밋해도 중복 저장되지 않는다
        assertEquals(0, importer.commit(prepared, emptyMap()).stored)

        // 이후 실시간 수신은 저장된 템플릿으로 분류된다
        val live = pipeline.ingest(msg("[W][11:00:00] (col09) 로그컬렉터 프로세스 Down: agent7", 9999)) as IngestResult.Stored
        assertEquals(Level.H, live.classification.level)
        assertEquals("프로세스 다운", db.categoryDao().get(live.classification.categoryId)!!.name)
    }
}
