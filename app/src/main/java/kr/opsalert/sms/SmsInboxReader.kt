package kr.opsalert.sms

import android.content.ContentResolver
import android.provider.Telephony
import kr.opsalert.classifier.SenderNormalizer
import kr.opsalert.data.db.MessageSource

/** 기존 문자 가져오기: content://sms/inbox 에서 지정한 발신번호의 문자만 읽는다. */
class SmsInboxReader(private val resolver: ContentResolver) {

    fun read(senders: Set<String>, sinceMillis: Long): List<IncomingMessage> {
        val result = mutableListOf<IncomingMessage>()
        resolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
            ),
            "${Telephony.Sms.DATE} >= ?",
            arrayOf(sinceMillis.toString()),
            "${Telephony.Sms.DATE} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                val address = c.getString(1) ?: continue
                // 발신번호를 먼저 확인하고, 관제 번호가 아니면 본문은 읽지 않는다
                if (SenderNormalizer.normalize(address) !in senders) continue
                val body = c.getString(2) ?: continue
                val date = c.getLong(3)
                val dateSent = c.getLong(4).takeIf { it > 0 } ?: date
                result += IncomingMessage(
                    sender = address,
                    body = body,
                    sentAt = dateSent,
                    receivedAt = date,
                    source = MessageSource.SMS,
                    providerId = c.getLong(0),
                )
            }
        }
        return result
    }
}
