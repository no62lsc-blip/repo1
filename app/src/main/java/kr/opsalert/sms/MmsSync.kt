package kr.opsalert.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kr.opsalert.data.repo.SettingsRepository
import javax.inject.Inject
import javax.inject.Singleton

/** 마지막으로 처리한 MMS 이후의 새 MMS를 읽어 파이프라인에 넣는다. */
@Singleton
class MmsSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val pipeline: IngestPipeline,
) {
    private val mutex = Mutex()

    suspend fun run() = mutex.withLock {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) return@withLock

        val reader = MmsReader(context.contentResolver)
        val last = settings.lastMmsId()
        if (last < 0) {
            // 최초 실행: 지금까지 받은 MMS는 건너뛰고 기준점만 잡는다 (과거 문자는 가져오기 기능이 담당).
            settings.setLastMmsId(reader.maxInboxId())
            return@withLock
        }
        val batch = reader.readInboxAfter(last)
        batch.messages.forEach { pipeline.ingest(it) }
        if (batch.maxScannedId > last) settings.setLastMmsId(batch.maxScannedId)
    }
}
