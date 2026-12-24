package com.yourapp.yamahaarranger.cpv

import com.yourapp.yamahaarranger.chord.AcmpChordAnalyzer
import com.yourapp.yamahaarranger.chord.ChordDetector
import com.yourapp.yamahaarranger.chord.ChordMode
import com.yourapp.yamahaarranger.chord.ChordModeController
import com.yourapp.yamahaarranger.chord.ChordQuality
import com.yourapp.yamahaarranger.chord.ChordQuality.*
import com.yourapp.yamahaarranger.chord.DetectedChord
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** AI Fingered against Yamaha's published fingering tables (diagnostics/AI_FINGERED_RESEARCH.md). Pure JVM; the sound is judged on the instrument. */
class AiFingeredTest {
    private val names = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    @After fun restore() = ChordModeController.setMode(ChordMode.MultiFinger)

    private fun show(c: DetectedChord?) = c?.let { names[it.rootNote] + " " + it.quality + (if (it.bassNote != it.rootNote) "/" + names[it.bassNote] else "") } ?: "none"
    /** Presses the notes one after the other, releases them and returns the chord that is active. */
    private fun ChordDetector.play(vararg notes: Int): String { notes.forEach { noteOn(it) }; var c: DetectedChord? = null; notes.forEach { c = noteOff(it) }; return show(c) }
    private fun ai() = ChordDetector(ChordMode.AiFingered)

    @Test fun yamahaTyros4Sequence() {
        val d = ai()
        assertEquals("C MAJOR", d.play(48, 52)); assertEquals("C MAJ7/B", d.play(47, 48)); assertEquals("C DOM7/Bb", d.play(46, 48))
        assertEquals("F MAJOR/A", d.play(45, 53)); assertEquals("F MINOR/Ab", d.play(44, 53)); assertEquals("C MAJOR/G", d.play(43, 48))
    }

    @Test fun twoNotesFollowThePreviousChordOnTheSameRoot() {
        // previous chord, two notes, Yamaha's table (dash = type the app does not have, nearest one used)
        val major = intArrayOf(48, 52, 55); val minor = intArrayOf(48, 51, 55); val dim = intArrayOf(48, 51, 54); val m7b5 = intArrayOf(48, 51, 54, 58); val aug = intArrayOf(48, 52, 56); val d7b5 = intArrayOf(48, 52, 54, 58)
        val cases = listOf(
            major to listOf(48, 52) to "C MAJOR", aug to listOf(48, 52) to "C AUG", major to listOf(48, 51) to "C MINOR", dim to listOf(48, 51) to "C DIM", dim to listOf(48, 54) to "C DIM",
            major to listOf(48, 58) to "C DOM7", minor to listOf(48, 58) to "C MIN7", m7b5 to listOf(48, 58) to "C MIN7_FLAT5", d7b5 to listOf(48, 58) to "C DOM7_FLAT5",
            major to listOf(48, 59) to "C MAJ7", minor to listOf(48, 59) to "C MINOR", major to listOf(47, 48) to "C MAJ7/B", minor to listOf(47, 48) to "C MINOR/B",
            major to listOf(43, 48) to "C MAJOR/G", minor to listOf(43, 48) to "C MINOR/G", minor to listOf(40, 48) to "C MAJOR/E", major to listOf(39, 48) to "C MINOR/Eb", dim to listOf(39, 48) to "C DIM/Eb",
            major to listOf(46, 48) to "C DOM7/Bb", minor to listOf(46, 48) to "C MIN7/Bb", m7b5 to listOf(46, 48) to "C MIN7_FLAT5/Bb", d7b5 to listOf(46, 48) to "C DOM7_FLAT5/Bb",
            minor to listOf(48, 55) to "C POWER5", minor to listOf(48, 60) to "C POWER5")
        for ((k, want) in cases) { val (before, two) = k; for (t in 0..11) {
            val d = ai(); d.play(*before.map { it + t }.toIntArray())
            val got = d.play(*two.map { it + t }.toIntArray())
            if (t == 0) assertEquals("${before.toList()} then $two", want, got)
            else assertEquals("same rule on every root (+$t): ${before.toList()} then $two", want.split(' ', '/')[1], got.split(' ', '/')[1])
        } }
        val d = ai(); d.play(45, 48, 52); assertEquals("another root does not colour the new chord", "C MAJOR/G", d.play(43, 48))
    }

    @Test fun oneNoteNeverInventsAThird() {
        val d = ai(); d.play(48, 51, 55); assertEquals("F POWER5", d.play(53)); d.play(48, 52, 55, 58); assertEquals("F POWER5", d.play(53))
    }

    @Test fun omittedTones() {
        val want = mapOf(listOf(43, 47, 53) to "G DOM7", listOf(48, 51, 58) to "C MIN7", listOf(48, 52, 59) to "C MAJ7", listOf(48, 55, 58) to "C DOM7", listOf(48, 55, 59) to "C MAJ7", listOf(48, 55, 57) to "C SIX",
            listOf(48, 50, 52, 58) to "C DOM7", listOf(48, 50, 51, 58) to "C MIN7", listOf(48, 50, 52, 59) to "C MAJ7", listOf(48, 50, 52, 55, 58) to "C DOM7", listOf(48, 50, 52, 57) to "C SIX9",
            listOf(51, 58, 60) to "Eb SIX", listOf(48, 51, 55, 59) to "C MINOR", listOf(46, 48, 52) to "C DOM7/Bb", listOf(50, 57, 60) to "D DOM7")
        for ((notes, chord) in want) assertEquals("$notes", chord, ai().play(*notes.toIntArray()))
    }

    @Test fun rootPositionNamesFirst() {
        for ((notes, chord) in mapOf(listOf(48, 52, 55, 57) to "C SIX", listOf(45, 48, 52, 55) to "A MIN7", listOf(40, 43, 45, 48) to "A MIN7/E", listOf(48, 51, 54, 58) to "C MIN7_FLAT5",
            listOf(51, 54, 58, 60) to "Eb MIN6", listOf(42, 46, 48, 51) to "C MIN7_FLAT5/F#", listOf(48, 53, 55) to "C SUS4", listOf(48, 50, 55) to "C SUS2")) assertEquals("$notes", chord, ai().play(*notes.toIntArray()))
    }

    @Test fun heldMinorWithMovingBass() {
        val d = ai(); d.noteOn(48); assertEquals("C MINOR", show(d.noteOn(51)))
        assertEquals("C MINOR/B", show(d.noteOn(47))); assertEquals("release keeps it", "C MINOR/B", show(d.noteOff(47)))
        assertEquals("C MIN7/Bb", show(d.noteOn(46)))
    }

    @Test fun everyCompleteChordInAnyPressOrder() {
        fun orders(l: List<Int>): List<List<Int>> = if (l.size < 2) listOf(l) else l.flatMap { x -> orders(l - x).map { listOf(x) + it } }
        var checked = 0
        for (mask in 1 until 4096) { val notes = (0..11).filter { mask shr it and 1 == 1 }.map { 36 + it }; if (notes.size !in 3..5) continue
            for (o in if (notes.size == 5) listOf(notes, notes.reversed()) else orders(notes)) {
                // same order as pressed: a symmetric chord (7b5) has two correct names and Fingered picks by order too
                val a = AcmpChordAnalyzer.analyze(LinkedHashSet(o))?.takeIf { it.confidence >= 0.99f }
                val d = ai(); o.dropLast(1).forEach { d.noteOn(it) }; val before = show(d.noteOff(127)); val c = d.noteOn(o.last())
                if (a != null) {
                    assertEquals("complete chord: exactly the pressed keys $o", notes.map { it % 12 }.toSet(), c!!.quality.intervalsFromRoot.map { (it + c.rootNote) % 12 }.toSet()); checked++
                    if (a.rootNote == a.bassNote) assertEquals("a root position chord is never renamed $o", a.quality to a.rootNote, c.quality to c.rootNote)
                    else if (c.rootNote != c.bassNote && a.quality != MIN6) assertEquals("other inversions as Fingered $o", a.quality to a.rootNote, c.quality to c.rootNote)
                }
                if (c != null) { assertEquals("lowest note is the bass $o", notes.first() % 12, c.bassNote); assertTrue("root is played $o", c.rootNote in notes.map { it % 12 }) }
                else assertEquals("not a chord: the previous one stays", before, show(d.noteOff(127)))
            } }
        assertTrue("$checked", checked > 300)
    }

    @Test fun threeAdjacentKeysAreNotAChord() { val d = ai(); d.play(48, 52, 55); d.noteOn(48); d.noteOn(49); assertNull(d.noteOn(50)) }

    @Test fun otherModesAreUnchanged() {
        assertNull(ChordDetector(ChordMode.MultiFinger).noteOn(48)); val m = ChordDetector(ChordMode.MultiFinger); m.noteOn(43); m.noteOn(48); assertEquals("C MAJOR/G", show(m.noteOn(52)))
        val s = ChordDetector(ChordMode.SingleFinger); assertEquals("C MAJOR", show(s.noteOn(48)))
    }

    /** Connected playing: new keys down, 50 ms later the old ones up, common keys stay. */
    private class Hand(val d: ChordDetector) {
        var now = 0L; var held = emptyList<Int>(); var active: DetectedChord? = null
        init { d.clock = { now } }
        fun on(n: Int) { d.noteOn(n)?.let { active = it } }
        fun off(n: Int) { d.noteOff(n)?.let { active = it } }
        fun connected(vararg keys: Int) { now += 1000; keys.filter { it !in held }.forEach { on(it); now += 8 }; now += 50; held.filter { it !in keys.toList() }.forEach { off(it); now += 10 }; held = keys.toList() }
        fun lift(after: Long) { now += after; held.sorted().forEach { off(it); now += 10 }; held = emptyList() }
    }

    @Test fun connectedPlayingEndsOnTheChordThatIsHeld() {
        val h = Hand(ai()); fun play(vararg k: Int): String? { h.connected(*k); return show(h.active) }
        assertEquals("C MAJOR", play(36, 40, 43)); assertEquals("A MINOR", play(33, 36, 40)); assertEquals("F MAJOR/A", play(33, 36, 41)); assertEquals("G MAJOR/B", play(35, 38, 43))
        assertEquals("C MAJOR", play(36, 40)); assertEquals("E below, C above", "C MAJOR/E", play(40, 48)); assertEquals("F MAJOR", play(41, 45)); assertEquals("C MAJOR/E", play(28, 36))
        assertEquals("D MIN7", play(38, 41, 45, 48)); assertEquals("G DOM7/B", play(35, 38, 41, 43)); assertEquals("C MAJOR", play(36, 40, 43))
    }

    @Test fun liftingTheHandKeepsTheChord() {
        for (after in listOf(150L, 250L, 400L, 3000L)) { val h = Hand(ai()); h.connected(36, 40, 43); h.connected(33, 36, 40); h.lift(after); assertEquals("lifted after $after ms", "A MINOR", show(h.active)) }
        val h = Hand(ai()); h.connected(36, 40, 43, 46); assertEquals("C DOM7", show(h.active)); h.now += 1000; h.off(46); assertEquals("a finger lifted later changes nothing", "C DOM7", show(h.active))
        val s = Hand(ai()); s.connected(36, 40, 43); s.lift(60); s.now += 200; s.connected(41, 45, 48); s.lift(60); assertEquals("staccato", "F MAJOR", show(s.active))
    }

    @Test fun theOtherModesStillIgnoreReleases() {
        for (mode in listOf(ChordMode.MultiFinger, ChordMode.Fingered)) { val h = Hand(ChordDetector(mode)); h.connected(36, 40, 43); h.connected(33, 36, 40); assertEquals("$mode", "A MIN7", show(h.active)) }
    }

    @Test fun theChosenModeIsRemembered() {
        val dir = java.nio.file.Files.createTempDirectory("chordmode").toFile(); val file = java.io.File(dir, "chord_mode.txt")
        val store = com.yourapp.yamahaarranger.audio.ChordModeStore(file); assertNull(store.read())
        for (m in ChordMode.values()) { store.write(m); assertEquals(m, com.yourapp.yamahaarranger.audio.ChordModeStore(file).read()) }
        file.writeText("nonsense"); assertNull(store.read()); assertEquals(listOf("chord_mode.txt"), dir.list()!!.toList()); dir.deleteRecursively()
    }
}
