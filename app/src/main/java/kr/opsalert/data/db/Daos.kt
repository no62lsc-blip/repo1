package kr.opsalert.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kr.opsalert.classifier.ClassifiedBy
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.LevelRuleRef
import kr.opsalert.classifier.TagKind
import kr.opsalert.classifier.TagRuleRef

data class CategorySummary(
    @Embedded val category: CategoryEntity,
    val templateCount: Int,
    val messageCount: Int,
)

@Dao
interface CategoryDao {
    @Query("SELECT * FROM category ORDER BY isSystem DESC, name")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query(
        """
        SELECT c.*,
               (SELECT COUNT(*) FROM template t WHERE t.categoryId = c.id) AS templateCount,
               (SELECT COUNT(*) FROM message m WHERE m.categoryId = c.id) AS messageCount
        FROM category c ORDER BY c.isSystem DESC, c.name
        """,
    )
    fun observeSummaries(): Flow<List<CategorySummary>>

    @Query("SELECT * FROM category WHERE id = :id")
    fun observe(id: Long): Flow<CategoryEntity?>

    @Query("SELECT * FROM category WHERE id = :id")
    suspend fun get(id: Long): CategoryEntity?

    @Query("SELECT * FROM category ORDER BY isSystem DESC, name")
    suspend fun all(): List<CategoryEntity>

    @Query("SELECT * FROM category WHERE name = :name LIMIT 1")
    suspend fun findByName(name: String): CategoryEntity?

    @Insert
    suspend fun insert(category: CategoryEntity): Long

    @Update
    suspend fun update(category: CategoryEntity)

    @Delete
    suspend fun delete(category: CategoryEntity)
}

data class TemplateRow(
    @Embedded val template: TemplateEntity,
    val messageCount: Int,
    val example: String?,
)

@Dao
interface TemplateDao {
    @Query("SELECT * FROM template WHERE sender = :sender AND pattern = :pattern")
    suspend fun find(sender: String, pattern: String): TemplateEntity?

    @Query("SELECT * FROM template WHERE id = :id")
    suspend fun get(id: Long): TemplateEntity?

    @Query("SELECT * FROM template WHERE sender = :sender AND enabled = 1")
    suspend fun forSender(sender: String): List<TemplateEntity>

    @Query("SELECT * FROM template WHERE sender = :sender AND categoryId = :categoryId")
    suspend fun forSenderInCategory(sender: String, categoryId: Long): List<TemplateEntity>

    @Query("SELECT * FROM template WHERE enabled = 1")
    suspend fun allEnabled(): List<TemplateEntity>

    @Query("SELECT pattern FROM template")
    suspend fun allPatterns(): List<String>

    @Query("SELECT COUNT(*) FROM template")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM template WHERE categoryId = :categoryId")
    suspend fun countInCategory(categoryId: Long): Int

    @Query("SELECT COUNT(*) FROM template WHERE categoryId = 1 AND enabled = 1")
    fun observeUnclassifiedCount(): Flow<Int>

    @Query(
        """
        SELECT t.*,
               (SELECT COUNT(*) FROM message m WHERE m.templateId = t.id) AS messageCount,
               (SELECT m.body FROM message m WHERE m.templateId = t.id ORDER BY m.receivedAt DESC LIMIT 1) AS example
        FROM template t WHERE t.categoryId = :categoryId
        ORDER BY t.lastSeen DESC
        """,
    )
    fun observeInCategory(categoryId: Long): Flow<List<TemplateRow>>

    /** 중복(sender, pattern)이면 -1 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(template: TemplateEntity): Long

    @Update
    suspend fun update(template: TemplateEntity)

    @Query("DELETE FROM template WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE template SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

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

    @Query("SELECT * FROM level_rule WHERE categoryId = :categoryId ORDER BY priority, id")
    fun observeForCategory(categoryId: Long): Flow<List<LevelRuleEntity>>

    @Query("SELECT * FROM level_rule ORDER BY categoryId, priority")
    suspend fun all(): List<LevelRuleEntity>

    @Insert
    suspend fun insert(rule: LevelRuleEntity): Long

    @Query("DELETE FROM level_rule WHERE id = :id")
    suspend fun delete(id: Long)
}

/** 메시지 목록 화면용 행 */
data class MessageRow(
    val id: Long,
    val sender: String,
    val body: String,
    val receivedAt: Long,
    val source: MessageSource,
    val level: Level,
    val classifiedBy: ClassifiedBy,
    val templateId: Long?,
    val categoryId: Long,
    val categoryName: String,
    val categoryColor: Long,
    /** "종류|이름" 을 줄바꿈으로 이은 것 */
    val tags: String?,
)

/** 태그 다시 계산용 최소 정보 */
data class MessageBody(val id: Long, val body: String, val templateId: Long?)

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
        SELECT m.id, m.sender, m.body, m.receivedAt, m.source, m.level, m.classifiedBy, m.templateId, m.categoryId,
               c.name AS categoryName, c.color AS categoryColor,
               (SELECT group_concat(t.kind || '|' || t.name, char(10))
                  FROM message_tag mt JOIN tag t ON t.id = mt.tagId WHERE mt.messageId = m.id) AS tags
        FROM message m JOIN category c ON c.id = m.categoryId
        WHERE (:tagId IS NULL OR m.id IN (SELECT messageId FROM message_tag WHERE tagId = :tagId))
        ORDER BY m.receivedAt DESC
        LIMIT :limit
        """,
    )
    fun observeRecent(tagId: Long? = null, limit: Int = 500): Flow<List<MessageRow>>

    @Query(
        """
        SELECT m.id, m.sender, m.body, m.receivedAt, m.source, m.level, m.classifiedBy, m.templateId, m.categoryId,
               c.name AS categoryName, c.color AS categoryColor,
               (SELECT group_concat(t.kind || '|' || t.name, char(10))
                  FROM message_tag mt JOIN tag t ON t.id = mt.tagId WHERE mt.messageId = m.id) AS tags
        FROM message m JOIN category c ON c.id = m.categoryId
        WHERE m.id = :id
        """,
    )
    fun observeRow(id: Long): Flow<MessageRow?>

    @Query("SELECT * FROM message WHERE id = :id")
    suspend fun get(id: Long): MessageEntity?

    @Query("SELECT * FROM message WHERE templateId = :templateId")
    suspend fun forTemplate(templateId: Long): List<MessageEntity>

    @Query("SELECT * FROM message WHERE templateId = :templateId ORDER BY receivedAt DESC LIMIT :limit")
    suspend fun latestForTemplate(templateId: Long, limit: Int): List<MessageEntity>

    @Query("SELECT * FROM message WHERE sender = :sender AND categoryId = :categoryId")
    suspend fun forSenderInCategory(sender: String, categoryId: Long): List<MessageEntity>

    @Query("SELECT id, body, templateId FROM message WHERE id > :afterId ORDER BY id LIMIT :limit")
    suspend fun bodiesAfter(afterId: Long, limit: Int): List<MessageBody>

    @Query("UPDATE message SET templateId = :templateId, categoryId = :categoryId, level = :level, classifiedBy = :by WHERE id = :id")
    suspend fun reclassify(id: Long, templateId: Long?, categoryId: Long, level: Level, by: ClassifiedBy)

    /** 카테고리를 지울 때 남은 문자를 미분류로 */
    @Query("UPDATE message SET categoryId = 1, classifiedBy = 'UNMATCHED' WHERE categoryId = :categoryId")
    suspend fun releaseCategory(categoryId: Long)

    @Query("SELECT COUNT(*) FROM message")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM message WHERE receivedAt >= :since")
    fun observeCountSince(since: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM message WHERE categoryId = :categoryId")
    fun observeCountInCategory(categoryId: Long): Flow<Int>
}

data class TagSummary(
    @Embedded val tag: TagEntity,
    val messageCount: Int,
    val ruleCount: Int,
)

@Dao
interface TagDao {
    @Query(
        """
        SELECT t.*,
               (SELECT COUNT(*) FROM message_tag mt WHERE mt.tagId = t.id) AS messageCount,
               (SELECT COUNT(*) FROM tag_rule r WHERE r.tagId = t.id) AS ruleCount
        FROM tag t ORDER BY t.kind, t.name
        """,
    )
    fun observeSummaries(): Flow<List<TagSummary>>

    @Query("SELECT * FROM tag ORDER BY kind, name")
    suspend fun all(): List<TagEntity>

    @Query("SELECT * FROM tag WHERE id = :id")
    suspend fun get(id: Long): TagEntity?

    @Query("SELECT * FROM tag WHERE kind = :kind AND name = :name")
    suspend fun find(kind: TagKind, name: String): TagEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(tag: TagEntity): Long

    @Update
    suspend fun update(tag: TagEntity)

    @Query("DELETE FROM tag WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM tag_rule")
    suspend fun rules(): List<TagRuleEntity>

    @Query("SELECT * FROM tag_rule WHERE tagId = :tagId ORDER BY mode, value")
    fun observeRulesFor(tagId: Long): Flow<List<TagRuleEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRule(rule: TagRuleEntity): Long

    @Query("DELETE FROM tag_rule WHERE id = :id")
    suspend fun deleteRule(id: Long)

    @Query("SELECT `key` FROM tag_reject")
    suspend fun rejects(): List<String>

    @Query("SELECT COUNT(*) FROM tag_reject")
    fun observeRejectCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReject(reject: TagRejectEntity)

    @Query("DELETE FROM tag_reject WHERE `key` = :key")
    suspend fun deleteReject(key: String)

    @Query("DELETE FROM tag_reject")
    suspend fun clearRejects()

    @Query("SELECT * FROM template_tag")
    suspend fun allTemplateTags(): List<TemplateTagEntity>

    @Query("SELECT t.* FROM tag t JOIN template_tag tt ON tt.tagId = t.id WHERE tt.templateId = :templateId ORDER BY t.kind, t.name")
    suspend fun templateTags(templateId: Long): List<TagEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTemplateTag(link: TemplateTagEntity)

    @Query("DELETE FROM template_tag WHERE templateId = :templateId")
    suspend fun clearTemplateTags(templateId: Long)

    @Query("SELECT t.* FROM tag t JOIN message_tag mt ON mt.tagId = t.id WHERE mt.messageId = :messageId ORDER BY t.kind, t.name")
    suspend fun tagsForMessage(messageId: Long): List<TagEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessageTags(links: List<MessageTagEntity>)

    @Query("DELETE FROM message_tag WHERE messageId = :messageId")
    suspend fun clearMessageTags(messageId: Long)

    @Query("DELETE FROM message_tag")
    suspend fun clearAllMessageTags()

    /** 문자가 하나 이상 붙은 태그 (메시지 탭 필터용) */
    @Query(
        """
        SELECT t.*, COUNT(mt.messageId) AS messageCount, 0 AS ruleCount
        FROM tag t JOIN message_tag mt ON mt.tagId = t.id
        GROUP BY t.id ORDER BY messageCount DESC
        """,
    )
    fun observeUsed(): Flow<List<TagSummary>>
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
fun TagRuleEntity.toRef() = TagRuleRef(tagId, mode, value)
