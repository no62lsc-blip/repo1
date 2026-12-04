package kr.opsalert.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import android.graphics.Canvas
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import android.os.Looper
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kr.opsalert.classify.ClassificationService
import kr.opsalert.classify.TagService
import kr.opsalert.classify.TaggingService
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.MessageSource
import kr.opsalert.data.repo.MessageRepository
import kr.opsalert.data.repo.SettingsRepository
import kr.opsalert.sms.IncomingMessage
import kr.opsalert.sms.IngestPipeline
import kr.opsalert.ui.categories.CategoryDetailScreen
import kr.opsalert.ui.categories.CategoryDetailViewModel
import kr.opsalert.ui.messages.MessageDetailScreen
import kr.opsalert.ui.messages.MessageDetailViewModel
import kr.opsalert.ui.messages.MessagesScreen
import kr.opsalert.ui.messages.MessagesViewModel
import kr.opsalert.ui.tagging.TaggingScreen
import kr.opsalert.ui.tagging.TaggingViewModel
import kr.opsalert.ui.tags.TagsScreen
import kr.opsalert.ui.conditions.ConditionEditScreen
import kr.opsalert.ui.conditions.ConditionEditViewModel
import kr.opsalert.ui.conditions.ConditionsScreen
import kr.opsalert.ui.conditions.ConditionsViewModel
import kr.opsalert.ui.tags.TagsViewModel
import kr.opsalert.ui.theme.OpsAlertTheme
import kr.opsalert.ui.unclassified.UnclassifiedScreen
import kr.opsalert.ui.unclassified.UnclassifiedViewModel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 화면이 실제 데이터로 그려지고 기본 조작에 죽지 않는지. build/screens 에 그림을 남긴다. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w411dp-h900dp-xxhdpi")
class ScreensRenderTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var db: AppDatabase
    private lateinit var tagging: TaggingService
    private lateinit var graph: kr.opsalert.TestGraph
    private val sender = "15441544"
    private var templateId = 0L
    private var messageId = 0L

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .addCallback(AppDatabase.seedCallback).allowMainThreadQueries().build()
        val settings = SettingsRepository(context)
        settings.currentSenders().forEach { settings.removeSender(it) }
        settings.addSender(sender)
        graph = kr.opsalert.TestGraph(db, settings)
        val pipeline = graph.pipeline
        tagging = graph.tagging
        var t = 1_764_500_000_000L
        listOf(
            "[W][10:00:00] [rnexia01] IRS QDepth DUIP1 : 5000 (FS Usage 3 %)",
            "[W][10:00:05] [rnexia02] IRS QDepth DUIP1 : 6000 (FS Usage 3 %)",
            "[W][10:01:00] DOSPR SPRM_DAT_TBS USAGE : 91.2% (FREE:12,345.5MB)",
            "[W][10:02:00] (nlogi01) 로그컬렉터 프로세스 Down: lc_rcv_dist_svr_real",
        ).forEach {
            val r = pipeline.ingest(IncomingMessage(sender, "[Web발신]\n$it", t, t, MessageSource.SMS))
            t += 60_000
            if (r is kr.opsalert.sms.IngestResult.Stored && templateId == 0L) {
                templateId = r.classification.templateId
                messageId = r.messageId
            }
        }
    }

    @After
    fun tearDown() = db.close()

    /** Room 백그라운드 스레드 결과가 메인 스레드로 돌아올 시간을 준다 */
    private fun settle() {
        repeat(40) {
            // 화면 모델의 짧은 지연(delay)도 지나가도록 시계를 앞으로
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            Thread.sleep(15)
        }
        if (compose.mainClock.autoAdvance) compose.waitForIdle() else compose.mainClock.advanceTimeBy(1_000)
    }

    private fun exists(text: String, substring: Boolean = false) =
        compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()

    private fun shot(name: String) {
        settle()
        val dir = File("build/screens").apply { mkdirs() }
        val view = compose.activity.window.decorView
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun taggingFlowThroughScreens() {
        val vm = TaggingViewModel(SavedStateHandle(mapOf("id" to templateId)), db, tagging, graph.monitor)
        var done = false
        compose.setContent { OpsAlertTheme { TaggingScreen(onDone = { done = true }, viewModel = vm) } }
        settle()
        assertTrue(vm.state.value?.previewExtra != null)
        assertTrue(exists("3. 변수"))
        assertTrue(exists("{N1}", substring = true))
        shot("1_tagging")
        // 서버 번호만 바뀌는 단어는 조각 변수로 묶여 있다
        assertTrue(vm.state.value!!.pattern, "[rnexia<*>]" in vm.state.value!!.pattern)
        // 변수 통계가 바로 보인다 (큐길이: 최근 6000, 직전 5000)
        assertTrue(exists("직전 5000", substring = true))
        // 여러 조각 단어(DUIP1)는 누르면 조각 고르기 창이 열린다. 창 조작 대신 같은 결과를 바로 넣는다
        val i = vm.state.value!!.tokens.indexOf("DUIP1")
        vm.setToken(i, kr.opsalert.classifier.Masker.WILDCARD)
        settle()
        assertTrue(exists("<*> DUIP1"))
        // 변수 관제 설정: 추천 임계치 한 번 누르기
        vm.setVarCondition("큐길이", kr.opsalert.classify.VarCondition(kr.opsalert.classifier.ValueOp.PREV_RATIO, 2.0))
        settle()
        shot("2_tagging_vars")
        // 저장 (대화상자 안 조작은 Robolectric에서 대화상자 창이 idle 되지 않아 여기서는 하지 않는다)
        compose.onNodeWithText("저장").performScrollTo().performClick()
        settle()
        assertTrue(done)
        runBlocking {
            val t = db.templateDao().get(templateId)!!
            assertTrue(t.pattern, "<*>" in t.pattern && "DUIP1" !in t.pattern)
            val names = db.tagDao().all().map { it.key.display }
            assertTrue(names.toString(), names.containsAll(listOf("서버:rnexia02", "서버군:rnexia*")))
            assertTrue(t.varDefs.orEmpty(), "큐길이" in t.varDefs.orEmpty())
        }
    }

    @Test
    fun dashboardScreen() {
        compose.setContent {
            OpsAlertTheme {
                kr.opsalert.ui.dashboard.DashboardScreen(onOpenCategory = {}, viewModel = kr.opsalert.ui.dashboard.DashboardViewModel(db))
            }
        }
        settle()
        assertTrue(exists("받은 문자"))
        assertTrue(exists("시간대별 비중", substring = true))
        shot("8_dashboard")
    }

    @Test
    fun blackoutScreen() {
        runBlocking {
            val svc = kr.opsalert.classify.BlackoutService(db)
            svc.startNow("작업 100분", 100, emptySet(), true)
            svc.save(kr.opsalert.data.db.BlackoutEntity(name = "새벽", startMinute = 0, endMinute = 360))
        }
        compose.setContent {
            OpsAlertTheme {
                kr.opsalert.ui.blackout.BlackoutScreen(kr.opsalert.ui.blackout.BlackoutViewModel(db, kr.opsalert.classify.BlackoutService(db)))
            }
        }
        settle()
        assertTrue(exists("지금 켜짐"))
        assertTrue(exists("새벽"))
        shot("9_blackout")
    }

    @Test
    fun listsAndManagementScreens() {
        runBlocking { tagging.addKeywordTag("로그수집", "로그컬렉터") }
        compose.setContent { OpsAlertTheme { UnclassifiedScreen(onOpenTemplate = {}, viewModel = UnclassifiedViewModel(db, tagging)) } }
        settle()
        assertTrue(exists("2건", substring = true))
        shot("3_unclassified")
    }

    @Test
    fun messagesScreen() {
        runBlocking { tagging.addKeywordTag("로그수집", "로그컬렉터") }
        compose.setContent { OpsAlertTheme { MessagesScreen(onOpenMessage = {}, viewModel = MessagesViewModel(db, tagging)) } }
        settle()
        assertTrue(exists("태그:로그수집", substring = true))
        shot("4_messages")
    }

    @Test
    fun messageDetail() {
        compose.setContent {
            OpsAlertTheme {
                MessageDetailScreen(onOpenTemplate = {}, viewModel = MessageDetailViewModel(SavedStateHandle(mapOf("id" to messageId)), db, tagging))
            }
        }
        settle()
        assertTrue(exists("판정"))
        assertTrue(exists("분류되지 않은 문자는 항상 H", substring = true))
        shot("5_message_detail")
    }

    private fun queueCategory(): Long = runBlocking {
        tagging.moveTemplates(listOf(templateId), kr.opsalert.classify.CategoryChoice.New("큐적체", kr.opsalert.classifier.Level.L), movePast = true)
        graph.baselines.recompute()
        db.categoryDao().findByName("큐적체")!!.id
    }

    @Test
    fun categoryDetailWithConditionsAndBaselines() {
        val cat = queueCategory()
        compose.setContent {
            OpsAlertTheme {
                CategoryDetailScreen(
                    onOpenTemplate = {}, onDeleted = {},
                    viewModel = CategoryDetailViewModel(SavedStateHandle(mapOf("id" to cat)), db, tagging, graph.baselines),
                )
            }
        }
        settle()
        assertTrue(exists("관제 조건 (③ 카테고리+자동태그)"))
        assertTrue(exists("큐 급증"))
        assertTrue(exists("학습 중", substring = true))
        shot("6_category")
    }

    @Test
    fun conditionsListAndEditor() {
        val cat = queueCategory()
        compose.setContent { OpsAlertTheme { ConditionsScreen(onOpen = {}, onAdd = {}, viewModel = ConditionsViewModel(db)) } }
        settle()
        assertTrue(exists("전체 대량 발생"))
        assertTrue(exists("큐 급증"))
        shot("8_conditions")
    }

    @Test
    fun conditionEditorPreviewsBeforeSave() {
        val cat = queueCategory()
        val queueId = runBlocking { db.conditionDao().all().first { it.condition.name == "큐 급증" }.condition.id }
        val vm = ConditionEditViewModel(SavedStateHandle(mapOf("id" to queueId, "categoryId" to 0L)), db, graph.monitor)
        compose.setContent { OpsAlertTheme { ConditionEditScreen(onDone = {}, viewModel = vm) } }
        settle()
        assertTrue(exists("평소 대비"))
        assertTrue(exists("직전 대비 N배"))
        shot("9_condition_edit")
        compose.onNodeWithText("저장").performScrollTo().performClick()
        settle()
        assertTrue(vm.confirm.value.orEmpty(), vm.confirm.value.orEmpty().contains("하루"))

        // 새 조건: 빈 이름이면 저장 안 됨
        val fresh = ConditionEditViewModel(SavedStateHandle(mapOf("id" to 0L, "categoryId" to cat)), db, graph.monitor)
        settle()
        fresh.askSave()
        settle()
        assertTrue(fresh.error.value.orEmpty().contains("이름"))
    }

    @Test
    fun tagsScreen() {
        runBlocking { tagging.addKeywordTag("로그수집", "로그컬렉터") }
        compose.setContent { OpsAlertTheme { TagsScreen(viewModel = TagsViewModel(db, tagging)) } }
        settle()
        assertTrue(exists("태그:로그수집"))
        compose.onNodeWithText("태그:로그수집").performClick()
        shot("7_tag_dialog")
    }
}
