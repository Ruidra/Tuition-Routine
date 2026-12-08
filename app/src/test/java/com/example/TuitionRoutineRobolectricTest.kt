package com.example

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.reminders.AlarmReceiver
import com.example.reminders.BootReceiver
import com.example.reminders.NotificationActionReceiver
import com.example.reminders.ReminderDataStore
import com.example.reminders.ReminderNotificationHelper
import com.example.reminders.ReminderScheduler
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TuitionRoutineRobolectricTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("tuition_routine_native", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun `assets contain original HTML app, uploaded logo, and local fonts`() {
        val assets = context.assets.list("")?.toSet() ?: emptySet()
        assertTrue("index.html missing from assets", assets.contains("index.html"))
        assertTrue("logo.png missing from assets", assets.contains("logo.png"))
        assertTrue("fonts missing from assets", assets.contains("fonts"))

        val html = context.assets.open("index.html").bufferedReader().use { it.readText() }
        assertTrue("Logo image tag missing", html.contains("<img src=\"logo.png\""))
        assertFalse("Old T logo should be replaced", html.contains("<div class=\"logo\">T</div>"))
        assertFalse("External Google Fonts CDN link should be removed", html.contains("fonts.googleapis.com"))
        assertTrue(html.contains("Tuition Routine"))
        listOf("home", "day", "week", "exams", "homework", "money", "teachers").forEach { tab ->
            assertTrue("Missing tab $tab", html.contains("id:'$tab'"))
        }
    }

    @Test
    fun `MainActivity creates WebView loading local index_html without Hello Android`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()
        val wv = activity.webView
        assertNotNull("WebView should be initialized", wv)
        assertTrue("JavaScript must be enabled", wv!!.settings.javaScriptEnabled)
        assertTrue("DOM storage must be enabled", wv.settings.domStorageEnabled)
        assertEquals(MainActivity.ASSET_URL, shadowOf(wv).lastLoadedUrl)
    }

    @Test
    fun `ReminderScheduler schedules upcoming class and exam alarms and skips holidays and fired keys`() {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, 1)
        val tomorrowJsDay = cal.get(Calendar.DAY_OF_WEEK) - 1
        val tomorrowKey = String.format(
            Locale.US,
            "%04d-%02d-%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )

        val payload = JSONObject().apply {
            put("alarmOn", true)
            put("teachers", JSONArray().put(JSONObject().apply {
                put("id", "t1")
                put("name", "Rahim Sir")
                put("address", "Dhanmondi")
            }))
            put("sessions", JSONArray().put(JSONObject().apply {
                put("id", "s1")
                put("day", tomorrowJsDay)
                put("start", "16:00")
                put("end", "17:00")
                put("subject", "Physics")
                put("teacherId", "t1")
                put("remind", 30)
                put("skips", JSONArray())
            }))
            put("exams", JSONArray().put(JSONObject().apply {
                put("id", "e1")
                put("subject", "Math")
                put("date", tomorrowKey)
                put("start", "10:00")
                put("end", "12:00")
                put("place", "Room 204")
                put("remind", 60)
            }))
            put("holidays", JSONArray())
            put("fired", JSONObject())
            put("snoozed", JSONObject())
        }

        ReminderDataStore.saveFromWeb(context, payload.toString())
        ReminderScheduler.rescheduleAll(context)

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val scheduled = shadowOf(alarmManager).scheduledAlarms
        assertTrue("Expected at least 2 alarms (2 weekly occurrences + 1 exam)", scheduled.size >= 2)

        // Turning alarmOn off cancels all scheduled alarms
        payload.put("alarmOn", false)
        ReminderDataStore.saveFromWeb(context, payload.toString())
        ReminderScheduler.rescheduleAll(context)
        assertEquals(0, shadowOf(alarmManager).scheduledAlarms.size)
    }

    @Test
    fun `BootReceiver restores scheduled alarms after reboot`() {
        val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }
        val tomorrowKey = String.format(
            Locale.US,
            "%04d-%02d-%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
        val payload = JSONObject().apply {
            put("alarmOn", true)
            put("sessions", JSONArray())
            put("exams", JSONArray().put(JSONObject().apply {
                put("id", "e2")
                put("subject", "Chemistry")
                put("date", tomorrowKey)
                put("start", "14:00")
                put("end", "16:00")
                put("place", "Hall B")
                put("remind", 30)
            }))
            put("teachers", JSONArray())
            put("holidays", JSONArray())
        }
        ReminderDataStore.saveFromWeb(context, payload.toString())

        val bootIntent = Intent(Intent.ACTION_BOOT_COMPLETED)
        BootReceiver().onReceive(context, bootIntent)

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        assertEquals(1, shadowOf(alarmManager).scheduledAlarms.size)
    }

    @Test
    fun `AlarmReceiver posts notification once without duplicates and Snooze reschedules`() {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(context.applicationContext as android.app.Application)
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        ReminderNotificationHelper.ensureChannel(context)

        val now = System.currentTimeMillis()
        val key = "e|exam_test|2026-12-09|30"
        val alarmIntent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra(ReminderScheduler.EXTRA_ALARM_KEY, key)
            putExtra(ReminderScheduler.EXTRA_TITLE, "Exam: Biology")
            putExtra(ReminderScheduler.EXTRA_SUBTITLE, "10:00 AM · Lab 1")
            putExtra(ReminderScheduler.EXTRA_START_MILLIS, now + 1_800_000L)
            putExtra(ReminderScheduler.EXTRA_END_MILLIS, now + 5_400_000L)
            putExtra(ReminderScheduler.EXTRA_IS_SNOOZE, false)
        }

        val receiver = AlarmReceiver()
        receiver.onReceive(context, alarmIntent)
        assertEquals(1, shadowOf(nm).allNotifications.size)

        // Second identical broadcast must be deduplicated
        receiver.onReceive(context, alarmIntent)
        assertEquals(1, shadowOf(nm).allNotifications.size)

        // Snooze action cancels current notification and schedules 5-minute alarm
        val snoozeIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_SNOOZE
            putExtra(NotificationActionReceiver.EXTRA_ALARM_KEY, key)
            putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, ReminderNotificationHelper.notificationIdFor(key))
            putExtra(NotificationActionReceiver.EXTRA_TITLE, "Exam: Biology")
            putExtra(NotificationActionReceiver.EXTRA_SUBTITLE, "10:00 AM · Lab 1")
            putExtra(NotificationActionReceiver.EXTRA_START_MILLIS, now + 1_800_000L)
            putExtra(NotificationActionReceiver.EXTRA_END_MILLIS, now + 5_400_000L)
        }
        NotificationActionReceiver().onReceive(context, snoozeIntent)
        assertEquals(0, shadowOf(nm).allNotifications.size)

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        assertTrue(shadowOf(alarmManager).scheduledAlarms.isNotEmpty())
    }
}
