package kr.opsalert.sms

import android.content.ContentResolver
import android.provider.Telephony
import kr.opsalert.classifier.SenderNormalizer

/** 발신번호 등록을 돕기 위해, 문자함에서 많이 받은 번호를 센다. 본문은 읽지 않는다. */
class SmsInboxStats(private val resolver: ContentResolver) {
    data class SenderCount(val sender: String, val count: Int)

    fun topSenders(limit: Int = 10, sinceMillis: Long): List<SenderCount> {
        val counts = HashMap<String, Int>()
        resolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS),
            "${Telephony.Sms.DATE} >= ?",
            arrayOf(sinceMillis.toString()),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val n = SenderNormalizer.normalize(c.getString(0) ?: continue)
                if (n.isNotEmpty()) counts[n] = (counts[n] ?: 0) + 1
            }
        }
        return counts.entries.sortedByDescending { it.value }.take(limit)
            .map { SenderCount(it.key, it.value) }
    }
}
