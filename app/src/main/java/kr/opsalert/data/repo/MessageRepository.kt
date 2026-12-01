package kr.opsalert.data.repo

import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.MessageDao
import kr.opsalert.data.db.MessageEntity
import kr.opsalert.data.db.MessageRow
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MessageRepository @Inject constructor(
    private val messageDao: MessageDao,
) {
    fun recent(): Flow<List<MessageRow>> = messageDao.observeRecent()
    fun totalCount(): Flow<Int> = messageDao.observeCount()
    fun countSince(since: Long): Flow<Int> = messageDao.observeCountSince(since)
    fun unclassifiedCount(): Flow<Int> = messageDao.observeCountInCategory(CategoryEntity.UNCLASSIFIED_ID)

    suspend fun exists(dedupKey: String): Boolean = messageDao.exists(dedupKey)

    /** @return 저장된 행 id, 중복이면 null */
    suspend fun insert(message: MessageEntity): Long? =
        messageDao.insert(message).takeIf { it > 0 }
}
