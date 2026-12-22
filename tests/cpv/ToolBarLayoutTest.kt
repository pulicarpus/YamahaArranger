package com.yourapp.yamahaarranger.cpv

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source-level guards for the bottom-bar tool buttons (no floating chips over CONNECT / MIDI OUT). */
class ToolBarLayoutTest {
    private fun root(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) { if (File(dir, "app/src/main/java").exists()) return dir; dir = dir.parentFile }
        throw AssertionError("repo root not found")
    }
    private fun ui(name: String) = File(root(), "app/src/main/java/com/yourapp/ui/$name").readText()

    @Test fun footerButtonsShareOneRowInOrder() {
        val bar = ui("SxMainScreen.kt").lineSequence().first { it.contains("private fun SxMidiBar") }
        val order = listOf("KEYBOARD", "\"METRONOME\"", "\"CONNECT\"", "\"MIDI OUT\"").map { bar.indexOf(it) }
        assertTrue("every button is in SxMidiBar: $order", order.all { it >= 0 })
        assertEquals("order KEYBOARD, METRONOME, CONNECT, MIDI OUT", order.sorted(), order)
        assertFalse("diagnostic tool buttons were removed", bar.contains("\"LATENCY\"") || bar.contains("\"RIGHT DIAG\""))
        val between = bar.substring(order[0], order[1])
        assertTrue("KEYBOARD sits directly next to METRONOME", !between.contains("OutlinedButton(") && Regex("SxToolButton\\(").findAll(between).count() == 1)
    }

    @Test fun noFloatingChipsOverTheMainScreen() {
        val activity = ui("MainActivity.kt")
        assertFalse(activity.contains("KEYBOARD"))
        // The metronome panel may sit at BottomEnd only because it is drawn ABOVE the footer (BAR_RESERVE); no chip over CONNECT / MIDI OUT.
        assertTrue(Regex("BottomEnd").findAll(activity).count() == 1 && activity.substring(activity.indexOf("BottomEnd"), activity.indexOf("BottomEnd") + 160).contains("BAR_RESERVE"))
        assertFalse("LATENCY / RIGHT DIAG overlays are no longer drawn", activity.contains("LatencyAbOverlay(") || activity.contains("RightVoiceDiagOverlay("))
    }

    @Test fun panelsAreDrawnAboveTheFooterNeverOverIt() {
        val activity = ui("MainActivity.kt")
        assertEquals(2, Regex("ToolPanels\\.BAR_RESERVE").findAll(activity).count())
        val tp = ui("ToolPanels.kt")
        assertTrue(tp.contains("val BAR_RESERVE = 40.dp"))
        assertTrue("footer is 28/32 dp", ui("SxMainScreen.kt").contains("val footerH = if (compact) 28.dp else 32.dp"))
        assertFalse("tool panel state is never persisted", tp.contains("SharedPreferences") || tp.contains("DataStore"))
    }
}
