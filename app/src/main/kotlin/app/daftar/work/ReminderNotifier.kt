package app.daftar.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.daftar.MainActivity
import app.daftar.R
import app.daftar.data.schedule.ReminderPoster
import app.daftar.domain.reminder.DueReminder
import app.daftar.domain.reminder.ReminderPlanner
import app.daftar.ui.formatMoney

/**
 * Notifications for reminders (07 §5.5). Every notification has a public version without amounts
 * or names for the lock screen (06 §12). Tapping opens the app through the lock gate; nothing
 * financial happens from a notification. Without permission nothing is posted; the in-app badge
 * and the settings card take over (TC-NTF-06).
 */
class ReminderNotifier(private val context: Context, private val hideAmounts: () -> Boolean) : ReminderPoster {

    private val manager = NotificationManagerCompat.from(context)

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val system = context.getSystemService(NotificationManager::class.java) ?: return
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_DUE, context.getString(R.string.channel_due_reminders), NotificationManager.IMPORTANCE_DEFAULT),
        )
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_ASSUMED, context.getString(R.string.channel_assumed_payments), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    /** POST_NOTIFICATIONS on API 33+, and the user has not switched notifications off. */
    fun canPost(): Boolean {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return granted && manager.areNotificationsEnabled()
    }

    override fun post(reminder: DueReminder) {
        if (!canPost()) return
        val title = context.getString(R.string.reminder_title, reminder.target.title)
        val whenText = whenText(reminder.key.offsetDays)
        val text = if (hideAmounts()) whenText else context.getString(R.string.reminder_text_amount, whenText, formatMoney(reminder.target.amount))
        notify(ReminderPlanner.notificationId(reminder.key), title, text)
    }

    override fun postSummary(reminders: List<DueReminder>) {
        if (!canPost() || reminders.isEmpty()) return
        val text = context.resources.getQuantityString(R.plurals.reminder_summary, reminders.size, reminders.size)
        notify(ReminderPlanner.SUMMARY_NOTIFICATION_ID, context.getString(R.string.reminder_summary_title), text)
    }

    override fun cancel(notificationId: Int) = manager.cancel(notificationId)

    private fun whenText(offset: Int): String =
        if (offset == 1) context.getString(R.string.reminder_due_tomorrow) else context.getString(R.string.reminder_due_in_days, offset)

    @Suppress("MissingPermission") // checked in canPost()
    private fun notify(id: Int, title: String, text: String) {
        ensureChannels()
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val public = NotificationCompat.Builder(context, CHANNEL_DUE)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(context.getString(R.string.reminder_public_title))
            .build()
        val notification = NotificationCompat.Builder(context, CHANNEL_DUE)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .build()
        runCatching { manager.notify(id, notification) } // permission revoked between the check and here
    }

    companion object {
        const val CHANNEL_DUE = "due_reminders"
        const val CHANNEL_ASSUMED = "assumed_payments"
    }
}
