package com.yourapp.rtdiag

import com.yourapp.yamahaarranger.arranger.ArrangerSection
import com.yourapp.yamahaarranger.e343out.*
import com.yourapp.yamahaarranger.style.ParsedStyle
import com.yourapp.yamahaarranger.style.StyleNoteEvent
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * AUTO E343: Yamaha arranger DanceKit 127/0/28 -> E343 Dance Kit 127/0/113, note 32 -> the kit's snare (31). PRODUCTION chain, synthetic Style, HOST only:
 * what is WRITTEN to MIDI OUT, never what the E343 sounds like. ORIGINAL mode, other kits, other parts and the user's own drum map stay as they were.
 */
class E343DanceKitRtTest {
    private val catalog by lazy { E343Catalog.parse(File("docs/yamaha/E343_VOICES.tsv").readText(), File("docs/yamaha/E343_DRUMKITS.tsv").readText()) }
    private val mapper by lazy { E343VoiceMapper(catalog) }

    /** Rhythm 1 (ch8) asks for kit [pc]; both Rhythm parts and Chord 1 (ch11) play note 32. */
    private fun style(pc: Int): ParsedStyle { val seed = RtRig(false, 240); val base = try { seed.style(240) } finally { seed.close() }
        return base.copy(sections = base.sections.mapValues { (_, sec) -> sec.copy(parts = sec.parts.map { p ->
            val ch = p.casm!!.destinationChannel
            fun ev(st: Int, a: Int, b: Int) = StyleNoteEvent(0, false, a, b, ch, st or ch)
            when (ch) {
                8, 9 -> { val prog = if (ch == 8) pc else 0
                    p.copy(program = prog, bankMsb = 127, bankLsb = 0, events = listOf(ev(0xB0, 0, 127), ev(0xB0, 32, 0), ev(0xC0, prog, 0)) +
                        p.events.filter { it.isNoteOn || (it.status and 0xF0) == 0x80 || (it.status and 0xF0) == 0x90 } +
                        (0 until 8).map { StyleNoteEvent(it * 240 + 60, true, 32, 80, ch) }) }
                else -> p } }) }) }

    private class Out(val voices: List<Triple<Int, Int, Int>>, val notes: Map<Int, Int>, val other: List<Triple<Int, Int, Int>>)
    /** Rhythm 1 voices (msb, lsb, program), Rhythm 1 NOTE ON counts, and every NOTE ON of the other channels */
    private fun play(st: ParsedStyle, mode: E343OutMode, manual: Boolean = false): Out {
        val r = RtRig(true, 240, st)
        try {
            r.wireProductionMixerOutput(); val e = r.midi.e343Out
            e.setCatalog(catalog); e.setStyle(E343StylePlanner.plan(st, mapper), emptyMap(), emptyMap()); e.setMode(mode); e.manualDrumMap = { manual && it == 8 }
            r.brain.setTempo(240); r.brain.setAcmpEnabled(true); r.brain.setLeftVoiceEnabled(false); r.brain.selectSection(ArrangerSection.MainA)
            listOf(36, 40, 43).forEach { r.noteOn(it) }; r.settle(60); r.brain.startStop(); r.settle(900); r.brain.startStop(); r.settle(80)
            val w = r.usbAll.toList().sortedBy { it.t }; var msb = -1; var lsb = -1; val v = ArrayList<Triple<Int, Int, Int>>()
            for (x in w) if ((x.status and 0x0F) == 8) when (x.status and 0xF0) { 0xB0 -> if (x.d1 == 0) msb = x.d2 else if (x.d1 == 32) lsb = x.d2; 0xC0 -> v += Triple(msb, lsb, x.d1) }
            val on = w.filter { (it.status and 0xF0) == 0x90 && it.d2 > 0 }
            return Out(v, on.filter { (it.status and 0x0F) == 8 }.groupingBy { it.d1 }.eachCount(), on.filter { (it.status and 0x0F) == 9 }.map { Triple(it.status, it.d1, it.d2) })
        } finally { r.close() }
    }

    @Test fun mapping() {
        val u = E343PartUsage().also { it.drumNotes[32] = 16; it.drumNotes[42] = 30 }
        for (name in listOf("Pc", "", "Elec Kit", "Dance")) { val d = mapper.map(8, 127, 0, 27, name, true, u)
            assertEquals("Dance Kit", d.target!!.name); assertEquals(E343MapStatus.AUTO_MAPPED, d.status); assertEquals(listOf(127, 0, 112), listOf(d.outMsb, d.outLsb, d.outProgram)); assertEquals(mapOf(32 to 31), d.noteMap) }
        for (pc in (0..127) - 27) assertTrue("kit ${pc + 1} has no note replacement", mapper.map(8, 127, 0, pc, "Pc", true, u).noteMap.isEmpty())
        assertTrue(mapper.map(11, 0, 0, 27, "ClGt", false).noteMap.isEmpty())
        assertEquals("the snare really is in the E343 table", "AnSD Snappy", catalog.kitNotes(catalog.byName("Dance Kit")!!)[31])
    }
    @Test fun autoSendsTheDanceKitAndTheSnare() {
        val st = style(27); val o = play(st, E343OutMode.ORIGINAL); val a = play(st, E343OutMode.AUTO); val b = play(st, E343OutMode.AUTO_BALANCE)
        println("RTDIAG E343DANCE original=${o.voices.distinct()} ${o.notes} auto=${a.voices.distinct()} ${a.notes}")
        assertEquals(setOf(Triple(127, 0, 27)), o.voices.toSet()); assertTrue(o.notes.getValue(32) > 0); assertNull(o.notes[31])
        for (x in listOf(a, b)) { assertEquals(Triple(127, 0, 112), x.voices.last()); assertNull("no Sticks", x.notes[32]); assertTrue(x.notes.getValue(31) > 0); assertTrue(x.notes.getValue(42) > 0) }
        assertTrue("Rhythm 2 (Standard Kit) keeps its own note 32", a.other.any { it.second == 32 } && a.other.none { it.second == 31 })
    }
    @Test fun otherKitsAndTheUsersDrumMapAreUntouched() {
        val std = play(style(0), E343OutMode.AUTO); assertTrue(std.notes.getValue(32) > 0); assertNull(std.notes[31])
        val man = play(style(27), E343OutMode.AUTO, manual = true); assertTrue(man.notes.getValue(32) > 0); assertNull(man.notes[31])
    }
    @Test fun noteOffFollowsItsNoteOn() {
        val e = E343OutAdapter({ _, _, _, _ -> }, { _, _ -> }); e.setCatalog(catalog); e.setMode(E343OutMode.AUTO); e.voice(8, 27, 127, 0)
        assertEquals(31, e.drumNote(8, 32, true)); e.setMode(E343OutMode.ORIGINAL)
        assertEquals("NOTE OFF of a note sent before the mode change", 31, e.drumNote(8, 32, false))
        assertEquals(32, e.drumNote(8, 32, true)); assertEquals(32, e.drumNote(8, 32, false))
        for (ch in (0..15) - listOf(8)) assertEquals(32, e.drumNote(ch, 32, true))
    }
}
