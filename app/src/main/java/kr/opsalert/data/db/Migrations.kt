package kr.opsalert.data.db

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kr.opsalert.classifier.CategoryHints
import kr.opsalert.classifier.Combine
import kr.opsalert.classifier.CondKind
import kr.opsalert.classifier.ConditionSpec
import kr.opsalert.classifier.MonitorPresets
import kr.opsalert.classifier.Tier
import kr.opsalert.classifier.ValueOp

object Migrations {
    /**
     * 2 -> 3: 관제 조건 구조 재설계.
     * - 조건·값조건·평소값·묶기 테이블 추가, 템플릿 변수 정의와 문자 판정 열 추가
     * - 카테고리 등급 규칙(level_rule) -> ③ 카테고리 조건 (값 조건: 단어/정규식)
     * - 태그 등급 -> 조건 (사용자 태그는 ②, 자동 태그는 ③), 현상 태그 -> ③ 정규식 조건 후 삭제
     * - 미분류 = H, ① 전체 대량 발생(1분 10건 H) 추가, "큐" 카테고리에 큐 급증 조건 추가
     */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            CREATE_V3.forEach { db.execSQL(it) }
            db.execSQL("ALTER TABLE `template` ADD COLUMN `varDefs` TEXT")
            db.execSQL("ALTER TABLE `message` ADD COLUMN `vars` TEXT")
            db.execSQL("ALTER TABLE `message` ADD COLUMN `targetKey` TEXT")
            db.execSQL("ALTER TABLE `message` ADD COLUMN `alertState` TEXT NOT NULL DEFAULT 'NONE'")
            db.execSQL("ALTER TABLE `message` ADD COLUMN `decisionNote` TEXT")
            db.execSQL("ALTER TABLE `message` ADD COLUMN `incidentKey` TEXT")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_message_incidentKey` ON `message` (`incidentKey`)")

            val now = System.currentTimeMillis()
            // 카테고리 등급 규칙
            db.query("SELECT r.id, r.categoryId, r.matchType, r.expression, r.level, c.name FROM level_rule r JOIN category c ON c.id = r.categoryId ORDER BY r.categoryId, r.priority").use { c ->
                while (c.moveToNext()) {
                    val op = if (c.getString(2) == "REGEX") ValueOp.REGEX else ValueOp.KEYWORD
                    val id = insertCondition(
                        db, "${c.getString(5)} 규칙: ${c.getString(3)}", CondKind.ALERT, Tier.CATEGORY,
                        categoryId = c.getLong(1), tagIds = "", level = c.getString(4), useValue = true, now = now,
                    )
                    insertValue(db, id, 0, "", op, text = c.getString(3))
                }
            }
            db.execSQL("DROP TABLE IF EXISTS `level_rule`")

            // 현상 태그: 등급이 있었으면 정규식 조건으로 남기고 태그는 지운다
            val symptomIds = ArrayList<Long>()
            db.query("SELECT id, name, level FROM tag WHERE kind = 'SYMPTOM'").use { c ->
                while (c.moveToNext()) {
                    val tagId = c.getLong(0)
                    symptomIds += tagId
                    val level = c.getString(2) ?: continue
                    val regexes = ArrayList<String>()
                    db.query("SELECT value FROM tag_rule WHERE tagId = ? AND mode = 'KEYWORD'", arrayOf<Any>(tagId)).use { r ->
                        while (r.moveToNext()) regexes += r.getString(0)
                    }
                    if (regexes.isEmpty()) {
                        CategoryHints.ALL.firstOrNull { it.name == c.getString(1) }?.let { regexes += it.regex.pattern }
                    }
                    if (regexes.isEmpty()) continue
                    val id = insertCondition(
                        db, "현상 ${c.getString(1)}", CondKind.ALERT, Tier.CATEGORY,
                        categoryId = null, tagIds = "", level = level, useValue = true, now = now,
                    )
                    regexes.forEachIndexed { i, re -> insertValue(db, id, i, "", ValueOp.REGEX, text = re) }
                }
            }
            if (symptomIds.isNotEmpty()) {
                val ids = symptomIds.joinToString(",")
                db.execSQL("DELETE FROM message_tag WHERE tagId IN ($ids)")
                db.execSQL("DELETE FROM template_tag WHERE tagId IN ($ids)")
                db.execSQL("DELETE FROM tag_rule WHERE tagId IN ($ids)")
                db.execSQL("DELETE FROM tag WHERE id IN ($ids)")
            }
            db.execSQL("DELETE FROM tag_reject WHERE `key` LIKE 'SYMPTOM|%'")

            // 태그 등급 -> 조건
            db.query("SELECT id, kind, name, level FROM tag WHERE level IS NOT NULL").use { c ->
                while (c.moveToNext()) {
                    val custom = c.getString(1) == "CUSTOM"
                    insertCondition(
                        db, "태그 ${c.getString(2)}", CondKind.ALERT, if (custom) Tier.USER_TAG else Tier.CATEGORY,
                        categoryId = null, tagIds = c.getLong(0).toString(), level = c.getString(3), useValue = false, now = now,
                    )
                }
            }
            db.execSQL("UPDATE tag SET level = NULL, mutedUntil = NULL")

            db.execSQL("UPDATE category SET defaultLevel = 'H' WHERE id = ${CategoryEntity.UNCLASSIFIED_ID}")
            seedBurst(db)
            db.query("SELECT id FROM category WHERE name LIKE '%큐%' AND isSystem = 0").use { c ->
                while (c.moveToNext()) seedQueue(db, c.getLong(0))
            }
        }
    }

    fun seedBurst(db: SupportSQLiteDatabase) = insertSpec(db, MonitorPresets.burst())

    fun seedQueue(db: SupportSQLiteDatabase, categoryId: Long) = insertSpec(db, MonitorPresets.queue(categoryId))

    private fun insertSpec(db: SupportSQLiteDatabase, s: ConditionSpec) {
        val id = insertCondition(
            db, s.name, s.kind, s.tier, s.categoryId, s.tagIds.joinToString(","), s.level.name, s.useValue,
            System.currentTimeMillis(), s.valueMatch, s.volume?.mode?.name, s.volume?.minutes ?: 1, s.volume?.count ?: 10,
        )
        s.valueRules.forEachIndexed { i, r -> insertValue(db, id, i, r.varName, r.op, r.number, r.text, r.percentile) }
    }

    private fun insertCondition(
        db: SupportSQLiteDatabase,
        name: String,
        kind: CondKind,
        tier: Tier,
        categoryId: Long?,
        tagIds: String,
        level: String,
        useValue: Boolean,
        now: Long,
        valueMatch: Combine = Combine.OR,
        volumeMode: String? = null,
        volumeMinutes: Int = 1,
        volumeCount: Int = 10,
    ): Long {
        val v = ContentValues().apply {
            put("name", name)
            put("kind", kind.name)
            put("tier", tier.name)
            if (categoryId != null) put("categoryId", categoryId) else putNull("categoryId")
            put("tagIds", tagIds)
            put("days", 127)
            putNull("startMinute")
            putNull("endMinute")
            putNull("until")
            put("useValue", if (useValue) 1 else 0)
            put("valueMatch", valueMatch.name)
            if (volumeMode != null) put("volumeMode", volumeMode) else putNull("volumeMode")
            put("volumeMinutes", volumeMinutes)
            put("volumeCount", volumeCount)
            put("combine", Combine.OR.name)
            put("level", level)
            put("allowH", 1)
            put("suppressVolume", 0)
            put("enabled", 1)
            put("createdAt", now)
        }
        return db.insert("condition", SQLiteDatabase.CONFLICT_ABORT, v)
    }

    private fun insertValue(
        db: SupportSQLiteDatabase,
        conditionId: Long,
        position: Int,
        varName: String,
        op: ValueOp,
        number: Double? = null,
        text: String? = null,
        percentile: Int = 95,
    ) {
        val v = ContentValues().apply {
            put("conditionId", conditionId)
            put("position", position)
            put("varName", varName)
            put("op", op.name)
            if (number != null) put("number", number) else putNull("number")
            if (text != null) put("text", text) else putNull("text")
            put("percentile", percentile)
        }
        db.insert("condition_value", SQLiteDatabase.CONFLICT_ABORT, v)
    }

    /** app/schemas/.../3.json 의 createSql 과 같아야 한다 (MigrationTest 가 확인) */
    private val CREATE_V3 = listOf<String>(
        "CREATE TABLE IF NOT EXISTS `condition` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `kind` TEXT NOT NULL, `tier` TEXT NOT NULL, `categoryId` INTEGER, `tagIds` TEXT NOT NULL, `days` INTEGER NOT NULL, `startMinute` INTEGER, `endMinute` INTEGER, `until` INTEGER, `useValue` INTEGER NOT NULL, `valueMatch` TEXT NOT NULL, `volumeMode` TEXT, `volumeMinutes` INTEGER NOT NULL, `volumeCount` INTEGER NOT NULL, `combine` TEXT NOT NULL, `level` TEXT NOT NULL, `allowH` INTEGER NOT NULL, `suppressVolume` INTEGER NOT NULL, `enabled` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
        "CREATE INDEX IF NOT EXISTS `index_condition_categoryId` ON `condition` (`categoryId`)",
        "CREATE TABLE IF NOT EXISTS `condition_value` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `conditionId` INTEGER NOT NULL, `position` INTEGER NOT NULL, `varName` TEXT NOT NULL, `op` TEXT NOT NULL, `number` REAL, `text` TEXT, `percentile` INTEGER NOT NULL, FOREIGN KEY(`conditionId`) REFERENCES `condition`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_condition_value_conditionId` ON `condition_value` (`conditionId`)",
        "CREATE TABLE IF NOT EXISTS `baseline` (`categoryId` INTEGER NOT NULL, `varName` TEXT NOT NULL, `targetKey` TEXT NOT NULL, `count` INTEGER NOT NULL, `p50` REAL, `p90` REAL, `p95` REAL, `p99` REAL, `computedAt` INTEGER NOT NULL, `mode` TEXT NOT NULL, `manual` REAL, PRIMARY KEY(`categoryId`, `varName`, `targetKey`), FOREIGN KEY(`categoryId`) REFERENCES `category`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE TABLE IF NOT EXISTS `incident` (`key` TEXT NOT NULL, `firstAt` INTEGER NOT NULL, `lastAt` INTEGER NOT NULL, `lastNotifiedAt` INTEGER NOT NULL, `level` TEXT NOT NULL, `notifiedValue` REAL, `count` INTEGER NOT NULL, PRIMARY KEY(`key`))",
    )
}
