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

    @Query("UPDATE template SET varDefs = :defs WHERE id = :id")
    suspend fun setVarDefs(id: Long, defs: String?)

    @Query("SELECT * FROM template WHERE categoryId = :categoryId")
    suspend fun inCategory(categoryId: Long): List<TemplateEntity>

    @Query("UPDATE template SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE template SET hitCount = hitCount + :n, lastSeen = MAX(lastSeen, :at), firstSeen = MIN(firstSeen, :first) WHERE id = :id")
    suspend fun hit(id: Long, at: Long, n: Int = 1, first: Long = at)

    /** 미분류 템플릿 일반화 (흡수). 다른 템플릿과 패턴이 겹치면 UNIQUE 제약으로 실패한다. */
    @Query("UPDATE template SET pattern = :pattern, varDefs = NULL, hitCount = hitCount + 1, lastSeen = MAX(lastSeen, :at) WHERE id = :id")
    suspend fun generalizeAndHit(id: Long, pattern: String, at: Long)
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
    val alertState: kr.opsalert.classifier.AlertState,
    val decisionNote: String?,
    val vars: String?,
    val targetKey: String?,
)

data class MessageFactsRow(
    val id: Long,
    val receivedAt: Long,
    val categoryId: Long,
    val templateId: Long?,
    val vars: String?,
    val targetKey: String?,
    val body: String,
)

data class MessageVarsRow(val categoryId: Long, val vars: String?, val targetKey: String?)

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
               m.alertState, m.decisionNote, m.vars, m.targetKey,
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
               m.alertState, m.decisionNote, m.vars, m.targetKey,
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

    @Query("UPDATE message SET vars = :vars, targetKey = :targetKey WHERE id = :id")
    suspend fun setVars(id: Long, vars: String?, targetKey: String?)

    @Query(
        """UPDATE message SET level = :level, classifiedBy = :by, alertState = :state, decisionNote = :note,
           incidentKey = :incidentKey WHERE id = :id""",
    )
    suspend fun setDecision(
        id: Long,
        level: Level,
        by: ClassifiedBy,
        state: kr.opsalert.classifier.AlertState,
        note: String?,
        incidentKey: String?,
    )

    /** 판정용: since 이후 문자 (태그는 따로) */
    @Query("SELECT id, receivedAt, categoryId, templateId, vars, targetKey, body FROM message WHERE receivedAt >= :since ORDER BY receivedAt, id")
    suspend fun factsSince(since: Long): List<MessageFactsRow>

    @Query("SELECT messageId, tagId FROM message_tag WHERE messageId IN (SELECT id FROM message WHERE receivedAt >= :since)")
    suspend fun tagLinksSince(since: Long): List<MessageTagEntity>

    /** 평소값 계산용: since 이후 변수 값이 있는 문자 */
    @Query("SELECT categoryId, vars, targetKey FROM message WHERE receivedAt >= :since AND vars IS NOT NULL AND categoryId != 1")
    suspend fun varsSince(since: Long): List<MessageVarsRow>

    @Query("SELECT COUNT(*) FROM message WHERE alertState = 'NOTIFIED' AND receivedAt >= :since")
    fun observeNotifiedSince(since: Long): Flow<Int>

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

data class ConditionWithValues(
    @Embedded val condition: ConditionEntity,
    @androidx.room.Relation(parentColumn = "id", entityColumn = "conditionId")
    val values: List<ConditionValueEntity>,
)

@Dao
interface ConditionDao {
    @androidx.room.Transaction
    @Query("SELECT * FROM condition ORDER BY tier, kind, name")
    fun observeAll(): Flow<List<ConditionWithValues>>

    @androidx.room.Transaction
    @Query("SELECT * FROM condition ORDER BY tier, kind, name")
    suspend fun all(): List<ConditionWithValues>

    @androidx.room.Transaction
    @Query("SELECT * FROM condition WHERE id = :id")
    suspend fun get(id: Long): ConditionWithValues?

    @androidx.room.Transaction
    @Query("SELECT * FROM condition WHERE categoryId = :categoryId ORDER BY kind, name")
    fun observeForCategory(categoryId: Long): Flow<List<ConditionWithValues>>

    @Insert
    suspend fun insert(c: ConditionEntity): Long

    @Update
    suspend fun update(c: ConditionEntity)

    @Query("DELETE FROM condition WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE condition SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM condition_value WHERE conditionId = :id")
    suspend fun clearValues(id: Long)

    @Insert
    suspend fun insertValues(values: List<ConditionValueEntity>)

    @Query("SELECT COUNT(*) FROM condition WHERE categoryId = :categoryId AND name = :name")
    suspend fun countNamed(categoryId: Long, name: String): Int

    @androidx.room.Transaction
    @Query("SELECT * FROM condition WHERE categoryId = :categoryId AND name = :name LIMIT 1")
    suspend fun findNamed(categoryId: Long, name: String): ConditionWithValues?
}

@Dao
interface BaselineDao {
    @Query("SELECT * FROM baseline")
    suspend fun all(): List<BaselineEntity>

    @Query("SELECT * FROM baseline WHERE categoryId = :categoryId ORDER BY varName, targetKey")
    fun observeForCategory(categoryId: Long): Flow<List<BaselineEntity>>

    @Query("SELECT * FROM baseline WHERE categoryId = :categoryId AND varName = :varName AND targetKey = :targetKey")
    suspend fun get(categoryId: Long, varName: String, targetKey: String): BaselineEntity?

    @Upsert
    suspend fun upsert(rows: List<BaselineEntity>)

    @Query("DELETE FROM baseline WHERE categoryId = :categoryId AND varName = :varName AND targetKey = :targetKey")
    suspend fun delete(categoryId: Long, varName: String, targetKey: String)
}

@Dao
interface IncidentDao {
    @Query("SELECT * FROM incident WHERE `key` = :key")
    suspend fun get(key: String): IncidentEntity?

    @Upsert
    suspend fun upsert(i: IncidentEntity)

    @Query("DELETE FROM incident WHERE lastAt < :before")
    suspend fun prune(before: Long)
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

fun TagRuleEntity.toRef() = TagRuleRef(tagId, mode, value)

@Dao
interface BlackoutDao {
    @Query("SELECT * FROM blackout ORDER BY until IS NULL, createdAt DESC")
    fun observeAll(): Flow<List<BlackoutEntity>>

    @Query("SELECT * FROM blackout")
    suspend fun all(): List<BlackoutEntity>

    @Query("SELECT * FROM blackout WHERE id = :id")
    suspend fun get(id: Long): BlackoutEntity?

    @Insert
    suspend fun insert(b: BlackoutEntity): Long

    @Update
    suspend fun update(b: BlackoutEntity)

    @Query("DELETE FROM blackout WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE blackout SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    /** 끝난 일회성 일정 정리 */
    @Query("DELETE FROM blackout WHERE until IS NOT NULL AND until < :before AND startMinute IS NULL")
    suspend fun pruneExpired(before: Long)
}

/** 현황판 한 줄 */
data class DashRow(
    val receivedAt: Long,
    val categoryId: Long,
    val level: Level,
    val alertState: kr.opsalert.classifier.AlertState,
)

data class TagCount(val tagId: Long, val kind: kr.opsalert.classifier.TagKind, val name: String, val count: Int)

data class CategoryCount(val categoryId: Long, val count: Int)

@Dao
interface DashboardDao {
    @Query("SELECT receivedAt, categoryId, level, alertState FROM message WHERE receivedAt >= :since")
    fun observeRows(since: Long): Flow<List<DashRow>>

    @Query(
        """SELECT t.id AS tagId, t.kind AS kind, t.name AS name, COUNT(*) AS count
           FROM message_tag mt JOIN message m ON m.id = mt.messageId JOIN tag t ON t.id = mt.tagId
           WHERE m.receivedAt >= :since GROUP BY t.id ORDER BY count DESC LIMIT :limit""",
    )
    fun observeTagCounts(since: Long, limit: Int): Flow<List<TagCount>>

    @Query(
        """SELECT m.categoryId AS categoryId, COUNT(*) AS count FROM message_tag mt JOIN message m ON m.id = mt.messageId
           WHERE mt.tagId = :tagId AND m.receivedAt >= :since GROUP BY m.categoryId ORDER BY count DESC""",
    )
    suspend fun tagByCategory(tagId: Long, since: Long): List<CategoryCount>
}
