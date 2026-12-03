package kr.opsalert.classify

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kr.opsalert.classifier.DedupKey
import kr.opsalert.classifier.Level
import kr.opsalert.classifier.MatchKind
import kr.opsalert.classifier.SenderNormalizer
import kr.opsalert.classifier.TemplateMatcher
import kr.opsalert.classifier.TemplateMiner
import kr.opsalert.classifier.TemplateRef
import kr.opsalert.data.db.AppDatabase
import kr.opsalert.data.db.CategoryEntity
import kr.opsalert.data.db.MessageEntity
import kr.opsalert.data.db.TemplateEntity
import kr.opsalert.data.repo.SettingsRepository
import kr.opsalert.sms.IncomingMessage
import kr.opsalert.sms.MmsReader
import kr.opsalert.sms.SmsInboxReader
import javax.inject.Inject
import javax.inject.Singleton

/** 사용자가 템플릿 묶음에 지정한 카테고리 */
sealed interface CategoryChoice {
    data class Existing(val categoryId: Long) : CategoryChoice
    data class New(val name: String, val level: Level) : CategoryChoice
}

/** 가져오기 1단계 결과: 사용자가 검토·태깅할 묶음 */
class PreparedImport internal constructor(
    /** 새로 가져올 문자 (이미 저장된 것 제외) */
    internal val messages: List<IncomingMessage>,
    /** messages 인덱스 -> 기존 템플릿 id (이미 있는 템플릿에 맞은 문자) */
    internal val autoMatched: Map<Int, Long>,
    /** 기존 템플릿에 맞지 않은 문자들의 묶음. memberKeys = messages 인덱스 */
    val clusters: List<TemplateMiner.Cluster>,
    val scanned: Int,
    val alreadyStored: Int,
) {
    val newCount: Int get() = messages.size
    val autoMatchedCount: Int get() = autoMatched.size
}

data class ImportResult(
    val stored: Int,
    val templatesCreated: Int,
    val categoriesCreated: Int,
    val byLevel: Map<Level, Int>,
)

/**
 * 초기 일괄 분류 (F1).
 * prepare: 문자함에서 관제 번호 문자를 읽고, 기존 템플릿에 맞는 것은 자동 분류, 나머지는 템플릿 묶음으로 뽑는다.
 * commit: 사용자가 지정한 카테고리로 템플릿과 메시지를 한 번에 저장한다. 지정하지 않은 묶음은 미분류.
 */
@Singleton
class BulkImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val tagService: TagService,
    private val variables: VariableService,
    private val monitor: MonitorService,
    private val baselines: BaselineService,
) {
    suspend fun prepare(sinceMillis: Long): PreparedImport = withContext(Dispatchers.IO) {
        val senders = settings.currentSenders()
        val sms = SmsInboxReader(context.contentResolver).read(senders, sinceMillis)
        val mms = MmsReader(context.contentResolver).readInboxSince(sinceMillis)
            .filter { SenderNormalizer.normalize(it.sender) in senders }
        val scanned = (sms + mms)
            .map { it.copy(sender = SenderNormalizer.normalize(it.sender)) }
            .sortedBy { it.receivedAt }

        // 이미 저장된 문자 제외 (dedupKey)
        val keys = scanned.map { DedupKey.of(it.sender, it.sentAt, it.body) }
        val existing = HashSet<String>()
        keys.distinct().chunked(500).forEach { existing += db.messageDao().existingKeys(it) }
        val fresh = scanned.filterIndexed { i, _ -> keys[i] !in existing }
            .distinctBy { DedupKey.of(it.sender, it.sentAt, it.body) }

        val templates = db.templateDao().allEnabled().map { TemplateRef(it.id, it.sender, it.pattern) }
        val matcher = TemplateMatcher(templates, settings.currentSimilarityThreshold())
        val autoMatched = HashMap<Int, Long>()
        val toMine = mutableListOf<TemplateMiner.Input>()
        fresh.forEachIndexed { i, m ->
            val r = matcher.match(m.sender, m.body)
            if (r.kind != MatchKind.NONE) autoMatched[i] = r.template!!.id
            else toMine += TemplateMiner.Input(i.toLong(), m.sender, m.body)
        }
        val clusters = TemplateMiner().mine(toMine)
        PreparedImport(fresh, autoMatched, clusters, scanned.size, scanned.size - fresh.size)
    }

    suspend fun commit(
        prepared: PreparedImport,
        choices: Map<Int, CategoryChoice>,
    ): ImportResult = withContext(Dispatchers.IO) {
        db.withTransaction {
            val categoryDao = db.categoryDao()
            val templateDao = db.templateDao()

            // 1) 새 카테고리 (같은 이름은 하나로)
            var categoriesCreated = 0
            val newCategoryIds = HashMap<String, Long>()
            choices.values.filterIsInstance<CategoryChoice.New>().distinctBy { it.name.trim() }.forEach { n ->
                val name = n.name.trim()
                val id = categoryDao.findByName(name)?.id ?: run {
                    categoriesCreated++
                    categoryDao.insert(
                        CategoryEntity(name = name, color = CategoryPalette.next(categoryDao.all().size), defaultLevel = n.level),
                    ).also { monitor.onCategoryCreated(it, name) }
                }
                newCategoryIds[name] = id
            }
            fun categoryOf(clusterIndex: Int): Long = when (val c = choices[clusterIndex]) {
                is CategoryChoice.Existing -> c.categoryId
                is CategoryChoice.New -> newCategoryIds.getValue(c.name.trim())
                null -> CategoryEntity.UNCLASSIFIED_ID
            }

            // 2) 묶음 -> 템플릿
            val templateOfMessage = HashMap<Int, Long>(prepared.autoMatched)
            var templatesCreated = 0
            prepared.clusters.forEachIndexed { ci, cluster ->
                val members = cluster.memberKeys.map { it.toInt() }
                val times = members.map { prepared.messages[it].receivedAt }
                val entity = TemplateEntity(
                    sender = cluster.sender,
                    pattern = cluster.pattern,
                    categoryId = categoryOf(ci),
                    hitCount = members.size.toLong(),
                    firstSeen = times.min(),
                    lastSeen = times.max(),
                )
                val id = templateDao.insert(entity).takeIf { it > 0 }?.also { templatesCreated++ }
                    ?: templateDao.find(cluster.sender, cluster.pattern)!!.also {
                        templateDao.hit(it.id, entity.lastSeen, members.size, entity.firstSeen)
                    }.id
                members.forEach { templateOfMessage[it] = id }
            }
            // 기존 템플릿에 맞은 문자의 적중 횟수
            prepared.autoMatched.entries.groupBy({ it.value }, { it.key }).forEach { (tid, idx) ->
                val times = idx.map { prepared.messages[it].receivedAt }
                templateDao.hit(tid, times.max(), idx.size, times.min())
            }

            // 3) 메시지 분류·저장
            val templates = templateDao.allEnabled().associateBy { it.id }
            val categories = categoryDao.all().associateBy { it.id }
            val defsByTemplate = HashMap<Long, List<kr.opsalert.classifier.VarDef>>()
            val byLevel = HashMap<Level, Int>()
            val snap = tagService.snapshot()
            val tagIdsByKey = HashMap<String, Set<Long>>()
            val entities = prepared.messages.mapIndexedNotNull { i, m ->
                val t = templates[templateOfMessage[i] ?: return@mapIndexedNotNull null] ?: return@mapIndexedNotNull null
                val category = categories[t.categoryId] ?: categories.getValue(CategoryEntity.UNCLASSIFIED_ID)
                val tags = snap.tagsFor(m.body, t.id)
                val d = LevelPolicy.base(category, t.levelOverride)
                val defs = defsByTemplate[t.id] ?: variables.defsFor(t, category.name, m.body).also { defsByTemplate[t.id] = it }
                val (vars, targetKey) = variables.values(t, defs, m.body)
                byLevel[d.level] = (byLevel[d.level] ?: 0) + 1
                val key = DedupKey.of(m.sender, m.sentAt, m.body)
                tagIdsByKey[key] = tags.map { it.id }.toSet()
                MessageEntity(
                    dedupKey = key,
                    providerId = m.providerId,
                    source = kr.opsalert.data.db.MessageSource.IMPORT,
                    sender = m.sender,
                    body = m.body,
                    sentAt = m.sentAt,
                    receivedAt = m.receivedAt,
                    templateId = t.id,
                    categoryId = category.id,
                    level = d.level,
                    classifiedBy = d.by,
                    vars = vars,
                    targetKey = targetKey,
                    decisionNote = "가져온 지난 문자: 기본 등급만 표시, 알림 판정 안 함",
                )
            }
            var stored = 0
            entities.chunked(500).forEach { chunk ->
                val ids = db.messageDao().insertAll(chunk)
                ids.forEachIndexed { j, id ->
                    if (id > 0) {
                        stored++
                        tagService.saveMessageTags(id, tagIdsByKey[chunk[j].dedupKey].orEmpty())
                    }
                }
            }
            ImportResult(stored, templatesCreated, categoriesCreated, byLevel)
        }.also { baselines.recompute() }
    }
}

object CategoryPalette {
    private val colors = longArrayOf(
        0xFF1E88E5, 0xFF43A047, 0xFFF4511E, 0xFF8E24AA, 0xFF00897B,
        0xFFFDD835, 0xFF6D4C41, 0xFF3949AB, 0xFFD81B60, 0xFF7CB342,
    )

    fun next(n: Int): Long = colors[(n - 1).mod(colors.size)]
}
