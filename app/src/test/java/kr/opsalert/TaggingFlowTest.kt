package kr.opsalert

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kr.opsalert.classifier.ClassifiedBy
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.TagKind
import kr.opsalert.classify.CategoryChoice
import kr.opsalert.classify.ClassificationService
import kr.opsalert.classify.TagService
import kr.opsalert.classify.TaggingRequest
import kr.opsalert.classify.TaggingService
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

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .addCallback(AppDatabase.seedCallback).allowMainThreadQueries().build()
        val settings = SettingsRepository(context)
        settings.currentSenders().forEach { settings.removeSender(it) }
        settings.addSender(sender)
        val tags = TagService(db)
        val service = ClassificationService(db.templateDao(), db.categoryDao(), db.levelRuleDao(), settings, tags)
        pipeline = IngestPipeline(settings, MessageRepository(db.messageDao()), service, tags)
        tagging = TaggingService(db, tags)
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
        assertTrue(keys.toString(), keys.containsAll(listOf("서버:rnexia01", "서버군:rnexia*", "현상:큐적체")))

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
        assertTrue(rows.all { r -> listOf("HOST|rnexia01", "SYMPTOM|큐적체", "CUSTOM|결제").all { it in r.tags.orEmpty() } })

        // 서버군 태그에 H 등급을 주면, 같은 서버군의 다른 서버에서 온 새 문자는 H (가장 높은 등급이 이긴다)
        val group = db.tagDao().find(TagKind.HOST_GROUP, "rnexia*")!!
        tagging.setTagLevel(group.id, Level.H)
        val live = ingest("[W][11:00:00] [rnexia07] IRS QDepth DUIP3 : 9000 (FS Usage 5 %)")
        assertEquals(result.templateId, live.classification.templateId)
        assertEquals(Level.H, live.classification.level)
        assertEquals(ClassifiedBy.TAG, live.classification.classifiedBy)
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
}
