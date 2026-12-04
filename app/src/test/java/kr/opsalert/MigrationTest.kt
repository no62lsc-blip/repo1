package kr.opsalert

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kr.opsalert.classifier.CondKind
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.Tier
import kr.opsalert.classifier.ValueOp
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.Migrations
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 이전 단계 앱의 DB가 업데이트 후에도 남는지.
 * 내보낸 N.json 스키마로 버전 N DB를 만들고 현재 Room으로 연다. Room은 마이그레이션 뒤 스키마를 검증하므로
 * 결과가 최신 스키마와 다르면 여기서 실패한다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MigrationTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun create(name: String, version: Int, fill: (SQLiteDatabase) -> Unit) {
        context.deleteDatabase(name)
        val schema = JSONObject(File("schemas/kr.opsalert.data.db.AppDatabase/$version.json").readText()).getJSONObject("database")
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null).use { db ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val e = entities.getJSONObject(i)
                val table = e.getString("tableName")
                db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
                e.optJSONArray("indices")?.let { idx ->
                    for (j in 0 until idx.length()) db.execSQL(idx.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            db.version = version
            fill(db)
        }
    }

    private fun open(name: String) = Room.databaseBuilder(context, AppDatabase::class.java, name)
        .addMigrations(Migrations.MIGRATION_2_3)
        .allowMainThreadQueries().build()

    @Test
    fun version1DataSurvivesUpgradeTo3() = runBlocking {
        create("migration-v1.db", 1) { v1 ->
            v1.execSQL("INSERT INTO category (id, name, color, defaultLevel, isSystem) VALUES (1, '미분류', 0, 'M', 1)")
            v1.execSQL("INSERT INTO category (id, name, color, defaultLevel, isSystem) VALUES (2, '큐', 0, 'H', 0)")
            v1.execSQL("INSERT INTO template (id, sender, pattern, categoryId, levelOverride, hitCount, firstSeen, lastSeen, enabled) VALUES (1, '15441544', 'p', 2, NULL, 1, 0, 0, 1)")
            v1.execSQL("INSERT INTO message (id, dedupKey, providerId, source, sender, body, sentAt, receivedAt, templateId, categoryId, level, classifiedBy) VALUES (1, 'k', NULL, 'SMS', '15441544', 'b', 0, 0, 1, 2, 'H', 'TEMPLATE')")
        }
        val db = open("migration-v1.db")
        assertEquals("큐", db.categoryDao().get(2)!!.name)
        assertEquals(1, db.messageDao().forTemplate(1).size)
        assertEquals(kr.opsalert.classifier.AlertState.NONE, db.messageDao().get(1)!!.alertState)
        assertEquals(Level.H, db.categoryDao().get(1)!!.defaultLevel)
        val names = db.conditionDao().all().map { it.condition.name }.toSet()
        assertEquals(setOf("전체 대량 발생", "큐 급증"), names)
        val queue = db.conditionDao().all().first { it.condition.name == "큐 급증" }
        assertEquals(2L, queue.condition.categoryId)
        assertEquals(listOf(ValueOp.BASELINE, ValueOp.PREV_RATIO), queue.values.sortedBy { it.position }.map { it.op })
        assertEquals(4, db.openHelper.readableDatabase.version)
        db.close()
    }

    @Test
    fun version2RulesAndTagLevelsBecomeConditions() = runBlocking {
        create("migration-v2.db", 2) { v2 ->
            v2.execSQL("INSERT INTO category (id, name, color, defaultLevel, isSystem) VALUES (1, '미분류', 0, 'M', 1)")
            v2.execSQL("INSERT INTO category (id, name, color, defaultLevel, isSystem) VALUES (2, '테이블스페이스', 0, 'L', 0)")
            v2.execSQL("INSERT INTO level_rule (id, categoryId, matchType, expression, level, priority) VALUES (1, 2, 'REGEX', 'USAGE : 9[5-9]', 'H', 1)")
            v2.execSQL("INSERT INTO template (id, sender, pattern, categoryId, levelOverride, hitCount, firstSeen, lastSeen, enabled) VALUES (1, '15441544', 'p', 2, NULL, 1, 0, 0, 1)")
            v2.execSQL("INSERT INTO message (id, dedupKey, providerId, source, sender, body, sentAt, receivedAt, templateId, categoryId, level, classifiedBy) VALUES (1, 'k', NULL, 'SMS', '15441544', 'b', 0, 0, 1, 2, 'H', 'TAG')")
            v2.execSQL("INSERT INTO tag (id, kind, name, level, mutedUntil) VALUES (1, 'HOST_GROUP', 'rnexia*', 'H', NULL)")
            v2.execSQL("INSERT INTO tag (id, kind, name, level, mutedUntil) VALUES (2, 'SYMPTOM', '데드락', 'H', NULL)")
            v2.execSQL("INSERT INTO tag (id, kind, name, level, mutedUntil) VALUES (3, 'CUSTOM', '결제', 'M', NULL)")
            v2.execSQL("INSERT INTO tag (id, kind, name, level, mutedUntil) VALUES (4, 'SYMPTOM', '큐적체', NULL, NULL)")
            v2.execSQL("INSERT INTO tag_rule (id, tagId, mode, value) VALUES (1, 2, 'KEYWORD', '(?i)deadlock')")
            v2.execSQL("INSERT INTO tag_rule (id, tagId, mode, value) VALUES (2, 1, 'FAMILY', 'rnexia#')")
            v2.execSQL("INSERT INTO message_tag (messageId, tagId) VALUES (1, 2)")
            v2.execSQL("INSERT INTO message_tag (messageId, tagId) VALUES (1, 1)")
            v2.execSQL("INSERT INTO tag_reject (`key`) VALUES ('SYMPTOM|오류')")
            v2.execSQL("INSERT INTO tag_reject (`key`) VALUES ('DB|USAGE')")
        }
        val db = open("migration-v2.db")
        // 현상 태그는 사라지고 나머지 태그는 등급 없는 이름표로 남는다
        assertEquals(setOf("결제", "rnexia*"), db.tagDao().all().map { it.name }.toSet())
        assertTrue(db.tagDao().all().all { it.level == null })
        assertEquals(listOf("rnexia*"), db.tagDao().tagsForMessage(1).map { it.name })
        assertEquals(listOf("DB|USAGE"), db.tagDao().rejects())
        assertEquals(kr.opsalert.classifier.ClassifiedBy.TAG, db.messageDao().get(1)!!.classifiedBy)

        val conds = db.conditionDao().all().associateBy { it.condition.name }
        val rule = conds.getValue("테이블스페이스 규칙: USAGE : 9[5-9]")
        assertEquals(Tier.CATEGORY, rule.condition.tier)
        assertEquals(2L, rule.condition.categoryId)
        assertEquals(ValueOp.REGEX, rule.values.single().op)
        assertEquals(Level.H, rule.condition.level)

        val deadlock = conds.getValue("현상 데드락")
        assertNull(deadlock.condition.categoryId)
        assertEquals("(?i)deadlock", deadlock.values.single().text)

        assertEquals(Tier.CATEGORY, conds.getValue("태그 rnexia*").condition.tier)
        assertEquals("1", conds.getValue("태그 rnexia*").condition.tagIds)
        assertEquals(Tier.USER_TAG, conds.getValue("태그 결제").condition.tier)
        assertEquals(Level.M, conds.getValue("태그 결제").condition.level)
        assertEquals(CondKind.ALERT, conds.getValue("전체 대량 발생").condition.kind)
        assertEquals(5, conds.size)
        assertEquals(Level.H, db.categoryDao().get(1)!!.defaultLevel)
        db.close()
    }

    @Test
    fun version3UpgradesTo4WithBlackoutsAndBaselineColumns() = runBlocking {
        create("migration-v3.db", 3) { v3 ->
            v3.execSQL("INSERT INTO category (id, name, color, defaultLevel, isSystem) VALUES (1, '미분류', 0, 'H', 1)")
            v3.execSQL("INSERT INTO category (id, name, color, defaultLevel, isSystem) VALUES (2, '큐', 0, 'M', 0)")
            v3.execSQL(
                "INSERT INTO condition (id, name, kind, tier, categoryId, tagIds, days, useValue, valueMatch, volumeMode, volumeMinutes, volumeCount, combine, level, allowH, suppressVolume, enabled, createdAt) " +
                    "VALUES (1, '반복', 'ALERT', 'CATEGORY', 2, '', 127, 0, 'OR', 'COUNT', 10, 3, 'OR', 'M', 1, 0, 1, 0)",
            )
            v3.execSQL("INSERT INTO baseline (categoryId, varName, targetKey, count, p50, p90, p95, p99, computedAt, mode, manual) VALUES (2, '큐길이', 'Q1', 30, 1, 2, 3, 4, 0, 'FROZEN', NULL)")
        }
        val db = open("migration-v3.db")
        assertEquals(4, db.openHelper.readableDatabase.version)
        val c = db.conditionDao().all().single()
        assertEquals(false, c.condition.volumePerTarget)
        val b = db.baselineDao().all().single()
        assertEquals(3.0, b.p95!!, 0.0)
        assertNull(b.p5)
        assertEquals(kr.opsalert.data.db.BaselineMode.FROZEN, b.mode)
        assertTrue(db.blackoutDao().all().isEmpty())
        db.blackoutDao().insert(kr.opsalert.data.db.BlackoutEntity(name = "새벽", startMinute = 0, endMinute = 360, categoryIds = "2"))
        assertEquals("새벽", db.blackoutDao().all().single().name)
        db.close()
    }
}
