package com.example.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat

class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val alarmKey = intent.getStringExtra(EXTRA_ALARM_KEY) ?: return
        val notifId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, ReminderNotificationHelper.notificationIdFor(alarmKey))

        NotificationManagerCompat.from(context).cancel(notifId)

        when (intent.action) {
            ACTION_DISMISS -> {
                ReminderDataStore.markDismissed(context, alarmKey)
                ReminderScheduler.rescheduleAll(context)
            }
            ACTION_SNOOZE -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "Reminder"
                val subtitle = intent.getStringExtra(EXTRA_SUBTITLE) ?: ""
                val startMillis = intent.getLongExtra(EXTRA_START_MILLIS, System.currentTimeMillis())
                val endMillis = intent.getLongExtra(EXTRA_END_MILLIS, startMillis + 3_600_000L)
                ReminderScheduler.scheduleSnooze(
                    context = context,
                    alarmKey = alarmKey,
                    title = title,
                    subtitle = subtitle,
                    startMillis = startMillis,
                    endMillis = endMillis
                )
            }
        }
    }

    companion object {
        const val ACTION_DISMISS = "com.example.ACTION_DISMISS_REMINDER"
        const val ACTION_SNOOZE = "com.example.ACTION_SNOOZE_REMINDER"
        const val EXTRA_ALARM_KEY = "extra_alarm_key"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_SUBTITLE = "extra_subtitle"
        const val EXTRA_START_MILLIS = "extra_start_millis"
        const val EXTRA_END_MILLIS = "extra_end_millis"
    }
}
