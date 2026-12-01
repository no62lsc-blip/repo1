package kr.opsalert.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kr.opsalert.data.db.MessageSource
import javax.inject.Inject

/**
 * SMS_RECEIVED 수신. 여러 조각으로 나뉜 문자는 발신번호별로 합쳐 한 건으로 처리한다.
 * 장문(LMS)은 통신사가 MMS로 보내므로 여기로 오지 않는다 -> [MmsWatchJob].
 */
@AndroidEntryPoint
class SmsReceiver : BroadcastReceiver() {

    @Inject lateinit var pipeline: IngestPipeline

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (parts.isEmpty()) return

        val now = System.currentTimeMillis()
        val messages = parts
            .filter { it.originatingAddress != null }
            .groupBy { it.originatingAddress!! }
            .map { (sender, pieces) ->
                IncomingMessage(
                    sender = sender,
                    body = pieces.joinToString("") { it.messageBody.orEmpty() },
                    sentAt = pieces.first().timestampMillis,
                    receivedAt = now,
                    source = MessageSource.SMS,
                )
            }

        val pending = goAsync()
        scope.launch {
            try {
                messages.forEach { pipeline.ingest(it) }
            } catch (e: Exception) {
                Log.e(TAG, "ingest failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "SmsReceiver"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
