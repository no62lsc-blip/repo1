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
    /** 변수 정의 (VarDefCodec). null = 아직 안 정함 -> 자동 추천을 쓴다 */
    val varDefs: String? = null,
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
        Index(value = ["incidentKey"]),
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
    /** 뽑은 변수 값 (VarValues.encode) */
    val vars: String? = null,
    /** 대상 구분 값. 평소값·직전값·묶기 기준 */
    val targetKey: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "NONE")
    val alertState: kr.opsalert.classifier.AlertState = kr.opsalert.classifier.AlertState.NONE,
    /** 판정 메모: 어떤 조건이 맞았는지 */
    val decisionNote: String? = null,
    val incidentKey: String? = null,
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

/** 태그. (종류, 이름)이 같으면 같은 태그. 이름표일 뿐 등급·억제는 조건(condition)이 정한다. */
@Entity(
    tableName = "tag",
    indices = [Index(value = ["kind", "name"], unique = true)],
)
data class TagEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: kr.opsalert.classifier.TagKind,
    val name: String,
    /** 3단계 기록. 3.5부터 쓰지 않는다 (마이그레이션 때 조건으로 옮김). 열을 지우면 태그 테이블을 다시 만들어야 해서 남겨 둔다. */
    val level: Level? = null,
    val mutedUntil: Long? = null,
) {
    val key get() = kr.opsalert.classifier.TagKey(kind, name)
}

/** 태그가 문자에 자동으로 붙는 규칙 (학습 사전). */
@Entity(
    tableName = "tag_rule",
    indices = [Index(value = ["mode", "value", "tagId"], unique = true), Index(value = ["tagId"])],
    foreignKeys = [
        ForeignKey(entity = TagEntity::class, parentColumns = ["id"], childColumns = ["tagId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class TagRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tagId: Long,
    val mode: kr.opsalert.classifier.TagRuleMode,
    val value: String,
)

/** 사용자가 거절한 추천 (TagKey.storageKey). 다시 추천하지 않는다. */
@Entity(tableName = "tag_reject")
data class TagRejectEntity(
    @PrimaryKey val key: String,
)

/** 템플릿에 직접 붙인 태그 (사용자 태그). 그 템플릿의 모든 문자에 붙는다. */
@Entity(
    tableName = "template_tag",
    primaryKeys = ["templateId", "tagId"],
    indices = [Index(value = ["tagId"])],
    foreignKeys = [
        ForeignKey(entity = TemplateEntity::class, parentColumns = ["id"], childColumns = ["templateId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TagEntity::class, parentColumns = ["id"], childColumns = ["tagId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class TemplateTagEntity(val templateId: Long, val tagId: Long)

/** 문자에 붙은 태그 (규칙 + 템플릿 태그로 계산한 결과). */
@Entity(
    tableName = "message_tag",
    primaryKeys = ["messageId", "tagId"],
    indices = [Index(value = ["tagId"])],
    foreignKeys = [
        ForeignKey(entity = MessageEntity::class, parentColumns = ["id"], childColumns = ["messageId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TagEntity::class, parentColumns = ["id"], childColumns = ["tagId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class MessageTagEntity(val messageId: Long, val tagId: Long)

/**
 * 사용자 지정 조건 (알림/억제). 범위 단계, 시간, 발동(값/발생량), 등급.
 * tagIds 는 "1,2,3". volumeMode 가 null 이면 발생량 조건 없음.
 */
@Entity(tableName = "condition", indices = [Index(value = ["categoryId"])])
data class ConditionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val kind: kr.opsalert.classifier.CondKind,
    val tier: kr.opsalert.classifier.Tier,
    val categoryId: Long? = null,
    val tagIds: String = "",
    val days: Int = kr.opsalert.classifier.TimeSpec.ALL_DAYS,
    val startMinute: Int? = null,
    val endMinute: Int? = null,
    val until: Long? = null,
    val useValue: Boolean = false,
    val valueMatch: kr.opsalert.classifier.Combine = kr.opsalert.classifier.Combine.OR,
    val volumeMode: kr.opsalert.classifier.VolumeMode? = null,
    val volumeMinutes: Int = 1,
    val volumeCount: Int = 10,
    /** 같은 대상끼리만 센다 (v4) */
    @androidx.room.ColumnInfo(defaultValue = "0")
    val volumePerTarget: Boolean = false,
    val combine: kr.opsalert.classifier.Combine = kr.opsalert.classifier.Combine.OR,
    val level: Level = Level.H,
    val allowH: Boolean = true,
    val suppressVolume: Boolean = false,
    val enabled: Boolean = true,
    val createdAt: Long = 0,
)

/** 조건의 값 조건 한 줄 */
@Entity(
    tableName = "condition_value",
    indices = [Index(value = ["conditionId"])],
    foreignKeys = [
        ForeignKey(entity = ConditionEntity::class, parentColumns = ["id"], childColumns = ["conditionId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class ConditionValueEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conditionId: Long,
    val position: Int,
    val varName: String,
    val op: kr.opsalert.classifier.ValueOp,
    val number: Double? = null,
    val text: String? = null,
    val percentile: Int = 95,
)

enum class BaselineMode { AUTO, FROZEN, MANUAL }

/** 평소값. (카테고리, 변수 이름, 대상)마다 백분위. 매일 다시 계산(AUTO), 고정(FROZEN), 직접 입력(MANUAL). */
@Entity(
    tableName = "baseline",
    primaryKeys = ["categoryId", "varName", "targetKey"],
    foreignKeys = [
        ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["categoryId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class BaselineEntity(
    val categoryId: Long,
    val varName: String,
    val targetKey: String,
    val count: Int,
    val p50: Double?,
    val p90: Double?,
    val p95: Double?,
    val p99: Double?,
    val computedAt: Long,
    val mode: BaselineMode = BaselineMode.AUTO,
    val manual: Double? = null,
    // v4: 낮은 쪽 경계와 평균 (급감·평균 대비 조건)
    val p5: Double? = null,
    val p10: Double? = null,
    val mean: Double? = null,
    val min: Double? = null,
    val max: Double? = null,
)

/**
 * 블랙아웃(알림 끄기) 일정 (v4). 시간 안의 대상 카테고리 문자는 울리지 않고 "억제"로 남는다.
 * categoryIds = "1,2,3" (비면 모든 카테고리). until 만 있으면 일회성("지금부터 100분").
 */
@Entity(tableName = "blackout")
data class BlackoutEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val days: Int = kr.opsalert.classifier.TimeSpec.ALL_DAYS,
    val startMinute: Int? = null,
    val endMinute: Int? = null,
    val until: Long? = null,
    val categoryIds: String = "",
    val muteH: Boolean = false,
    val enabled: Boolean = true,
    val createdAt: Long = 0,
)

/** 묶기 상태: 같은 유형·같은 대상의 진행 중 사건 */
@Entity(tableName = "incident")
data class IncidentEntity(
    @PrimaryKey val key: String,
    val firstAt: Long,
    val lastAt: Long,
    val lastNotifiedAt: Long,
    val level: Level,
    val notifiedValue: Double?,
    val count: Int,
)
