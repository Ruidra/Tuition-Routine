package com.example

import com.example.reminders.ReminderScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Calendar

class TuitionRoutineUnitTest {

    private fun resolveAssetsDir(): File {
        val candidates = listOf(
            File("src/main/assets"),
            File("app/src/main/assets")
        )
        return candidates.firstOrNull { it.exists() && it.isDirectory }
            ?: error("Could not locate src/main/assets from ${File(".").absolutePath}")
    }

    @Test
    fun `assets contain original HTML app, uploaded logo, and local fonts`() {
        val assetsDir = resolveAssetsDir()
        val indexFile = File(assetsDir, "index.html")
        val logoFile = File(assetsDir, "logo.png")
        val manropeFile = File(assetsDir, "fonts/manrope.ttf")
        val hindFile = File(assetsDir, "fonts/hind_siliguri.ttf")

        assertTrue("index.html missing", indexFile.exists())
        assertTrue("logo.png missing", logoFile.exists())
        assertTrue("logo.png empty", logoFile.length() > 10_000L)
        assertTrue("manrope.ttf missing", manropeFile.exists())
        assertTrue("hind_siliguri.ttf missing", hindFile.exists())

        val html = indexFile.readText()
        assertTrue("Expected logo.png image in header", html.contains("<img src=\"logo.png\""))
        assertFalse("Old T letter logo must not remain", html.contains("<div class=\"logo\">T</div>"))
        assertFalse("External Google Fonts CDN link should not be present", html.contains("fonts.googleapis.com"))
        assertTrue("App title must be preserved", html.contains("<title>Tuition Routine</title>"))
        assertTrue("Header title must be preserved", html.contains("<h1>Tuition Routine</h1>"))

        listOf("home", "day", "week", "exams", "homework", "money", "teachers").forEach { tab ->
            assertTrue("Missing navigation tab $tab", html.contains("id:'$tab'"))
        }
        listOf("tuition-routine-v5", "tuition-routine-theme", "tuition-routine-alarm", "tuition-routine-fired").forEach { key ->
            assertTrue("Missing storage key $key", html.contains(key))
        }
        assertTrue("Missing Android back handler", html.contains("window.__handleBack"))
        assertTrue("Missing native reminder sync", html.contains("window.__syncFromNative"))
    }

    @Test
    fun `MainActivity loads local asset index_html and has no starter Hello Android`() {
        val candidates = listOf(
            File("src/main/java/com/example/MainActivity.kt"),
            File("app/src/main/java/com/example/MainActivity.kt")
        )
        val mainActivity = candidates.first { it.exists() }.readText()
        assertTrue(mainActivity.contains("file:///android_asset/index.html"))
        assertTrue(mainActivity.contains("javaScriptEnabled = true"))
        assertTrue(mainActivity.contains("domStorageEnabled = true"))
        assertFalse(mainActivity.contains("Hello"))
        assertFalse(mainActivity.contains("Greeting"))
    }

    @Test
    fun `ReminderScheduler date and time helpers match JS schedule logic`() {
        assertEquals("4:00 PM", ReminderScheduler.format12h("16:00"))
        assertEquals("9:05 AM", ReminderScheduler.format12h("09:05"))
        assertEquals("12:00 PM", ReminderScheduler.format12h("12:00"))
        assertEquals("12:30 AM", ReminderScheduler.format12h("00:30"))

        val parsed = ReminderScheduler.parseDateKey("2026-12-08")
        assertNotNull(parsed)
        assertEquals("2026-12-08", ReminderScheduler.formatDateKey(parsed!!))

        // 2026-12-08 is Tuesday (day=2); week starts Saturday 2026-12-05
        val weekStart = ReminderScheduler.weekStart(parsed)
        assertEquals("2026-12-05", ReminderScheduler.formatDateKey(weekStart))
        assertEquals(Calendar.SATURDAY, weekStart.get(Calendar.DAY_OF_WEEK))

        val millis = ReminderScheduler.atTimeMillis(parsed, "16:30")
        val check = Calendar.getInstance().apply { timeInMillis = millis }
        assertEquals(16, check.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, check.get(Calendar.MINUTE))
    }
}
