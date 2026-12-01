package kr.opsalert.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface CategoryDao {
    @Query("SELECT * FROM category ORDER BY isSystem DESC, name")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM category WHERE id = :id")
    suspend fun get(id: Long): CategoryEntity?

    @Insert
    suspend fun insert(category: CategoryEntity): Long
}

@Dao
interface TemplateDao {
    @Query("SELECT * FROM template WHERE sender = :sender AND pattern = :pattern")
    suspend fun find(sender: String, pattern: String): TemplateEntity?

    @Query("SELECT * FROM template WHERE sender = :sender AND enabled = 1")
    suspend fun forSender(sender: String): List<TemplateEntity>

    @Insert
    suspend fun insert(template: TemplateEntity): Long
}

@Dao
interface LevelRuleDao {
    @Query("SELECT * FROM level_rule WHERE categoryId = :categoryId ORDER BY priority")
    suspend fun forCategory(categoryId: Long): List<LevelRuleEntity>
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
