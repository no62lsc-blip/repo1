package kr.opsalert.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kr.opsalert.classifier.ClassifiedBy
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.MatchType

@Entity(tableName = "category")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** ARGB */
    val color: Long,
    val defaultLevel: Level,
    /** "미분류" 같은 시스템 카테고리. 삭제 불가. */
    val isSystem: Boolean = false,
) {
    companion object {
        const val UNCLASSIFIED_ID = 1L
        const val UNCLASSIFIED_NAME = "미분류"
    }
}

@Entity(
    tableName = "template",
    indices = [
        Index(value = ["sender", "pattern"], unique = true),
        Index(value = ["categoryId"]),
    ],
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
)
data class TemplateEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sender: String,
    val pattern: String,
    val categoryId: Long,
    val levelOverride: Level? = null,
    val hitCount: Long = 0,
    val firstSeen: Long,
    val lastSeen: Long,
    val enabled: Boolean = true,
)

@Entity(
    tableName = "level_rule",
    indices = [Index(value = ["categoryId", "priority"])],
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class LevelRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val categoryId: Long,
    val matchType: MatchType,
    val expression: String,
    val level: Level,
    /** 작을수록 먼저 평가 */
    val priority: Int,
)

/** 메시지 수신 경로. */
enum class MessageSource { SMS, MMS, IMPORT }

@Entity(
    tableName = "message",
    indices = [
        Index(value = ["dedupKey"], unique = true),
        Index(value = ["receivedAt"]),
        Index(value = ["templateId"]),
        Index(value = ["categoryId"]),
    ],
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** 발신번호 + 발신시각 + 본문 해시. 중복 저장 방지. */
    val dedupKey: String,
    /** 시스템 문자함의 _id. 실시간 수신 시점에는 알 수 없어 null. */
    val providerId: Long? = null,
    val source: MessageSource,
    val sender: String,
    val body: String,
    val sentAt: Long,
    val receivedAt: Long,
    val templateId: Long? = null,
    val categoryId: Long = CategoryEntity.UNCLASSIFIED_ID,
    val level: Level,
    val classifiedBy: ClassifiedBy = ClassifiedBy.UNMATCHED,
)

enum class AlertStatus { ACTIVE, ACKED }

@Entity(
    tableName = "alert",
    indices = [Index(value = ["status"]), Index(value = ["messageId"])],
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class AlertEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val messageId: Long,
    val level: Level,
    val status: AlertStatus,
    val raisedAt: Long,
    val ackedAt: Long? = null,
    val ringCount: Int = 0,
)

enum class NotifyMode { NONE, SILENT, NORMAL, FULL_SCREEN }
enum class SoundType { NONE, NOTIFICATION, ALARM, CUSTOM }
enum class VibrationType { OFF, SHORT, LONG, REPEAT }

/** 등급별 알람 설정 (F5). 등급당 1행. */
@Entity(tableName = "level_config")
data class LevelConfigEntity(
    @PrimaryKey val level: Level,
    val notifyMode: NotifyMode,
    val sound: SoundType,
    val customSoundUri: String? = null,
    val vibration: VibrationType,
    val bypassDnd: Boolean,
    val requireAck: Boolean,
    val repeatIntervalMin: Int,
    val ringDurationSec: Int,
    /** null = 무제한 */
    val maxRepeats: Int?,
    /** null = 단말 볼륨 따름, 1~100 */
    val fixedVolumePercent: Int?,
) {
    companion object {
        fun defaults(level: Level): LevelConfigEntity = when (level) {
            Level.L -> LevelConfigEntity(
                level = Level.L, notifyMode = NotifyMode.NONE, sound = SoundType.NONE,
                vibration = VibrationType.OFF, bypassDnd = false, requireAck = false,
                repeatIntervalMin = 2, ringDurationSec = 30, maxRepeats = null, fixedVolumePercent = null,
            )
            Level.M -> LevelConfigEntity(
                level = Level.M, notifyMode = NotifyMode.NORMAL, sound = SoundType.NOTIFICATION,
                vibration = VibrationType.SHORT, bypassDnd = false, requireAck = false,
                repeatIntervalMin = 2, ringDurationSec = 30, maxRepeats = null, fixedVolumePercent = null,
            )
            Level.H -> LevelConfigEntity(
                level = Level.H, notifyMode = NotifyMode.FULL_SCREEN, sound = SoundType.ALARM,
                vibration = VibrationType.REPEAT, bypassDnd = true, requireAck = true,
                repeatIntervalMin = 2, ringDurationSec = 30, maxRepeats = null, fixedVolumePercent = null,
            )
        }
    }
}
