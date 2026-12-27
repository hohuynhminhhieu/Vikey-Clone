package app.vikey.ime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

/** Listens for incoming SMS when the user has opted into OTP AutoFill. Never reads inbox or logs codes. */
class SmsOtpReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (!Settings.bool(context, Settings.OTP_FROM_SMS)) return
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        val body = msgs.joinToString("") { it.messageBody.orEmpty() }
        OtpParser.extract(body)?.let { OtpStore.put(it) }
    }
}
