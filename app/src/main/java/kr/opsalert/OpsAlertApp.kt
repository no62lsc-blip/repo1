package kr.opsalert

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kr.opsalert.sms.MmsSync
import kr.opsalert.sms.MmsWatchJob
import javax.inject.Inject

@HiltAndroidApp
class OpsAlertApp : Application() {

    @Inject lateinit var mmsSync: MmsSync

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        MmsWatchJob.schedule(this)
        kr.opsalert.classify.BaselineJob.schedule(this)
        // 앱이 꺼져 있던 사이 놓친 MMS가 있으면 따라잡는다.
        appScope.launch { runCatching { mmsSync.run() } }
    }
}
