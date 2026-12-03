package kr.opsalert

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kr.opsalert.classify.BaselineService
import kr.opsalert.classify.BulkImporter
import kr.opsalert.classify.ClassificationService
import kr.opsalert.classify.MonitorService
import kr.opsalert.classify.TagService
import kr.opsalert.classify.TaggingService
import kr.opsalert.classify.VariableService
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.repo.MessageRepository
import kr.opsalert.data.repo.SettingsRepository
import kr.opsalert.sms.IngestPipeline

/** 테스트용 수동 의존성 묶음 (Hilt 없이) */
class TestGraph(val db: AppDatabase, val settings: SettingsRepository) {
    val tags = TagService(db)
    val variables = VariableService(db)
    val monitor = MonitorService(db, settings)
    val baselines = BaselineService(db, settings)
    val classifier = ClassificationService(db.templateDao(), db.categoryDao(), settings, tags, variables)
    val pipeline = IngestPipeline(settings, MessageRepository(db.messageDao()), classifier, tags, monitor)
    val tagging = TaggingService(db, tags, variables, monitor)

    fun importer(context: Context = ApplicationProvider.getApplicationContext()) =
        BulkImporter(context, db, settings, tags, variables, monitor, baselines)
}
