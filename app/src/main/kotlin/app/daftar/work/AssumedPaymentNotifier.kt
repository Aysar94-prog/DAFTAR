package app.daftar.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.daftar.MainActivity
import app.daftar.R
import app.daftar.data.db.CheckEntity
import app.daftar.data.schedule.AssumedPaymentPoster
import app.daftar.navigation.PendingDestination

/** Both actions are navigation only. No financial extras, receiver, or background payment action. */
class AssumedPaymentNotifier(private val context: Context, private val permissions: ReminderNotifier) : AssumedPaymentPoster {
    fun ensureChannels() = permissions.ensureChannels()
    override fun cancel(checkId: String, revision: Int) = NotificationManagerCompat.from(context).cancel(tag(checkId, revision), 0)
    @Suppress("MissingPermission")
    override fun post(check: CheckEntity) {
        if (!permissions.canPost()) return
        ensureChannels()
        fun open(action: String): PendingIntent = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java).setData(Uri.parse("daftar://check/${check.id}/$action"))
                .putExtra(PendingDestination.EXTRA_DESTINATION, PendingDestination.CHECK_DETAIL.intentValue)
                .putExtra(PendingDestination.EXTRA_CHECK_ID, check.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val public = NotificationCompat.Builder(context, ReminderNotifier.CHANNEL_ASSUMED)
            .setSmallIcon(android.R.drawable.ic_popup_reminder).setContentTitle(context.getString(R.string.reminder_public_title)).build()
        val notice = NotificationCompat.Builder(context, ReminderNotifier.CHANNEL_ASSUMED)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(context.getString(R.string.check_assumed_notice_title))
            .setContentText(context.getString(R.string.check_assumed_notice_body, check.checkNumber.orEmpty()))
            .setContentIntent(open("open")).setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
            .addAction(0, context.getString(R.string.check_confirm_payment), open("confirm"))
            .addAction(0, context.getString(R.string.check_not_paid), open("not-paid"))
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(tag(check.id, check.dueRevision), 0, notice) }
    }
    companion object { fun tag(id: String, revision: Int) = "check-assumed:$id:$revision" }
}
