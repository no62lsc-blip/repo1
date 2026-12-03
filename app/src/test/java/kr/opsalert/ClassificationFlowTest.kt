package kr.opsalert

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kr.opsalert.classifier.ClassifiedBy
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.MatchKind
import kr.opsalert.classifier.MatchType
import kr.opsalert.classifier.TemplateMiner
import kr.opsalert.classify.BulkImporter
import kr.opsalert.classify.CategoryChoice
import kr.opsalert.classify.ClassificationService
import kr.opsalert.classify.PreparedImport
import kr.opsalert.classify.TagService
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.LevelRuleEntity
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
        tagService = TagService(db)
        service = ClassificationService(db.templateDao(), db.categoryDao(), db.levelRuleDao(), settings, tagService)
        pipeline = IngestPipeline(settings, MessageRepository(db.messageDao()), service, tagService)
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
        assertEquals(Level.M, c.defaultLevel)
        assertEquals(3, db.levelConfigDao().observeAll().first().size)
    }

    @Test
    fun unknownSenderIsIgnoredAndNothingIsStored() = runBlocking {
        assertEquals(IngestResult.FilteredOut, pipeline.ingest(msg("x 1", 1, from = "01012345678")))
        assertEquals(0, db.messageDao().observeCount().first())
    }

    @Test
    fun newTypeGoesToUnclassifiedAtLevelMAndRepeatsMatchExactly() = runBlocking {
        val first = pipeline.ingest(msg("[W][10:00:00] DBALPHA TS_A USAGE : 90% (FREE:1MB)", 1)) as IngestResult.Stored
        assertEquals(CategoryEntity.UNCLASSIFIED_ID, first.classification.categoryId)
        assertEquals(Level.M, first.classification.level)
        assertEquals(ClassifiedBy.UNMATCHED, first.classification.classifiedBy)

        val second = pipeline.ingest(msg("[W][10:05:00] DBALPHA TS_A USAGE : 95% (FREE:2MB)", 2)) as IngestResult.Stored
        assertEquals(MatchKind.EXACT, second.classification.matchKind)
        assertEquals(first.classification.templateId, second.classification.templateId)
        assertEquals(2L, db.templateDao().allEnabled().single().hitCount)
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
        assertEquals("[W][<TS>] <*> 로그컬렉터 프로세스 Down: <*>", t.pattern)
        assertEquals(3L, t.hitCount)
    }

    @Test
    fun taggedCategoryUsesDefaultLevelAndLevelRules() = runBlocking {
        val cat = db.categoryDao().insert(CategoryEntity(name = "테이블스페이스", color = 0, defaultLevel = Level.L))
        db.templateDao().insert(
            TemplateEntity(sender = sender, pattern = "[W][<TS>] <*> USAGE : <NUM>", categoryId = cat, firstSeen = 0, lastSeen = 0),
        )
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO level_rule (categoryId, matchType, expression, level, priority) VALUES ($cat, '${MatchType.REGEX}', 'USAGE : 9[5-9]', '${Level.H}', 1)",
        )

        val low = pipeline.ingest(msg("[W][10:00:00] DB1 USAGE : 80%", 1)) as IngestResult.Stored
        assertEquals(Level.L, low.classification.level)
        assertEquals(ClassifiedBy.TEMPLATE, low.classification.classifiedBy)

        val high = pipeline.ingest(msg("[W][10:00:01] DB2 USAGE : 97%", 2)) as IngestResult.Stored
        assertEquals(Level.H, high.classification.level)
        assertEquals(ClassifiedBy.LEVEL_RULE, high.classification.classifiedBy)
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
        val importer = BulkImporter(ApplicationProvider.getApplicationContext(), db, settings, tagService)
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
        assertEquals(mapOf(Level.L to 2, Level.H to 2, Level.M to 1), result.byLevel)

        // 다시 커밋해도 중복 저장되지 않는다
        assertEquals(0, importer.commit(prepared, emptyMap()).stored)

        // 이후 실시간 수신은 저장된 템플릿으로 분류된다
        val live = pipeline.ingest(msg("[W][11:00:00] (col09) 로그컬렉터 프로세스 Down: agent7", 9999)) as IngestResult.Stored
        assertEquals(Level.H, live.classification.level)
        assertEquals("프로세스 다운", db.categoryDao().get(live.classification.categoryId)!!.name)
    }
}
