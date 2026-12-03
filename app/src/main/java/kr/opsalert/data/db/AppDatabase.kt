package kr.opsalert.data.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import kr.opsalert.classifier.Level

@Database(
    entities = [
        CategoryEntity::class,
        TemplateEntity::class,
        LevelRuleEntity::class,
        MessageEntity::class,
        AlertEntity::class,
        LevelConfigEntity::class,
        TagEntity::class,
        TagRuleEntity::class,
        TagRejectEntity::class,
        TemplateTagEntity::class,
        MessageTagEntity::class,
    ],
    version = 2,
    exportSchema = true,
    autoMigrations = [
        // 2: 태그 테이블 추가 (기존 데이터 유지)
        AutoMigration(from = 1, to = 2),
    ],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun categoryDao(): CategoryDao
    abstract fun templateDao(): TemplateDao
    abstract fun levelRuleDao(): LevelRuleDao
    abstract fun messageDao(): MessageDao
    abstract fun alertDao(): AlertDao
    abstract fun levelConfigDao(): LevelConfigDao
    abstract fun tagDao(): TagDao

    companion object {
        const val NAME = "opsalert.db"

        /** 최초 생성 시 "미분류" 카테고리와 등급별 기본 설정을 넣는다. */
        val seedCallback = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "INSERT INTO category (id, name, color, defaultLevel, isSystem) VALUES (?, ?, ?, ?, 1)",
                    arrayOf<Any>(
                        CategoryEntity.UNCLASSIFIED_ID,
                        CategoryEntity.UNCLASSIFIED_NAME,
                        0xFF9E9E9EL,
                        Level.M.name,
                    ),
                )
                Level.entries.forEach { level ->
                    val c = LevelConfigEntity.defaults(level)
                    db.execSQL(
                        """INSERT INTO level_config (level, notifyMode, sound, customSoundUri, vibration,
                           bypassDnd, requireAck, repeatIntervalMin, ringDurationSec, maxRepeats, fixedVolumePercent)
                           VALUES (?, ?, ?, NULL, ?, ?, ?, ?, ?, NULL, NULL)""",
                        arrayOf<Any>(
                            c.level.name, c.notifyMode.name, c.sound.name, c.vibration.name,
                            if (c.bypassDnd) 1 else 0, if (c.requireAck) 1 else 0,
                            c.repeatIntervalMin, c.ringDurationSec,
                        ),
                    )
                }
            }
        }
    }
}
