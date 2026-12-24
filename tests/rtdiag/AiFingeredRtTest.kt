package com.yourapp.rtdiag

import com.yourapp.yamahaarranger.arranger.ArrangerSection
import com.yourapp.yamahaarranger.chord.ChordMode
import com.yourapp.yamahaarranger.chord.ChordModeController
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** AI Fingered through the PRODUCTION chain with a real Style: two-note chords reach the Style, nothing hangs. HOST only. */
class AiFingeredRtTest {
    @After fun restore() = ChordModeController.setMode(ChordMode.MultiFinger)

    @Test fun twoNoteChordsDriveTheStyle() {
        val r = RtRig(true, 160)
        try {
            ChordModeController.setMode(ChordMode.AiFingered)
            r.brain.setAcmpEnabled(true); r.brain.setLeftVoiceEnabled(false); r.brain.selectSection(ArrangerSection.MainB)
            val labels = ArrayList<String>(); val basses = ArrayList<Set<Int>>()
            fun chord(vararg n: Int) { n.forEach { r.noteOn(it) }; r.settle(120); labels += r.brain.state.value.currentChordLabel; val from = r.usbAll.size; r.settle(900)
                basses += r.usbAll.toList().drop(from).filter { it.status == 0x9A && it.d2 > 0 }.map { it.d1 % 12 }.toSet(); n.forEach { r.noteOff(it) }; r.settle(30) }
            chord(36, 40); r.brain.startStop(); r.settle(200)
            chord(45, 48, 52); chord(36, 40); chord(35, 36); chord(34, 36); chord(33, 41); chord(32, 41); chord(31, 36); chord(36, 46)
            println("RTDIAG AIFINGERED labels=$labels bassNotes=$basses")
            assertEquals(listOf("C", "Am", "C", "CM7/B", "C7/Bb", "F/A", "Fm/G#", "C/G", "C7"), labels.map { it.replace("maj7", "M7").replace("Ab", "G#") })
            r.brain.startStop(); r.settle(200)
            assertEquals("no hanging melodic notes", 0, r.oracle.stuckOnChannels(10..15))
        } finally { r.close() }
    }

    /** E below, C above: the Style bass must play E in AI Fingered and stay on the chord in Fingered. Real Style (Rosita, SFF1, Bass On set). */
    @Test fun lowestKeyMovesTheStyleBass() {
        val style = StyleTsv.load(); org.junit.Assume.assumeTrue("Style TSV not set", style != null)
        for ((mode, keys, expected) in listOf(Triple(ChordMode.AiFingered, listOf(40, 48), setOf(4)), Triple(ChordMode.Fingered, listOf(40, 43, 48), setOf(0, 7)))) {
            val r = RtRig(true, 200, style)
            try {
                ChordModeController.setMode(mode)
                r.brain.setTempo(200); r.brain.setAcmpEnabled(true); r.brain.setLeftVoiceEnabled(false); r.brain.selectSection(ArrangerSection.MainB)
                listOf(36, 40, 43).forEach { r.noteOn(it) }; r.settle(60); r.brain.startStop(); r.settle(300); listOf(36, 40, 43).forEach { r.noteOff(it) }
                keys.forEach { r.noteOn(it); r.settle(15) }; r.settle(120)
                assertEquals("C/E", r.brain.state.value.currentChordLabel); val from = r.usbAll.size; r.settle(1300)
                val bass = r.usbAll.toList().drop(from).filter { it.status == 0x9A && it.d2 > 0 }.map { it.d1 % 12 }.toSet()
                println("RTDIAG AIFINGERED BASS mode=$mode keys=$keys bass=$bass")
                assertTrue("$mode: the bass plays", bass.isNotEmpty()); assertTrue("$mode: bass=$bass", expected.containsAll(bass))
                r.brain.startStop(); r.settle(200); assertEquals("no hanging melodic notes", 0, r.oracle.stuckOnChannels(10..15))
            } finally { r.close() }
        }
    }

    /** Connected playing through the production chain: the label and the Style bass end on the chord that is held, not on the mixture. */
    @Test fun connectedChordsDoNotStickToTheMixture() {
        val style = StyleTsv.load(); org.junit.Assume.assumeTrue("Style TSV not set", style != null)
        val r = RtRig(true, 200, style)
        try {
            ChordModeController.setMode(ChordMode.AiFingered)
            r.brain.setTempo(200); r.brain.setAcmpEnabled(true); r.brain.setLeftVoiceEnabled(false); r.brain.selectSection(ArrangerSection.MainB)
            val labels = ArrayList<String>(); var held = setOf<Int>()
            for (keys in listOf(setOf(36, 40, 43), setOf(33, 36, 40), setOf(33, 36, 41), setOf(35, 38, 43), setOf(36, 40), setOf(40, 48))) {
                (keys - held).forEach { r.noteOn(it) }; r.settle(60); (held - keys).forEach { r.noteOff(it) }; held = keys; r.settle(400)
                if (labels.isEmpty()) r.brain.startStop()
                labels += r.brain.state.value.currentChordLabel
            }
            val from = r.usbAll.size; r.settle(1300)
            val bass = r.usbAll.toList().drop(from).filter { it.status == 0x9A && it.d2 > 0 }.map { it.d1 % 12 }.toSet()
            println("RTDIAG AIFINGERED CONNECTED labels=$labels lastBass=$bass")
            assertEquals(listOf("C", "Am", "F/A", "G/B", "C", "C/E"), labels); assertEquals(setOf(4), bass)
            r.brain.startStop(); r.settle(200); assertEquals("no hanging melodic notes", 0, r.oracle.stuckOnChannels(10..15))
        } finally { r.close() }
    }
}
