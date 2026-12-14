package com.example.expenses.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import java.time.Instant

/**
 * Receives each new SMS. A long message arrives as several parts from the same sender, so the
 * parts are joined before parsing.
 */
class IncomingSmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        val pending = goAsync()

        parts.groupBy { it.originatingAddress.orEmpty() }.forEach { (sender, group) ->
            val body = group.joinToString("") { it.messageBody.orEmpty() }
            val receivedAt = Instant.ofEpochMilli(group.first().timestampMillis)
            // Hand off to your own storage layer; keep onReceive short.
            TransactionIntake.get(context).accept(sender, body, receivedAt)
        }
        pending.finish()
    }
}
