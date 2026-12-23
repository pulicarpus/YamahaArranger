package com.yourapp.yamahaarranger.cpv

import com.yourapp.yamahaarranger.megavoice.MegaVoicePreparation
import com.yourapp.yamahaarranger.megavoice.MegaVoicePreparation.Zones
import com.yourapp.yamahaarranger.style.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Mega Voice / panel voice preparation of newer Yamaha Styles (diagnostics/SX920_STYLE_SUPPORT.md). Pure JVM; the sound is judged on the instrument. */
class MegaVoicePreparationTest {
    private fun cc(t: Int, n: Int, v: Int, ch: Int = 3) = StyleNoteEvent(t, false, n, v, ch, 0xB0 or ch)
    private fun pc(t: Int, p: Int, ch: Int = 3) = StyleNoteEvent(t, false, p, 0, ch, 0xC0 or ch)
    private fun on(t: Int, n: Int, v: Int, ch: Int = 3) = StyleNoteEvent(t, true, n, v, ch)
    private fun off(t: Int, n: Int, ch: Int = 3) = StyleNoteEvent(t, false, n, 0, ch)
    private fun part(name: String, dst: Int, msb: Int, lsb: Int, program: Int, events: List<StyleNoteEvent>): StylePartModel {
        val p = CasmPolicyModel(3, dst, name, 0, 2, 0, 0, 7, 0, 127, 1, false)
        return StylePartModel(name, listOf(cc(0, 0, msb), cc(0, 32, lsb), pc(0, program)) + events, p, listOf(p), program, msb, lsb)
    }
    private fun style(vararg parts: StylePartModel) = ParsedStyle("x.prs", 480, mapOf("MainA" to StyleSectionModel("MainA", 1920, parts.toList())))
    private fun run(p: StylePartModel) = MegaVoicePreparation.prepare(style(p)).first.sections.getValue("MainA").parts.single()
    private fun StylePartModel.notes() = events.filter { it.isNoteOn }.map { it.tick to it.note }

    @Test fun cleanGuitarBecomesAnOrdinaryGuitar() {
        val p = run(part("Strat", 11, 8, 10, 3, listOf(on(0, 65, 30), on(10, 101, 90), off(20, 101), off(100, 65), on(200, 67, 70), off(300, 67))))
        assertEquals(Triple(0, 112, 27), Triple(p.bankMsb, p.bankLsb, p.program))
        assertEquals(listOf(0, 112), p.events.filter { it.isControlChange }.map { it.velocity }); assertEquals(27, p.events.single { it.isProgramChange }.note)
        assertEquals("strum noise removed with its NOTE OFF", listOf(0 to 65, 200 to 67), p.notes()); assertEquals(2, p.events.count { !it.isNoteOn && it.status and 0xF0 == 0x80 })
        val (open, dead) = p.events.filter { it.isNoteOn }.map { it.velocity }; assertTrue("open $open, dead $dead", open in 70..85 && dead < 45)
    }

    @Test fun drumsKeyboardStylesAndOrdinaryVoicesAreUntouched() {
        for (p in listOf(part("Kit", 9, 8, 0, 3, listOf(on(0, 101, 30))), part("Bass", 10, 0, 112, 33, listOf(on(0, 40, 30))), part("Piano", 12, 104, 21, 0, listOf(on(0, 101, 30))),
            part("Synth", 12, 0, 0, 80, listOf(on(0, 101, 30))))) {
            val s = style(p); val (out, r) = MegaVoicePreparation.prepare(s); assertSame(p.name, s, out); assertFalse(r.changed)
        }
    }

    @Test fun superArticulationVoicesKeepTheirNotesAndLoudness() {
        val e = listOf(on(0, 60, 30), on(5, 98, 120)); val p = run(part("E.Piano", 12, 8, 39, 20, e))
        assertEquals(4, p.program); assertEquals(e.map { it.note to it.velocity }, p.events.filter { it.isNoteOn }.map { it.note to it.velocity })
    }

    @Test fun panelVoiceWithoutAnInstrumentNameGetsItsGmNumber() {
        assertEquals(Triple(0, 112, 105), run(part("Banjo", 12, 104, 0, 105, emptyList())).let { Triple(it.bankMsb, it.bankLsb, it.program) })
        assertEquals("Clavinova Harp", run(part("Harp", 12, 104, 1, 46, emptyList())).casmPolicies.single().voiceName)
        assertEquals("String Ensemble", run(part("Strings", 13, 8, 2, 49, emptyList())).casmPolicies.single().voiceName)
        assertEquals("Violin", run(part("Violin", 13, 8, 2, 49, emptyList())).casmPolicies.single().voiceName)
    }

    @Test fun voiceChangeInsideAPart() {
        val p = run(part("Guitar", 12, 8, 0, 0, listOf(on(0, 60, 40), off(50, 60), cc(100, 0, 0), cc(100, 32, 112), pc(100, 25), on(110, 97, 40), off(150, 97),
            cc(200, 0, 8), cc(200, 32, 1), pc(200, 2), on(210, 60, 95), on(220, 97, 40), off(230, 97), off(230, 60))))
        assertEquals(listOf(24, 25, 25), p.events.filter { it.isProgramChange }.map { it.note })
        assertEquals("ordinary voice in between keeps its high note", listOf(0 to 60, 110 to 97, 210 to 60), p.notes())
        assertEquals(listOf(40, 95), p.events.filter { it.isNoteOn }.drop(1).map { it.velocity })
        assertEquals(listOf(112, 112, 113), p.events.filter { it.isControlChange && it.note == 32 }.map { it.velocity })
    }

    @Test fun loudnessIsAlwaysPlayable() {
        for (z in Zones.entries) for (v in 1..127) assertTrue("$z $v", MegaVoicePreparation.loudness(z, v) in 1..127)
        for (z in Zones.entries - Zones.PLAIN) { val open = (1..40).map { MegaVoicePreparation.loudness(z, it) }; assertEquals("$z louder stays louder", open.sorted(), open); assertTrue(open.first() >= 48) }
        for (z in listOf(Zones.GUITAR to 68, Zones.BASS to 100, Zones.PICK_BASS to 100, Zones.FRETLESS to 100)) assertTrue("dead note is quieter than any open note", MegaVoicePreparation.loudness(z.first, z.second) < 48)
    }

    @Test fun nameListEqualsTheNativeResolver() {
        val h = File("app/src/main/cpp/voice_resolver.h").readText().substringAfter("inline Family namedFamily").substringBefore("inline Family gmFamily")
        assertEquals(Regex("contains\\(n, \"([a-z]+)\"\\)").findAll(h).map { it.groupValues[1] }.toSet(), MegaVoicePreparation.WORDS.toSet())
        assertEquals(Regex("n == \"([a-z]+)\"").findAll(h).map { it.groupValues[1] }.toSet(), MegaVoicePreparation.WHOLE)
    }
}
