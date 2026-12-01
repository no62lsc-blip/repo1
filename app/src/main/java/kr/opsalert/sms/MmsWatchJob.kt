package kr.opsalert.sms

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 장문(LMS) 감지. 기본 문자 앱이 아니면 MMS 브로드캐스트를 받을 수 없으므로
 * content://mms 변경을 JobScheduler 콘텐츠 트리거로 감시한다.
 * 앱 프로세스가 죽어 있어도 시스템이 깨워 준다. 실행될 때마다 다음 감시를 다시 예약한다.
 */
@AndroidEntryPoint
class MmsWatchJob : JobService() {

    @Inject lateinit var sync: MmsSync

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        // 처리 중에 들어오는 변경도 놓치지 않도록 먼저 다시 예약한다.
        schedule(this)
        work = scope.launch {
            try {
                sync.run()
            } catch (e: Exception) {
                Log.e(TAG, "mms sync failed", e)
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return false
    }

    companion object {
        private const val TAG = "MmsWatchJob"
        private const val JOB_ID = 1001

        fun schedule(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, MmsWatchJob::class.java))
                .addTriggerContentUri(
                    JobInfo.TriggerContentUri(
                        Uri.parse("content://mms"),
                        JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS,
                    ),
                )
                .addTriggerContentUri(
                    JobInfo.TriggerContentUri(
                        Uri.parse("content://mms-sms"),
                        JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS,
                    ),
                )
                .setTriggerContentUpdateDelay(500)
                .setTriggerContentMaxDelay(3_000)
                .build()
            js.schedule(job)
        }
    }
}
