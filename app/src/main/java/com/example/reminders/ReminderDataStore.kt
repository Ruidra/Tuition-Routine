package com.example.reminders

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class ClassSession(
    val id: String,
    val day: Int,
    val start: String,
    val end: String,
    val subject: String,
    val teacherId: String,
    val remind: Int,
    val skips: Set<String>
)

data class ExamItem(
    val id: String,
    val subject: String,
    val date: String,
    val start: String,
    val end: String,
    val place: String,
    val remind: Int
)

data class TeacherInfo(
    val id: String,
    val name: String,
    val address: String
)

data class SnoozedReminder(
    val key: String,
    val triggerAtMillis: Long,
    val title: String,
    val subtitle: String,
    val startMillis: Long,
    val endMillis: Long
)

data class ReminderSnapshot(
    val alarmOn: Boolean,
    val sessions: List<ClassSession>,
    val exams: List<ExamItem>,
    val teachers: Map<String, TeacherInfo>,
    val holidays: Set<String>,
    val fired: Map<String, Long>,
    val snoozed: Map<String, SnoozedReminder>
)

object ReminderDataStore {
    private const val PREFS_NAME = "tuition_routine_native"
    private const val KEY_SNAPSHOT = "snapshot_json"
    private const val KEY_FIRED = "native_fired_json"
    private const val KEY_SNOOZED = "native_snoozed_json"
    private const val KEY_DISMISSED = "native_dismissed_json"
    private const val KEY_REQUEST_CODES = "scheduled_request_codes"
    private const val MAX_FIRED_AGE_MS = 3L * 24L * 60L * 60L * 1000L

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun saveFromWeb(context: Context, jsonString: String) {
        val p = prefs(context)
        val root = runCatching { JSONObject(jsonString) }.getOrNull() ?: return

        // Merge fired maps (preserve any fired keys recorded natively while WebView was closed)
        val mergedFired = loadFiredMap(p).toMutableMap()
        val webFired = root.optJSONObject("fired")
        if (webFired != null) {
            val keys = webFired.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val ts = webFired.optLong(k, 0L)
                if (ts > 0L) {
                    val existing = mergedFired[k] ?: 0L
                    if (ts > existing) mergedFired[k] = ts
                }
            }
        }
        pruneFired(mergedFired)

        // Replace snoozed from authoritative JS action, but retain native snoozes newer than snapshot if any
        val webSnoozed = mutableMapOf<String, SnoozedReminder>()
        val snoozeObj = root.optJSONObject("snoozed")
        if (snoozeObj != null) {
            val keys = snoozeObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val item = snoozeObj.optJSONObject(k) ?: continue
                val at = item.optLong("at", 0L)
                if (at > System.currentTimeMillis()) {
                    webSnoozed[k] = SnoozedReminder(
                        key = k,
                        triggerAtMillis = at,
                        title = item.optString("title", "Reminder"),
                        subtitle = item.optString("sub", ""),
                        startMillis = item.optLong("st", at),
                        endMillis = item.optLong("en", at + 3_600_000L)
                    )
                }
            }
        }

        p.edit()
            .putString(KEY_SNAPSHOT, jsonString)
            .putString(KEY_FIRED, serializeFired(mergedFired))
            .putString(KEY_SNOOZED, serializeSnoozed(webSnoozed))
            .putString(KEY_DISMISSED, "[]")
            .apply()
    }

    @Synchronized
    fun loadSnapshot(context: Context): ReminderSnapshot {
        val p = prefs(context)
        val raw = p.getString(KEY_SNAPSHOT, null)
        val fired = loadFiredMap(p).toMutableMap()
        pruneFired(fired)
        val snoozed = loadSnoozedMap(p)

        if (raw.isNullOrBlank()) {
            return ReminderSnapshot(
                alarmOn = true,
                sessions = emptyList(),
                exams = emptyList(),
                teachers = emptyMap(),
                holidays = emptySet(),
                fired = fired,
                snoozed = snoozed
            )
        }

        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return ReminderSnapshot(
            alarmOn = true,
            sessions = emptyList(),
            exams = emptyList(),
            teachers = emptyMap(),
            holidays = emptySet(),
            fired = fired,
            snoozed = snoozed
        )

        val alarmOn = root.optBoolean("alarmOn", true)

        val teachers = mutableMapOf<String, TeacherInfo>()
        val tArr = root.optJSONArray("teachers") ?: JSONArray()
        for (i in 0 until tArr.length()) {
            val o = tArr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isNotEmpty()) {
                teachers[id] = TeacherInfo(
                    id = id,
                    name = o.optString("name"),
                    address = o.optString("address")
                )
            }
        }

        val sessions = mutableListOf<ClassSession>()
        val sArr = root.optJSONArray("sessions") ?: JSONArray()
        for (i in 0 until sArr.length()) {
            val o = sArr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isEmpty()) continue
            val skips = mutableSetOf<String>()
            val skArr = o.optJSONArray("skips")
            if (skArr != null) {
                for (j in 0 until skArr.length()) {
                    val sk = skArr.optString(j)
                    if (sk.isNotEmpty()) skips.add(sk)
                }
            }
            sessions.add(
                ClassSession(
                    id = id,
                    day = o.optInt("day", 0),
                    start = o.optString("start", "16:00"),
                    end = o.optString("end", "17:00"),
                    subject = o.optString("subject", "Class").ifBlank { "Class" },
                    teacherId = o.optString("teacherId"),
                    remind = o.optInt("remind", 30),
                    skips = skips
                )
            )
        }

        val exams = mutableListOf<ExamItem>()
        val eArr = root.optJSONArray("exams") ?: JSONArray()
        for (i in 0 until eArr.length()) {
            val o = eArr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isEmpty()) continue
            exams.add(
                ExamItem(
                    id = id,
                    subject = o.optString("subject", "Exam").ifBlank { "Exam" },
                    date = o.optString("date"),
                    start = o.optString("start", "09:00"),
                    end = o.optString("end", "11:00"),
                    place = o.optString("place"),
                    remind = o.optInt("remind", 60)
                )
            )
        }

        val holidays = mutableSetOf<String>()
        val hArr = root.optJSONArray("holidays") ?: JSONArray()
        for (i in 0 until hArr.length()) {
            val h = hArr.optString(i)
            if (h.isNotEmpty()) holidays.add(h)
        }

        return ReminderSnapshot(
            alarmOn = alarmOn,
            sessions = sessions,
            exams = exams,
            teachers = teachers,
            holidays = holidays,
            fired = fired,
            snoozed = snoozed
        )
    }

    @Synchronized
    fun isAlarmOn(context: Context): Boolean = loadSnapshot(context).alarmOn

    @Synchronized
    fun isFired(context: Context, key: String): Boolean {
        val fired = loadFiredMap(prefs(context))
        return fired.containsKey(key)
    }

    @Synchronized
    fun markFired(context: Context, key: String) {
        val p = prefs(context)
        val map = loadFiredMap(p).toMutableMap()
        map[key] = System.currentTimeMillis()
        pruneFired(map)
        p.edit().putString(KEY_FIRED, serializeFired(map)).apply()
    }

    @Synchronized
    fun markDismissed(context: Context, key: String) {
        val p = prefs(context)
        val dismissed = loadDismissedList(p).toMutableSet()
        dismissed.add(key)
        val snoozed = loadSnoozedMap(p).toMutableMap()
        snoozed.remove(key)
        p.edit()
            .putString(KEY_DISMISSED, JSONArray(dismissed.toList()).toString())
            .putString(KEY_SNOOZED, serializeSnoozed(snoozed))
            .apply()
    }

    @Synchronized
    fun putSnoozed(context: Context, reminder: SnoozedReminder) {
        val p = prefs(context)
        val snoozed = loadSnoozedMap(p).toMutableMap()
        snoozed[reminder.key] = reminder
        val dismissed = loadDismissedList(p).toMutableSet()
        dismissed.remove(reminder.key)
        p.edit()
            .putString(KEY_SNOOZED, serializeSnoozed(snoozed))
            .putString(KEY_DISMISSED, JSONArray(dismissed.toList()).toString())
            .apply()
    }

    @Synchronized
    fun removeSnoozed(context: Context, key: String) {
        val p = prefs(context)
        val snoozed = loadSnoozedMap(p).toMutableMap()
        if (snoozed.remove(key) != null) {
            p.edit().putString(KEY_SNOOZED, serializeSnoozed(snoozed)).apply()
        }
    }

    @Synchronized
    fun getNativeSyncStateJson(context: Context): String {
        val p = prefs(context)
        val fired = loadFiredMap(p).toMutableMap()
        pruneFired(fired)
        val snoozed = loadSnoozedMap(p)
        val dismissed = loadDismissedList(p)

        val root = JSONObject()
        val fObj = JSONObject()
        fired.forEach { (k, v) -> fObj.put(k, v) }
        root.put("fired", fObj)

        val sObj = JSONObject()
        val now = System.currentTimeMillis()
        snoozed.forEach { (k, z) ->
            if (z.triggerAtMillis > now) {
                val item = JSONObject()
                item.put("at", z.triggerAtMillis)
                item.put("title", z.title)
                item.put("sub", z.subtitle)
                item.put("st", z.startMillis)
                item.put("en", z.endMillis)
                sObj.put(k, item)
            }
        }
        root.put("snoozed", sObj)
        root.put("dismissed", JSONArray(dismissed))
        return root.toString()
    }

    @Synchronized
    fun getScheduledRequestCodes(context: Context): Set<Int> {
        val raw = prefs(context).getStringSet(KEY_REQUEST_CODES, emptySet()) ?: emptySet()
        return raw.mapNotNull { it.toIntOrNull() }.toSet()
    }

    @Synchronized
    fun saveScheduledRequestCodes(context: Context, codes: Set<Int>) {
        prefs(context).edit()
            .putStringSet(KEY_REQUEST_CODES, codes.map { it.toString() }.toSet())
            .apply()
    }

    private fun loadFiredMap(p: SharedPreferences): Map<String, Long> {
        val raw = p.getString(KEY_FIRED, null) ?: return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = mutableMapOf<String, Long>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optLong(k, 0L)
            if (v > 0L) out[k] = v
        }
        return out
    }

    private fun serializeFired(map: Map<String, Long>): String {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        return obj.toString()
    }

    private fun pruneFired(map: MutableMap<String, Long>) {
        val cutoff = System.currentTimeMillis() - MAX_FIRED_AGE_MS
        val it = map.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value < cutoff) it.remove()
        }
    }

    private fun loadSnoozedMap(p: SharedPreferences): Map<String, SnoozedReminder> {
        val raw = p.getString(KEY_SNOOZED, null) ?: return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = mutableMapOf<String, SnoozedReminder>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val o = obj.optJSONObject(k) ?: continue
            val at = o.optLong("at", 0L)
            if (at > 0L) {
                out[k] = SnoozedReminder(
                    key = k,
                    triggerAtMillis = at,
                    title = o.optString("title", "Reminder"),
                    subtitle = o.optString("sub", ""),
                    startMillis = o.optLong("st", at),
                    endMillis = o.optLong("en", at + 3_600_000L)
                )
            }
        }
        return out
    }

    private fun serializeSnoozed(map: Map<String, SnoozedReminder>): String {
        val obj = JSONObject()
        map.forEach { (k, z) ->
            val item = JSONObject()
            item.put("at", z.triggerAtMillis)
            item.put("title", z.title)
            item.put("sub", z.subtitle)
            item.put("st", z.startMillis)
            item.put("en", z.endMillis)
            obj.put(k, item)
        }
        return obj.toString()
    }

    private fun loadDismissedList(p: SharedPreferences): List<String> {
        val raw = p.getString(KEY_DISMISSED, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i)
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }
}
