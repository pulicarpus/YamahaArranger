package com.yourapp.rtdiag

import com.yourapp.yamahaarranger.arranger.ArrangerSection
import com.yourapp.yamahaarranger.style.ParsedStyle
import com.yourapp.yamahaarranger.style.StyleNoteEvent
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito

/**
 * Channel state after a section change (diagnostics/TRANSITION_GAP_AUDIT.md, sections 6-7), PRODUCTION chain, synthetic Style, HOST only.
 * 1) A Program Change inside a section must not leave its voice behind: the next section gets the voice it asks for.
 * 2) A low CC11 at the end of a section must not mute the next one: SInt carries GM System On, so a section without CC11 starts at 127.
 * 3) A section that writes its own CC11 keeps it, and the user's expression trim still applies.
 */
class SectionStateResetTest {
    private class N(val ch: Int, val tick: Long, val preset: String, val cc11: Int)

    private fun edited(base: ParsedStyle): ParsedStyle = base.copy(sections = base.sections.mapValues { (name, sec) ->
        sec.copy(parts = sec.parts.map { p ->
            val ch = p.casm!!.destinationChannel; fun cc11(tick: Int, v: Int) = StyleNoteEvent(tick, false, 11, v, ch, 0xB0 or ch)
            val extra = when {
                name == "MainA" && ch == 11 -> listOf(StyleNoteEvent(960, false, 40, 0, ch, 0xC0 or ch))   // voice 0 -> 40 in the middle of Main A
                name == "MainA" && ch == 13 -> listOf(cc11(0, 127), cc11(1700, 0))                          // fade out at the end of Main A
                name == "MainA" && ch == 14 -> listOf(cc11(1700, 0))
                ch == 14 -> listOf(cc11(0, 80))                                                              // every other section sets its own value
                else -> emptyList()
            }
            p.copy(events = p.events + extra)
        }) })

    private fun play(prepare: (RtRig) -> Unit = {}): List<N> {
        val seed = RtRig(false, 240); val st = try { edited(seed.style(240)) } finally { seed.close() }
        val r = RtRig(false, 240, st)
        try {
            r.brain.setTempo(240); r.brain.setAcmpEnabled(true); r.brain.setLeftVoiceEnabled(false); r.brain.setAutoFill(true); prepare(r)
            r.brain.selectSection(ArrangerSection.MainA); listOf(36, 40, 43).forEach { r.noteOn(it) }; r.settle(60)
            r.brain.startStop(); r.settle(500); r.brain.selectMainVariation(ArrangerSection.MainB); r.settle(3000); r.brain.startStop(); r.settle(60)
            val preset = HashMap<Int, String>(); val x = HashMap<Int, Int>(); val out = ArrayList<N>()
            for (i in Mockito.mockingDetails(r.bridge).invocations) { val a = i.arguments
                when (i.method.name) {
                    "nativeSetChannelPreset", "nativeSetChannelPresetWithName" -> preset[a[0] as Int] = "${a[2]}"
                    "nativeSetChannelMixer" -> x[a[0] as Int] = a[3] as Int
                    "nativeSetChannelExpression" -> x[a[0] as Int] = a[1] as Int
                    "nativeSfNoteOnStyleChannel" -> { val c = a[0] as Int; out += N(c, a[6] as Long, preset[c] ?: "-", x[c] ?: -1) }
                } }
            return out
        } finally { r.close() }
    }
    private val bar = 1920L
    /** bar 0 = Main A, bar 1 = Fill, bar 2 = Main B */
    private fun List<N>.at(barNo: Int, ch: Int) = filter { it.ch == ch && it.tick in bar * barNo until bar * (barNo + 1) }.also { assertTrue("ch$ch must play in bar $barNo", it.isNotEmpty()) }

    @Test fun nextSectionGetsTheVoiceItAsksFor() {
        val n = play(); println("RTDIAG SSR voice fill=${n.at(1, 11).map { it.preset }.distinct()} main=${n.at(2, 11).map { it.preset }.distinct()}")
        for (b in 0..2) assertEquals("ch11 voice in bar $b", listOf("0"), n.at(b, 11).map { it.preset }.distinct())
    }
    @Test fun lowExpressionDoesNotLeakIntoTheNextSection() {
        val n = play(); println("RTDIAG SSR cc11 fill=${n.at(1, 13).map { it.cc11 }.distinct()} main=${n.at(2, 13).map { it.cc11 }.distinct()}")
        for (b in 0..2) assertEquals("ch13 CC11 in bar $b", listOf(127), n.at(b, 13).map { it.cc11 }.distinct())
    }
    @Test fun ownExpressionIsKept() {
        val n = play(); for (b in 1..2) assertEquals("ch14 CC11 in bar $b", listOf(80), n.at(b, 14).map { it.cc11 }.distinct())
    }
    @Test fun userExpressionTrimStillApplies() {
        val n = play { r -> val seq = r.brain.javaClass.getDeclaredField("sequencer").also { it.isAccessible = true }.get(r.brain) as com.yourapp.yamahaarranger.arranger.StyleSequencer
            seq.setChannelOverride(13, com.yourapp.yamahaarranger.style.StyleChannelOverride(expression = 64)) }
        for (b in 0..2) assertEquals("ch13 trimmed CC11 in bar $b", listOf(64), n.at(b, 13).map { it.cc11 }.distinct())
    }
}
