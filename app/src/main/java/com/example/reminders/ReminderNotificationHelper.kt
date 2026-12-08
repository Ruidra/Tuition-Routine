package com.example.reminders

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

object ReminderNotificationHelper {
    const val CHANNEL_ID = "tuition_reminders"
    private val VIBRATION_PATTERN = longArrayOf(0, 300, 150, 300, 150, 300)

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing != null) return

            val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val audioAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            val channel = NotificationChannel(
                CHANNEL_ID,
                "Class & Exam Reminders",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts before scheduled classes and examinations"
                enableVibration(true)
                vibrationPattern = VIBRATION_PATTERN
                enableLights(true)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
                setSound(soundUri, audioAttrs)
            }
            manager.createNotificationChannel(channel)
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }

    fun notificationIdFor(key: String): Int {
        val hash = key.hashCode()
        return if (hash == Int.MIN_VALUE) 1 else abs(hash)
    }

    fun showReminderNotification(
        context: Context,
        alarmKey: String,
        title: String,
        subtitle: String,
        startMillis: Long,
        endMillis: Long,
        isTest: Boolean = false
    ) {
        ensureChannel(context)
        if (!hasNotificationPermission(context)) return

        val notifId = notificationIdFor(alarmKey)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val now = System.currentTimeMillis()
        val displayTitle = when {
            isTest -> title
            startMillis > now -> "$title starts in ${formatSpan(startMillis - now)}"
            else -> "$title is starting now"
        }

        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(displayTitle)
            .setContentText(subtitle.ifBlank { "Tuition Routine reminder" })
            .setStyle(NotificationCompat.BigTextStyle().bigText(subtitle.ifBlank { displayTitle }))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setContentIntent(contentPendingIntent)
            .setDefaults(NotificationCompat.DEFAULT_LIGHTS)
            .setVibrate(VIBRATION_PATTERN)
            .setSound(soundUri)

        if (!isTest) {
            val dismissIntent = Intent(context, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_DISMISS
                putExtra(NotificationActionReceiver.EXTRA_ALARM_KEY, alarmKey)
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notifId)
            }
            val dismissPending = PendingIntent.getBroadcast(
                context,
                notificationIdFor("dismiss|$alarmKey"),
                dismissIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val snoozeIntent = Intent(context, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_SNOOZE
                putExtra(NotificationActionReceiver.EXTRA_ALARM_KEY, alarmKey)
                putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notifId)
                putExtra(NotificationActionReceiver.EXTRA_TITLE, title)
                putExtra(NotificationActionReceiver.EXTRA_SUBTITLE, subtitle)
                putExtra(NotificationActionReceiver.EXTRA_START_MILLIS, startMillis)
                putExtra(NotificationActionReceiver.EXTRA_END_MILLIS, endMillis)
            }
            val snoozePending = PendingIntent.getBroadcast(
                context,
                notificationIdFor("snooze|$alarmKey"),
                snoozeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            builder.addAction(0, "Got it", dismissPending)
            builder.addAction(0, "Remind in 5 min", snoozePending)
        }

        try {
            NotificationManagerCompat.from(context).notify(notifId, builder.build())
        } catch (_: SecurityException) {
            // Permission may have been revoked between check and notify
        }
    }

    fun cancelNotification(context: Context, alarmKey: String) {
        NotificationManagerCompat.from(context).cancel(notificationIdFor(alarmKey))
    }

    private fun formatSpan(ms: Long): String {
        val m = max(1, (ms / 60_000.0).roundToInt())
        if (m < 60) return "$m min"
        val h = m / 60
        val mm = m % 60
        if (h < 24) return if (mm > 0) "${h}h ${mm}m" else "${h}h"
        val d = h / 24
        return if (h % 24 > 0) "${d}d ${h % 24}h" else "${d}d"
    }
}
