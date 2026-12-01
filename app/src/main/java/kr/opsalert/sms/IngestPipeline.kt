package kr.opsalert.sms

import android.util.Log
import kr.opsalert.classifier.ClassifiedBy
import kr.opsalert.classifier.DedupKey
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.SenderNormalizer
import kr.opsalert.data.db.CategoryEntity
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
    data class Stored(val messageId: Long) : IngestResult
}

/**
 * 수신 문자 처리 진입점: 발신번호 필터 -> 저장.
 * 2단계에서 분류 엔진, 4단계에서 알람이 이 사이에 들어온다.
 */
@Singleton
class IngestPipeline @Inject constructor(
    private val settings: SettingsRepository,
    private val messages: MessageRepository,
) {
    suspend fun ingest(msg: IncomingMessage): IngestResult {
        val sender = SenderNormalizer.normalize(msg.sender)
        // 등록한 관제 번호가 아니면 읽지도 저장하지도 않는다 (개인 문자 보호).
        if (sender !in settings.currentSenders()) return IngestResult.FilteredOut

        val entity = MessageEntity(
            dedupKey = DedupKey.of(sender, msg.sentAt, msg.body),
            providerId = msg.providerId,
            source = msg.source,
            sender = sender,
            body = msg.body,
            sentAt = msg.sentAt,
            receivedAt = msg.receivedAt,
            categoryId = CategoryEntity.UNCLASSIFIED_ID,
            // 분류 엔진이 붙기 전까지는 모두 미분류 = M 등급 (알람은 4단계에서 연결)
            level = Level.M,
            classifiedBy = ClassifiedBy.UNMATCHED,
        )
        val id = messages.insert(entity)
        return if (id == null) {
            IngestResult.Duplicate
        } else {
            Log.i(TAG, "stored message $id from $sender (${msg.source})")
            IngestResult.Stored(id)
        }
    }

    private companion object {
        const val TAG = "IngestPipeline"
    }
}
