package com.yourapp.rtdiag

import com.yourapp.yamahaarranger.arranger.ArrangerSection
import com.yourapp.yamahaarranger.audio.AudioEngineManager
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito
import java.util.Collections

/**
 * OUTPUT MODE MIDI OUT: Style NOTE ONs are not played in the silenced synth, so they cannot delay MIDI OUT. PRODUCTION chain, HOST only.
 * What MIDI OUT and the recorder receive must be the same notes as with the internal sound on.
 */
class MidiOutOnlyRtTest {
    private class Out(val wire: Map<Int, List<Int>>, val nativeOn: Int, val nativeOff: Int, val keyOn: Int, val rec: Map<Int, List<Int>>)
    private fun <K, V> Map<K, List<V>>.head(n: Int) = mapValues { it.value.take(n) }

    private fun play(muted: Boolean): Out {
        val r = RtRig(true, 240); val rec = Collections.synchronizedList(ArrayList<Pair<Int, Int>>())
        try {
            r.wireProductionMixerOutput(); r.engine.setInternalMuted(muted)
            r.engine.noteTap = object : AudioEngineManager.NoteTap {
                override fun noteOn(channel: Int, note: Int, velocity01: Float) { rec += channel to note }
                override fun noteOff(channel: Int, note: Int) { rec += channel to -note - 1 }
                override fun partStopped(channel: Int) {}
                override fun allStopped() {}
                override fun sustain(on: Boolean) {}
                override fun keyboardVoice(channel: Int, bank: Int, program: Int, name: String, sf2: String) {}
            }
            r.brain.setAcmpEnabled(true); r.brain.setLeftVoiceEnabled(false); r.brain.selectSection(ArrangerSection.MainD)
            listOf(36, 40, 43).forEach { r.noteOn(it) }; r.settle(200); r.brain.startStop(); r.settle(1500)
            r.noteOn(84); r.settle(60); r.noteOff(84); r.settle(100); r.brain.startStop(); r.settle(100)
            val inv = Mockito.mockingDetails(r.bridge).invocations.toList()
            fun style(name: String) = inv.count { it.method.name == name || (it.method.name == name.replace("Style", "") && (it.arguments[0] as Int) >= 4) }
            val wire = r.usbAll.toList().filter { (it.status and 15) >= 8 && (it.status and 0xF0) == 0x90 && it.d2 > 0 }.groupBy({ it.status and 15 }, { it.d1 * 1000 + it.d2 })
            return Out(wire, style("nativeSfNoteOnStyleChannel"), style("nativeSfNoteOffStyleChannel"),
                inv.count { it.method.name == "nativeSfNoteOnChannel" && (it.arguments[0] as Int) < 4 && it.arguments[1] == 84 },
                rec.toList().filter { it.first >= 8 && it.second >= 0 }.groupBy({ it.first }, { it.second }))
        } finally { r.close() }
    }

    @Test fun midiOutAndRecorderGetTheSameNotesAndTheSynthGetsNone() {
        val both = play(false); val only = play(true)
        println("RTDIAG MIDIOUTONLY nativeStyleOn both=${both.nativeOn} only=${only.nativeOn} wire=${only.wire.mapValues { it.value.size }}")
        assertTrue(both.nativeOn > 50); assertEquals("no Style NOTE ON in the silenced synth", 0, only.nativeOn)
        assertTrue("NOTE OFFs still reach the synth", only.nativeOff > 20)
        assertEquals("keyboard note unchanged", both.keyOn, only.keyOn); assertTrue(only.keyOn >= 1)
        assertEquals(both.wire.keys, only.wire.keys); assertTrue(only.wire.size >= 7)
        for (ch in both.wire.keys) { val n = minOf(both.wire.getValue(ch).size, only.wire.getValue(ch).size); assertTrue("ch$ch stops at the same place", Math.abs(both.wire.getValue(ch).size - only.wire.getValue(ch).size) <= 4)
            assertEquals("MIDI OUT ch$ch", both.wire.getValue(ch).take(n), only.wire.getValue(ch).take(n)) }
        for (ch in only.rec.keys) assertEquals("recorder ch$ch = MIDI OUT", only.wire.getValue(ch).map { it / 1000 }, only.rec.getValue(ch))
        assertEquals(both.rec.keys, only.rec.keys)
    }

    @Test fun switchingTheModeWhilePlayingReleasesOldNotesAndResumes() {
        val r = RtRig(true, 240)
        try {
            r.brain.setAcmpEnabled(true); r.brain.setLeftVoiceEnabled(false); r.brain.selectSection(ArrangerSection.MainA)
            listOf(36, 40, 43).forEach { r.noteOn(it) }; r.settle(200); r.brain.startStop(); r.settle(400)
            r.engine.setInternalMuted(true); r.settle(1200); val n = r.count('O', 8..15); r.settle(600)
            assertEquals("silenced: nothing new is played", n, r.count('O', 8..15)); assertEquals("melody notes from before the change are released", 0, r.oracle.stuckOnChannels(10..15))
            r.engine.setInternalMuted(false); r.settle(1200); assertTrue("internal sound is back", r.count('O', 8..15) > n)
            r.brain.startStop(); r.settle(100)
        } finally { r.close() }
    }
}
