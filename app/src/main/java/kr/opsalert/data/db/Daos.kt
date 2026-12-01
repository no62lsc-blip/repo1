package kr.opsalert.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kr.opsalert.classifier.LevelRuleRef

@Dao
interface CategoryDao {
    @Query("SELECT * FROM category ORDER BY isSystem DESC, name")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM category WHERE id = :id")
    suspend fun get(id: Long): CategoryEntity?

    @Query("SELECT * FROM category ORDER BY isSystem DESC, name")
    suspend fun all(): List<CategoryEntity>

    @Query("SELECT * FROM category WHERE name = :name LIMIT 1")
    suspend fun findByName(name: String): CategoryEntity?

    @Insert
    suspend fun insert(category: CategoryEntity): Long
}

@Dao
interface TemplateDao {
    @Query("SELECT * FROM template WHERE sender = :sender AND pattern = :pattern")
    suspend fun find(sender: String, pattern: String): TemplateEntity?

    @Query("SELECT * FROM template WHERE sender = :sender AND enabled = 1")
    suspend fun forSender(sender: String): List<TemplateEntity>

    @Query("SELECT * FROM template WHERE enabled = 1")
    suspend fun allEnabled(): List<TemplateEntity>

    @Query("SELECT COUNT(*) FROM template")
    fun observeCount(): Flow<Int>

    /** 중복(sender, pattern)이면 -1 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(template: TemplateEntity): Long

    @Query("UPDATE template SET hitCount = hitCount + :n, lastSeen = MAX(lastSeen, :at), firstSeen = MIN(firstSeen, :first) WHERE id = :id")
    suspend fun hit(id: Long, at: Long, n: Int = 1, first: Long = at)

    /** 미분류 템플릿 일반화 (흡수). 다른 템플릿과 패턴이 겹치면 UNIQUE 제약으로 실패한다. */
    @Query("UPDATE template SET pattern = :pattern, hitCount = hitCount + 1, lastSeen = MAX(lastSeen, :at) WHERE id = :id")
    suspend fun generalizeAndHit(id: Long, pattern: String, at: Long)
}

@Dao
interface LevelRuleDao {
    @Query("SELECT * FROM level_rule WHERE categoryId = :categoryId ORDER BY priority")
    suspend fun forCategory(categoryId: Long): List<LevelRuleEntity>

    @Query("SELECT * FROM level_rule ORDER BY categoryId, priority")
    suspend fun all(): List<LevelRuleEntity>
}

/** 메시지 목록 화면용 행 */
data class MessageRow(
    val id: Long,
    val sender: String,
    val body: String,
    val receivedAt: Long,
    val source: MessageSource,
    val level: kr.opsalert.classifier.Level,
    val categoryName: String,
    val categoryColor: Long,
)

@Dao
interface MessageDao {
    /** 중복(dedupKey 충돌)이면 -1을 돌려준다. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(message: MessageEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(messages: List<MessageEntity>): List<Long>

    @Query("SELECT EXISTS(SELECT 1 FROM message WHERE dedupKey = :key)")
    suspend fun exists(key: String): Boolean

    /** keys는 호출 측에서 500개 이하로 나눠 넘긴다 (SQLite 변수 개수 제한) */
    @Query("SELECT dedupKey FROM message WHERE dedupKey IN (:keys)")
    suspend fun existingKeys(keys: List<String>): List<String>

    @Query(
        """
        SELECT m.id, m.sender, m.body, m.receivedAt, m.source, m.level,
               c.name AS categoryName, c.color AS categoryColor
        FROM message m JOIN category c ON c.id = m.categoryId
        ORDER BY m.receivedAt DESC
        LIMIT :limit
        """,
    )
    fun observeRecent(limit: Int = 500): Flow<List<MessageRow>>

    @Query("SELECT COUNT(*) FROM message")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM message WHERE receivedAt >= :since")
    fun observeCountSince(since: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM message WHERE categoryId = :categoryId")
    fun observeCountInCategory(categoryId: Long): Flow<Int>
}

@Dao
interface AlertDao {
    @Insert
    suspend fun insert(alert: AlertEntity): Long

    @Query("SELECT * FROM alert WHERE status = 'ACTIVE' ORDER BY raisedAt")
    fun observeActive(): Flow<List<AlertEntity>>
}

@Dao
interface LevelConfigDao {
    @Query("SELECT * FROM level_config")
    fun observeAll(): Flow<List<LevelConfigEntity>>

    @Upsert
    suspend fun upsert(config: LevelConfigEntity)
}

fun LevelRuleEntity.toRef() = LevelRuleRef(id, matchType, expression, level, priority)
