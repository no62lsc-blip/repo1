package kr.opsalert.sms

import android.content.ContentResolver
import android.net.Uri
import android.provider.Telephony
import kr.opsalert.data.db.MessageSource

/** content://mms 에서 받은 MMS(장문 포함)를 읽는다. READ_SMS 권한 필요. */
class MmsReader(private val resolver: ContentResolver) {

    /** 받은편지함 MMS 중 가장 큰 _id. 없으면 0. */
    fun maxInboxId(): Long =
        resolver.query(
            Telephony.Mms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Mms._ID),
            null, null,
            "${Telephony.Mms._ID} DESC LIMIT 1",
        )?.use { c -> if (c.moveToFirst()) c.getLong(0) else 0L } ?: 0L

    /** 읽은 MMS와, 건너뛴 것을 포함해 살펴본 가장 큰 _id. */
    data class Batch(val messages: List<IncomingMessage>, val maxScannedId: Long)

    /** afterId 보다 큰 받은편지함 MMS를 오래된 순으로 읽는다. */
    fun readInboxAfter(afterId: Long): Batch =
        readInbox("${Telephony.Mms._ID} > ?", arrayOf(afterId.toString()), afterId)

    /** sinceMillis 이후에 받은 받은편지함 MMS (가져오기용) */
    fun readInboxSince(sinceMillis: Long): List<IncomingMessage> =
        readInbox("${Telephony.Mms.DATE} >= ?", arrayOf((sinceMillis / 1000).toString()), 0L).messages

    private fun readInbox(selection: String, args: Array<String>, floorId: Long): Batch {
        val result = mutableListOf<IncomingMessage>()
        var maxId = floorId
        resolver.query(
            Telephony.Mms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Mms._ID, Telephony.Mms.DATE, Telephony.Mms.DATE_SENT),
            selection,
            args,
            "${Telephony.Mms._ID} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                maxId = maxOf(maxId, id)
                // MMS의 date/date_sent는 초 단위
                val date = c.getLong(1) * 1000
                val dateSent = c.getLong(2).takeIf { it > 0 }?.times(1000) ?: date
                val sender = readSender(id) ?: continue
                val body = readText(id)
                if (body.isBlank()) continue
                result += IncomingMessage(
                    sender = sender,
                    body = body,
                    sentAt = dateSent,
                    receivedAt = date,
                    source = MessageSource.MMS,
                    providerId = id,
                )
            }
        }
        return Batch(result, maxId)
    }

    private fun readSender(mmsId: Long): String? =
        resolver.query(
            Uri.parse("content://mms/$mmsId/addr"),
            arrayOf(Telephony.Mms.Addr.ADDRESS),
            "${Telephony.Mms.Addr.TYPE} = ?",
            arrayOf(PDU_FROM.toString()),
            null,
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }

    private fun readText(mmsId: Long): String {
        val sb = StringBuilder()
        resolver.query(
            Uri.parse("content://mms/part"),
            arrayOf(Telephony.Mms.Part._ID, Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part.TEXT),
            "${Telephony.Mms.Part.MSG_ID} = ?",
            arrayOf(mmsId.toString()),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) != "text/plain") continue
                val text = c.getString(2)
                    ?: readPartData(c.getLong(0))
                if (!text.isNullOrEmpty()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(text)
                }
            }
        }
        return sb.toString()
    }

    private fun readPartData(partId: Long): String? = runCatching {
        resolver.openInputStream(Uri.parse("content://mms/part/$partId"))
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
    }.getOrNull()

    private companion object {
        /** PduHeaders.FROM */
        const val PDU_FROM = 137
    }
}
