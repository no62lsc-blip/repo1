package kr.opsalert

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kr.opsalert.data.db.AppDatabase
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 2단계 앱(DB 버전 1)에 쌓인 데이터가 3단계 업데이트 후에도 남는지.
 * 내보낸 1.json 스키마로 v1 DB를 만들고 현재 Room으로 연다. Room은 마이그레이션 뒤 스키마를 검증하므로
 * 자동 마이그레이션 결과가 2.json과 다르면 여기서 실패한다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MigrationTest {
    @Test
    fun version1DataSurvivesUpgradeTo2() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "migration-test.db"
        context.deleteDatabase(name)
        val schema = JSONObject(File("schemas/kr.opsalert.data.db.AppDatabase/1.json").readText()).getJSONObject("database")

        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile?.mkdirs() }, null).use { v1 ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val e = entities.getJSONObject(i)
                val table = e.getString("tableName")
                v1.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
                e.optJSONArray("indices")?.let { idx ->
                    for (j in 0 until idx.length()) v1.execSQL(idx.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) v1.execSQL(setup.getString(i))
            v1.version = 1
            v1.execSQL("INSERT INTO category (id, name, color, defaultLevel, isSystem) VALUES (1, '미분류', 0, 'M', 1)")
            v1.execSQL("INSERT INTO category (id, name, color, defaultLevel, isSystem) VALUES (2, '큐', 0, 'H', 0)")
            v1.execSQL("INSERT INTO template (id, sender, pattern, categoryId, levelOverride, hitCount, firstSeen, lastSeen, enabled) VALUES (1, '15441544', 'p', 2, NULL, 1, 0, 0, 1)")
            v1.execSQL("INSERT INTO message (id, dedupKey, providerId, source, sender, body, sentAt, receivedAt, templateId, categoryId, level, classifiedBy) VALUES (1, 'k', NULL, 'SMS', '15441544', 'b', 0, 0, 1, 2, 'H', 'TEMPLATE')")
        }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build()
        assertEquals("큐", db.categoryDao().get(2)!!.name)
        assertEquals(1, db.messageDao().forTemplate(1).size)
        assertEquals(0, db.tagDao().all().size)
        assertEquals(2, db.openHelper.readableDatabase.version)
        db.close()
    }
}
