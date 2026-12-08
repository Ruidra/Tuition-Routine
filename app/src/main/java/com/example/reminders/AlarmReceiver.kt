package com.example.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val alarmKey = intent.getStringExtra(ReminderScheduler.EXTRA_ALARM_KEY) ?: return
        val title = intent.getStringExtra(ReminderScheduler.EXTRA_TITLE) ?: "Reminder"
        val subtitle = intent.getStringExtra(ReminderScheduler.EXTRA_SUBTITLE) ?: ""
        val startMillis = intent.getLongExtra(ReminderScheduler.EXTRA_START_MILLIS, System.currentTimeMillis())
        val endMillis = intent.getLongExtra(ReminderScheduler.EXTRA_END_MILLIS, startMillis + 3_600_000L)
        val isSnooze = intent.getBooleanExtra(ReminderScheduler.EXTRA_IS_SNOOZE, false)

        if (!ReminderDataStore.isAlarmOn(context)) return

        if (isSnooze) {
            ReminderDataStore.removeSnoozed(context, alarmKey)
        } else {
            if (ReminderDataStore.isFired(context, alarmKey)) return
            ReminderDataStore.markFired(context, alarmKey)
        }

        if (System.currentTimeMillis() < endMillis) {
            ReminderNotificationHelper.showReminderNotification(
                context = context,
                alarmKey = alarmKey,
                title = title,
                subtitle = subtitle,
                startMillis = startMillis,
                endMillis = endMillis
            )
        }

        ReminderScheduler.rescheduleAll(context)
    }
}
