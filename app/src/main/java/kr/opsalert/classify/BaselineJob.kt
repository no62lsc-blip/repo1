package kr.opsalert.classify

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 하루 한 번 평소값을 다시 계산한다 (충전 중·대기 상태일 때 시스템이 실행). */
@AndroidEntryPoint
class BaselineJob : JobService() {
    @Inject lateinit var baselines: BaselineService

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            try {
                val n = baselines.recompute()
                Log.i(TAG, "baselines recomputed: $n")
            } catch (e: Exception) {
                Log.e(TAG, "baseline recompute failed", e)
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    companion object {
        private const val TAG = "BaselineJob"
        private const val JOB_ID = 1002

        fun schedule(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, BaselineJob::class.java))
                .setPeriodic(24 * 60 * 60 * 1000L, 6 * 60 * 60 * 1000L)
                .setPersisted(false)
                .build()
            js.schedule(job)
        }
    }
}
