package kr.opsalert.sms

import android.util.Log
import kr.opsalert.classifier.DedupKey
import kr.opsalert.classifier.SenderNormalizer
import kr.opsalert.classify.ClassificationService
import kr.opsalert.data.db.MessageEntity
import kr.opsalert.data.db.MessageSource
import kr.opsalert.data.repo.MessageRepository
import kr.opsalert.data.repo.SettingsRepository
import javax.inject.Inject
import javax.inject.Singleton

/** 수신한 문자 한 건 (SMS 조각을 합친 결과, 또는 MMS 한 건). */
data class IncomingMessage(
    val sender: String,
    val body: String,
    val sentAt: Long,
    val receivedAt: Long,
    val source: MessageSource,
    val providerId: Long? = null,
)

sealed interface IngestResult {
    data object FilteredOut : IngestResult
    data object Duplicate : IngestResult
    data class Stored(
        val messageId: Long,
        val classification: kr.opsalert.classify.Classification,
        val judgement: kr.opsalert.classify.Judgement,
    ) : IngestResult
}

/**
 * 수신 문자 처리 진입점: 발신번호 필터 -> 중복 확인 -> 분류(기본 등급·태그·변수) -> 저장 -> 조건 판정·묶기.
 * 4단계에서 판정 뒤에 알람이 붙는다.
 */
@Singleton
class IngestPipeline @Inject constructor(
    private val settings: SettingsRepository,
    private val messages: MessageRepository,
    private val classifier: ClassificationService,
    private val tags: kr.opsalert.classify.TagService,
    private val monitor: kr.opsalert.classify.MonitorService,
) {
    suspend fun ingest(msg: IncomingMessage): IngestResult {
        val sender = SenderNormalizer.normalize(msg.sender)
        // 등록한 관제 번호가 아니면 읽지도 저장하지도 않는다 (개인 문자 보호).
        if (sender !in settings.currentSenders()) return IngestResult.FilteredOut

        val key = DedupKey.of(sender, msg.sentAt, msg.body)
        // 템플릿 적중 횟수가 중복으로 늘지 않도록 분류 전에 중복부터 확인
        if (messages.exists(key)) return IngestResult.Duplicate

        val c = classifier.classify(sender, msg.body, msg.receivedAt)
        val entity = MessageEntity(
            dedupKey = key,
            providerId = msg.providerId,
            source = msg.source,
            sender = sender,
            body = msg.body,
            sentAt = msg.sentAt,
            receivedAt = msg.receivedAt,
            templateId = c.templateId,
            categoryId = c.categoryId,
            level = c.level,
            classifiedBy = c.classifiedBy,
            vars = c.vars,
            targetKey = c.targetKey,
        )
        val id = messages.insert(entity) ?: return IngestResult.Duplicate
        tags.saveMessageTags(id, c.tagIds)
        // 사용자 지정 조건 -> 억제 -> 발생량 -> 묶기 (4단계에서 judgement.state == NOTIFIED 일 때 알람)
        val j = monitor.judge(id, c.level, c.classifiedBy, c.categoryName)
        val result = c.copy(level = j.level, classifiedBy = j.by)
        Log.i(TAG, "stored message $id from $sender (${msg.source}) -> ${j.level} ${j.by} ${j.state} ${c.matchKind}")
        return IngestResult.Stored(id, result, j)
    }

    private companion object {
        const val TAG = "IngestPipeline"
    }
}
