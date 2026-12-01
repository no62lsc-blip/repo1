package kr.opsalert.data.repo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kr.opsalert.classifier.SenderNormalizer
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** 일반 설정값 (DataStore). 등급별 알람 설정은 Room의 level_config에 있다. */
@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private object Keys {
        val SENDERS = stringSetPreferencesKey("monitored_senders")
        /** 마지막으로 처리한 MMS _id. -1이면 아직 기준점을 잡지 않음 */
        val LAST_MMS_ID = longPreferencesKey("last_mms_id")
        val SIMILARITY = floatPreferencesKey("similarity_threshold")
    }

    /** 유사 일치 임계치 (기본 0.8) */
    val similarityThreshold: Flow<Float> =
        context.dataStore.data.map { it[Keys.SIMILARITY] ?: DEFAULT_SIMILARITY }

    suspend fun currentSimilarityThreshold(): Double = similarityThreshold.first().toDouble()

    suspend fun setSimilarityThreshold(value: Float) {
        context.dataStore.edit { it[Keys.SIMILARITY] = value.coerceIn(0.5f, 1.0f) }
    }

    val senders: Flow<Set<String>> = context.dataStore.data.map { it[Keys.SENDERS] ?: emptySet() }

    suspend fun currentSenders(): Set<String> = senders.first()

    suspend fun addSender(raw: String) {
        val n = SenderNormalizer.normalize(raw)
        if (n.isEmpty()) return
        context.dataStore.edit { it[Keys.SENDERS] = (it[Keys.SENDERS] ?: emptySet()) + n }
    }

    suspend fun removeSender(sender: String) {
        context.dataStore.edit { it[Keys.SENDERS] = (it[Keys.SENDERS] ?: emptySet()) - sender }
    }

    suspend fun lastMmsId(): Long = context.dataStore.data.first()[Keys.LAST_MMS_ID] ?: -1L

    suspend fun setLastMmsId(id: Long) {
        context.dataStore.edit { it[Keys.LAST_MMS_ID] = id }
    }

    companion object {
        const val DEFAULT_SIMILARITY = 0.8f
    }
}
