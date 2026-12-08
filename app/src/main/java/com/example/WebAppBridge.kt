package com.example

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.JavascriptInterface
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.reminders.ReminderDataStore
import com.example.reminders.ReminderNotificationHelper
import com.example.reminders.ReminderScheduler

class WebAppBridge(
    private val activity: Activity,
    private val onThemeChange: (Boolean) -> Unit,
    private val onSaveFileRequested: (String, String, String) -> Unit,
    private val onRequestNotificationPerm: () -> Unit
) {
    private val appContext: Context = activity.applicationContext

    @JavascriptInterface
    fun syncReminders(json: String) {
        ReminderDataStore.saveFromWeb(appContext, json)
        ReminderScheduler.rescheduleAll(appContext)
    }

    @JavascriptInterface
    fun getNativeSyncState(): String {
        return ReminderDataStore.getNativeSyncStateJson(appContext)
    }

    @JavascriptInterface
    fun onThemeChanged(isDark: Boolean) {
        activity.runOnUiThread {
            onThemeChange(isDark)
        }
    }

    @JavascriptInterface
    fun saveFile(fileName: String, mimeType: String, content: String) {
        val safeName = fileName.substringAfterLast('/').substringAfterLast('\\')
            .ifBlank { "tuition-routine-export" }
        activity.runOnUiThread {
            onSaveFileRequested(safeName, mimeType, content)
        }
    }

    @JavascriptInterface
    fun getNotificationStatus(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) return "granted"
            val prefs = appContext.getSharedPreferences("tuition_routine_perms", Context.MODE_PRIVATE)
            val askedBefore = prefs.getBoolean("asked_notifications", false)
            val shouldShow = ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.POST_NOTIFICATIONS
            )
            return if (askedBefore && !shouldShow) "denied" else "prompt"
        }
        return if (NotificationManagerCompat.from(appContext).areNotificationsEnabled()) {
            "granted"
        } else {
            "denied"
        }
    }

    @JavascriptInterface
    fun requestNotificationPermission() {
        activity.runOnUiThread {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                getNotificationStatus() == "prompt"
            ) {
                onRequestNotificationPerm()
            } else {
                openAppNotificationSettings()
            }
        }
    }

    @JavascriptInterface
    fun needsExactAlarmCheck(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    }

    @JavascriptInterface
    fun canScheduleExactAlarms(): Boolean {
        return ReminderScheduler.canScheduleExactAlarms(appContext)
    }

    @JavascriptInterface
    fun openExactAlarmSettings() {
        activity.runOnUiThread {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                    data = Uri.parse("package:${appContext.packageName}")
                }
                runCatching { activity.startActivity(intent) }
            }
        }
    }

    @JavascriptInterface
    fun testAlarm() {
        val now = System.currentTimeMillis()
        ReminderNotificationHelper.showReminderNotification(
            context = appContext,
            alarmKey = "test_alarm",
            title = "Tuition Routine Reminder Test",
            subtitle = "Notifications, sound, and vibration are working.",
            startMillis = now,
            endMillis = now + 60_000L,
            isTest = true
        )
    }

    @JavascriptInterface
    fun showInAppNotification(
        alarmKey: String,
        title: String,
        subtitle: String,
        startMillis: Double,
        endMillis: Double
    ) {
        if (ReminderDataStore.isFired(appContext, alarmKey)) {
            return
        }
        val st = startMillis.toLong()
        val en = endMillis.toLong()
        ReminderDataStore.markFired(appContext, alarmKey)
        ReminderNotificationHelper.showReminderNotification(
            context = appContext,
            alarmKey = alarmKey,
            title = title,
            subtitle = subtitle,
            startMillis = st,
            endMillis = en
        )
    }

    @JavascriptInterface
    fun dismissNotification(alarmKey: String) {
        ReminderNotificationHelper.cancelNotification(appContext, alarmKey)
        ReminderDataStore.markDismissed(appContext, alarmKey)
    }

    private fun openAppNotificationSettings() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${appContext.packageName}")
            }
        }
        runCatching { activity.startActivity(intent) }
    }
}
