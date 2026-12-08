package com.example.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

object ReminderScheduler {
    const val EXTRA_ALARM_KEY = "extra_alarm_key"
    const val EXTRA_TITLE = "extra_title"
    const val EXTRA_SUBTITLE = "extra_subtitle"
    const val EXTRA_START_MILLIS = "extra_start_millis"
    const val EXTRA_END_MILLIS = "extra_end_millis"
    const val EXTRA_IS_SNOOZE = "extra_is_snooze"

    private const val SESSION_LOOKAHEAD_DAYS = 14
    private const val EXAM_LOOKAHEAD_DAYS = 30

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return alarmManager.canScheduleExactAlarms()
    }

    @Synchronized
    fun rescheduleAll(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        cancelTrackedAlarms(appContext, alarmManager)

        val snapshot = ReminderDataStore.loadSnapshot(appContext)
        if (!snapshot.alarmOn) {
            ReminderDataStore.saveScheduledRequestCodes(appContext, emptySet())
            return
        }

        val scheduledCodes = mutableSetOf<Int>()
        val baseCal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        // Schedule class reminders for the next 14 days
        for (offset in 0 until SESSION_LOOKAHEAD_DAYS) {
            val dayCal = (baseCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, offset) }
            val jsDay = dayCal.get(Calendar.DAY_OF_WEEK) - 1 // Calendar.SUNDAY=1 -> JS 0
            val dateKey = formatDateKey(dayCal)
            val weekKey = formatDateKey(weekStart(dayCal))

            if (snapshot.holidays.contains(weekKey)) continue

            for (session in snapshot.sessions) {
                if (session.day != jsDay) continue
                if (session.remind <= 0) continue
                if (session.skips.contains(dateKey)) continue

                val startMillis = atTimeMillis(dayCal, session.start)
                val endMillis = atTimeMillis(dayCal, session.end)
                val triggerMillis = startMillis - session.remind * 60_000L
                val alarmKey = "s|${session.id}|$dateKey|${session.remind}"

                if (snapshot.fired.containsKey(alarmKey)) continue
                if (triggerMillis <= nowMillis || startMillis <= nowMillis) continue

                val teacher = snapshot.teachers[session.teacherId]
                val parts = mutableListOf(format12h(session.start))
                if (teacher != null && teacher.name.isNotBlank()) parts.add(teacher.name)
                if (teacher != null && teacher.address.isNotBlank()) parts.add(teacher.address)
                val subtitle = parts.joinToString(" · ")

                val code = scheduleAlarm(
                    context = appContext,
                    alarmManager = alarmManager,
                    triggerMillis = triggerMillis,
                    alarmKey = alarmKey,
                    title = session.subject,
                    subtitle = subtitle,
                    startMillis = startMillis,
                    endMillis = endMillis,
                    isSnooze = false
                )
                scheduledCodes.add(code)
            }
        }

        // Schedule exam reminders
        val maxExamMillis = nowMillis + EXAM_LOOKAHEAD_DAYS * 86_400_000L
        for (exam in snapshot.exams) {
            if (exam.remind <= 0) continue
            val dayCal = parseDateKey(exam.date) ?: continue
            val startMillis = atTimeMillis(dayCal, exam.start)
            val endMillis = atTimeMillis(dayCal, exam.end)
            val triggerMillis = startMillis - exam.remind * 60_000L
            val alarmKey = "e|${exam.id}|${exam.date}|${exam.remind}"

            if (snapshot.fired.containsKey(alarmKey)) continue
            if (triggerMillis <= nowMillis || startMillis <= nowMillis || triggerMillis > maxExamMillis) continue

            val subtitle = buildString {
                append(format12h(exam.start))
                if (exam.place.isNotBlank()) append(" · ").append(exam.place)
            }
            val code = scheduleAlarm(
                context = appContext,
                alarmManager = alarmManager,
                triggerMillis = triggerMillis,
                alarmKey = alarmKey,
                title = "Exam: ${exam.subject}",
                subtitle = subtitle,
                startMillis = startMillis,
                endMillis = endMillis,
                isSnooze = false
            )
            scheduledCodes.add(code)
        }

        // Schedule any active snoozed reminders
        for ((_, snooze) in snapshot.snoozed) {
            if (snooze.triggerAtMillis <= nowMillis || snooze.triggerAtMillis >= snooze.endMillis) continue
            val code = scheduleAlarm(
                context = appContext,
                alarmManager = alarmManager,
                triggerMillis = snooze.triggerAtMillis,
                alarmKey = snooze.key,
                title = snooze.title,
                subtitle = snooze.subtitle,
                startMillis = snooze.startMillis,
                endMillis = snooze.endMillis,
                isSnooze = true
            )
            scheduledCodes.add(code)
        }

        ReminderDataStore.saveScheduledRequestCodes(appContext, scheduledCodes)
    }

    fun scheduleSnooze(
        context: Context,
        alarmKey: String,
        title: String,
        subtitle: String,
        startMillis: Long,
        endMillis: Long,
        delayMillis: Long = 300_000L
    ) {
        val now = System.currentTimeMillis()
        val triggerAt = now + delayMillis
        if (triggerAt >= endMillis && endMillis > startMillis) return

        val reminder = SnoozedReminder(
            key = alarmKey,
            triggerAtMillis = triggerAt,
            title = title,
            subtitle = subtitle,
            startMillis = startMillis,
            endMillis = endMillis
        )
        ReminderDataStore.putSnoozed(context, reminder)
        rescheduleAll(context, now)
    }

    private fun cancelTrackedAlarms(context: Context, alarmManager: AlarmManager) {
        val existingCodes = ReminderDataStore.getScheduledRequestCodes(context)
        for (code in existingCodes) {
            val intent = Intent(context, AlarmReceiver::class.java)
            val pi = PendingIntent.getBroadcast(
                context,
                code,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) {
                alarmManager.cancel(pi)
                pi.cancel()
            }
        }
    }

    private fun scheduleAlarm(
        context: Context,
        alarmManager: AlarmManager,
        triggerMillis: Long,
        alarmKey: String,
        title: String,
        subtitle: String,
        startMillis: Long,
        endMillis: Long,
        isSnooze: Boolean
    ): Int {
        val requestCode = requestCodeFor(if (isSnooze) "snooze|$alarmKey" else alarmKey)
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            putExtra(EXTRA_ALARM_KEY, alarmKey)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_SUBTITLE, subtitle)
            putExtra(EXTRA_START_MILLIS, startMillis)
            putExtra(EXTRA_END_MILLIS, endMillis)
            putExtra(EXTRA_IS_SNOOZE, isSnooze)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pi)
                } else {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pi)
                }
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pi)
            }
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pi)
        }
        return requestCode
    }

    private fun requestCodeFor(key: String): Int {
        val h = key.hashCode()
        return if (h == Int.MIN_VALUE) 1 else abs(h)
    }

    internal fun weekStart(dayCal: Calendar): Calendar {
        val jsDay = dayCal.get(Calendar.DAY_OF_WEEK) - 1
        val offset = (jsDay + 1) % 7 // Week starts on Saturday (jsDay=6 -> 0)
        return (dayCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -offset) }
    }

    internal fun formatDateKey(cal: Calendar): String {
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH) + 1
        val d = cal.get(Calendar.DAY_OF_MONTH)
        return String.format(Locale.US, "%04d-%02d-%02d", y, m, d)
    }

    internal fun parseDateKey(dateKey: String): Calendar? {
        val parts = dateKey.split("-")
        if (parts.size != 3) return null
        val y = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        val d = parts[2].toIntOrNull() ?: return null
        return Calendar.getInstance().apply {
            set(Calendar.YEAR, y)
            set(Calendar.MONTH, m - 1)
            set(Calendar.DAY_OF_MONTH, d)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
    }

    internal fun atTimeMillis(dayCal: Calendar, hhmm: String): Long {
        val parts = hhmm.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return (dayCal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.MINUTE, h * 60 + m)
        }.timeInMillis
    }

    internal fun format12h(hhmm: String): String {
        val parts = hhmm.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val total = h * 60 + m
        val hr24 = (total / 60) % 24
        val min = total % 60
        val hr12 = if (hr24 % 12 == 0) 12 else hr24 % 12
        val ap = if (hr24 >= 12) "PM" else "AM"
        return String.format(Locale.US, "%d:%02d %s", hr12, min, ap)
    }
}
