package com.yourapp.cpv

import com.yourapp.yamahaarranger.arranger.CasmNoteTransformer
import com.yourapp.yamahaarranger.chord.ChordMode
import com.yourapp.yamahaarranger.chord.ChordModeController
import com.yourapp.yamahaarranger.chord.ChordQuality
import com.yourapp.yamahaarranger.chord.DetectedChord
import com.yourapp.yamahaarranger.megavoice.Sff2ChordRules
import com.yourapp.yamahaarranger.style.CasmPolicyModel
import com.yourapp.yamahaarranger.style.ParsedStyle
import com.yourapp.yamahaarranger.style.StylePartModel
import com.yourapp.yamahaarranger.style.StyleSectionModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Chord rules of SFF2 Styles (diagnostics/SX920_STYLE_SUPPORT.md). Source chord CMaj7 (type 2) unless noted. */
class Sff2ChordRulesTest {
    private val mark = CasmNoteTransformer.SFF2
    private fun policy(ntr: Int, ntt: Int, type: Int = 2, bassOn: Boolean = false, dst: Int = 11) =
        CasmPolicyModel(dst, dst, "part", 0, type, ntr, ntt, 11, 0, 127, 1, bassOn)
    private fun chord(root: Int, q: ChordQuality, bass: Int = root) = DetectedChord(root, bass, q)
    private fun play(notes: List<Int>, c: DetectedChord, p: CasmPolicyModel) = notes.map { CasmNoteTransformer.transform(it, c, p) }
    private val scale = listOf(48, 50, 52, 53, 55, 57, 59)   // C D E F G A B

    @After fun restoreMode() = ChordModeController.setMode(ChordMode.MultiFinger)

    @Test fun melodyFollowsThirdFifthAndSeventhOfTheChord() {
        val p = policy(0, 1 or mark)
        assertEquals(scale, play(scale, chord(0, ChordQuality.MAJ7), p))
        assertEquals(listOf(48, 50, 51, 53, 55, 57, 58), play(scale, chord(0, ChordQuality.MIN7), p))
        assertEquals(listOf(48, 50, 51, 53, 54, 57, 58), play(scale, chord(0, ChordQuality.MIN7_FLAT5), p))
        assertEquals("root moves, major third stays", listOf(53, 57, 60), play(listOf(48, 52, 55), chord(5, ChordQuality.MAJOR), p))
        assertEquals("minor source on a major chord", listOf(48, 52, 55), play(listOf(48, 51, 55), chord(0, ChordQuality.MAJOR), policy(0, 1 or mark, type = 10)))
    }

    @Test fun minorTablesLowerTheDegreesOfTheirScale() {
        fun minor(table: Int) = play(scale, chord(0, ChordQuality.MINOR), policy(0, table or mark))
        assertEquals("melodic minor", listOf(48, 50, 51, 53, 55, 57, 59), minor(3))
        assertEquals("harmonic minor", listOf(48, 50, 51, 53, 55, 56, 59), minor(5))
        assertEquals("natural minor", listOf(48, 50, 51, 53, 55, 56, 58), minor(7))
        assertEquals("Dorian", listOf(48, 50, 51, 53, 55, 57, 58), minor(9))
        for (t in listOf(4, 6, 8, 10)) {
            assertEquals("table $t", minor(t - 1), minor(t))
            assertEquals("table $t moves the fifth", 56, CasmNoteTransformer.transform(55, chord(0, ChordQuality.AUG), policy(0, t or mark)))
            assertEquals("table ${t - 1} keeps the fifth", 55, CasmNoteTransformer.transform(55, chord(0, ChordQuality.AUG), policy(0, (t - 1) or mark)))
        }
        for (t in 3..10) assertEquals("major stays, table $t", scale, play(scale, chord(0, ChordQuality.MAJOR), policy(0, t or mark)))
        assertEquals("minor source raised on major", listOf(48, 52, 57, 59), play(listOf(48, 51, 56, 58), chord(0, ChordQuality.MAJOR), policy(0, 7 or mark, type = 8)))
    }

    @Test fun guitarStringsPlayAnOpenChordWithoutDoubledNotes() {
        val strings = listOf(48, 53, 55, 57, 59)   // C = bass string, F G A B = four strings
        val p = policy(2, 1 or mark)
        assertEquals(listOf(48, 52, 55, 60, 64), play(strings, chord(0, ChordQuality.MAJOR), p))
        assertEquals(listOf(45, 52, 57, 60, 64), play(strings, chord(9, ChordQuality.MINOR), p))
        assertEquals(listOf(41, 53, 57, 60, 65), play(strings, chord(5, ChordQuality.MAJOR), p))
        for (q in ChordQuality.values()) for (root in 0..11) for (octave in 3..6) {
            val out = play(strings.map { it - 48 + octave * 12 }, chord(root, q), p).map { it!! }
            assertEquals("$root $q ascending, no doubles", out.sorted().distinct(), out)
            assertEquals("bass string = root", root, out[0] % 12)
        }
    }

    @Test fun slashChordMovesTheBassPartInAiFingeredOnly() {
        val bass = policy(0, 1 or mark, bassOn = true, dst = 10); val cOverE = chord(0, ChordQuality.MAJOR, bass = 4)
        for (mode in ChordMode.values()) {
            ChordModeController.setMode(mode)
            assertEquals("$mode", if (mode == ChordMode.AiFingered) listOf(40, 40) else listOf(36, 43), play(listOf(36, 43), cOverE, bass))
        }
        assertEquals("the current mode is AI Fingered", ChordMode.AiFingered, ChordModeController.mode.value)
        assertEquals("a part that plays chords is not reduced to one note", listOf(48, 52, 55), play(listOf(48, 52, 55), cOverE, policy(0, 1 or mark, bassOn = true)))
        assertEquals("Bass On off", listOf(36, 43), play(listOf(36, 43), cOverE, policy(0, 1 or mark, dst = 10)))
        assertEquals("chord without a slash", listOf(36, 43), play(listOf(36, 43), chord(0, ChordQuality.MAJOR), bass))
        assertEquals("guitar: only the bass string", listOf(40, 52, 55, 60, 64), play(listOf(48, 53, 55, 57, 59), cOverE, policy(2, 1 or mark, bassOn = true)))
    }

    @Test fun lowEThenHighCMovesTheBassOfAnSff1StyleToo() {
        val melody = policy(0, 1, bassOn = true, dst = 10); val line = listOf(36, 43, 48)
        ChordModeController.setMode(ChordMode.AiFingered)
        val d = com.yourapp.yamahaarranger.chord.ChordDetector(ChordMode.AiFingered); d.noteOn(40); val cOverE = d.noteOn(60)!!
        assertEquals("C with E in the bass", listOf(0, 4), listOf(cOverE.rootNote, cOverE.bassNote))
        for (ntt in listOf(0, 1, 2, 4, 5)) assertEquals("table $ntt", setOf(4), play(line, cOverE, melody.copy(ntt = ntt)).map { it!! % 12 }.toSet())
        assertEquals("part that is not the Bass", line, play(line, cOverE, melody.copy(destinationChannel = 11)))
        assertEquals("Bass On off", line, play(line, cOverE, melody.copy(bassOn = false)))
        assertEquals("root position", line, play(line, chord(0, ChordQuality.MAJOR), melody))
        for (mode in ChordMode.values().filter { it != ChordMode.AiFingered }) { ChordModeController.setMode(mode); assertEquals("$mode", line, play(line, cOverE, melody)) }
    }

    @Test fun onlySff2ChordPartsAreMarked() {
        fun style() = ParsedStyle("x", 480, mapOf("MainA" to StyleSectionModel("MainA", 1920, listOf(9, 10, 15).map { d ->
            val p = policy(0, 1, dst = d); StylePartModel("part", emptyList(), p, listOf(p)) })))
        val s = style()
        assertSame(s, Sff2ChordRules.prepare(s, "MThd CASM CSEG Sdec Ctab".toByteArray()))
        assertSame(s, Sff2ChordRules.prepare(s, "MThd".toByteArray()))
        val out = Sff2ChordRules.prepare(s, "MThd CASM CSEG Sdec Ctb2".toByteArray()).sections.getValue("MainA").parts
        assertEquals(listOf(1, 1 or mark, 1 or mark), out.map { it.casm!!.ntt }); assertEquals(out.map { it.casm }, out.map { it.casmPolicies.single() })
        assertEquals("nothing but the mark", s, s.copy(sections = s.sections.mapValues { (_, x) -> x.copy(parts = out.map { q -> q.copy(casm = q.casm!!.copy(ntt = 1), casmPolicies = q.casmPolicies.map { it.copy(ntt = 1) }) }) }))
    }
}
