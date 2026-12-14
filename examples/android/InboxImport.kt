package com.example.expenses.sms

import android.content.Context
import android.provider.Telephony
import java.time.Instant

/**
 * One-off import of messages already on the phone, for example the last 90 days when the app is
 * first installed. Needs READ_SMS. Run it off the main thread.
 */
object InboxImport {

    fun importSince(context: Context, since: Instant) {
        val intake = TransactionIntake.get(context)
        context.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            "${Telephony.Sms.DATE} >= ?",
            arrayOf(since.toEpochMilli().toString()),
            "${Telephony.Sms.DATE} ASC", // oldest first, so balance checks follow the real order
        )?.use { c ->
            while (c.moveToNext()) {
                intake.accept(
                    sender = c.getString(0).orEmpty(),
                    body = c.getString(1).orEmpty(),
                    receivedAt = Instant.ofEpochMilli(c.getLong(2)),
                )
            }
        }
    }
}
