package com.yourapp.rtdiag

import com.yourapp.yamahaarranger.arranger.ArrangerSection
import com.yourapp.yamahaarranger.audio.DiagMinimal
import com.yourapp.yamahaarranger.audio.LatencyProbe
import com.yourapp.yamahaarranger.audio.NoteLogTuning
import com.yourapp.yamahaarranger.style.ParsedStyle
import com.yourapp.yamahaarranger.ui.DebugLog
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.mockito.Mockito

/**
 * DIAGNOSTICS_MINIMAL Stage 1 (HOST evidence only):
 *  - the switch saves and restores P-A / P-B0.1 / R2-2 shadow exactly (NORMAL -> MINIMAL -> NORMAL) and is refused while playing;
 *  - the Inspector label is computed from the real state;
 *  - the HOT prefix list is pinned, never matches an error/status line, and DebugLog drops only those lines while ON;
 *  - per-note log lines are never built while ON (NoteLogTuning.skip), LEAN's own counter is untouched;
 *  - the A/B/A metric groups are reported separately;
 *  - G1: on the PRODUCTION chain (RtRig: real ArrangerBrain + StyleSequencer + AudioEngineManager + MidiInputManager, mock synth)
 *    MINIMAL OFF vs ON gives the same engine NOTE ON/OFF events, the same MIDI OUT bytes and the same voice/kit (preset/program/drum)
 *    bridge calls in the same order, through Main A -> Fill -> Main B -> Fill -> Main A, held chord and fast chord changes.
 */
class DiagMinimalTest {
    /** Records what DiagMinimal drives; no JNI. */
    private class FakePort(var pa: Int, var pb: Boolean, var sh: Boolean) : DiagMinimal.Port {
        var isPlaying = false; var nat = false; val calls = mutableListOf<String>()
        override fun playing() = isPlaying
        override fun paMode() = pa
        override fun setPaMode(mode: Int) { calls += "pa=$mode"; pa = mode }
        override fun pbProbes() = pb
        override fun setPbProbes(enabled: Boolean) { calls += "pb=$enabled"; pb = enabled }
        override fun shadow() = sh
        override fun setShadow(enabled: Boolean) { calls += "shadow=$enabled"; sh = enabled }
        override fun setNative(enabled: Boolean) { calls += "native=$enabled"; nat = enabled }
        override fun nativeOn() = nat
    }

    @After fun off() { DiagMinimal.set(false, FakePort(0, true, true)) }

    @Test fun restoreNormalMinimalNormal() {
        for ((pa, pb, sh) in listOf(Triple(0, true, true), Triple(1, false, true), Triple(0, false, false), Triple(1, true, false))) {
            val p = FakePort(pa, pb, sh)
            assertFalse(DiagMinimal.on)
            p.isPlaying = true
            assertFalse("refused while playing", DiagMinimal.set(true, p)); assertFalse(DiagMinimal.on); assertTrue("nothing touched", p.calls.isEmpty())
            p.isPlaying = false
            assertTrue(DiagMinimal.set(true, p)); assertTrue(DiagMinimal.on)
            assertEquals(listOf(1, false, false, true), listOf(p.pa, p.pb, p.sh, p.nat))
            assertTrue("report says consistent", DiagMinimal.report().contains("on=true consistent=1"))
            assertTrue("second ON is a no-op (saved state kept)", DiagMinimal.set(true, p))
            p.isPlaying = true
            assertFalse("refused while playing", DiagMinimal.set(false, p)); assertTrue(DiagMinimal.on)
            p.isPlaying = false
            assertTrue(DiagMinimal.set(false, p)); assertFalse(DiagMinimal.on)
            assertEquals("NORMAL restored exactly", listOf(pa, pb, sh, false), listOf(p.pa, p.pb, p.sh, p.nat))
        }
        // A toggle changed behind DiagMinimal's back while ON is visible in the report.
        val p = FakePort(0, true, true); DiagMinimal.set(true, p); p.sh = true
        assertTrue(DiagMinimal.report().contains("consistent=0"))
        DiagMinimal.set(false, p)
    }

    /** The Inspector label (MainViewModel.diagMinimalLabel) is computed from the real state, never from a UI-local flag. */
    @Test fun statusLabelReflectsRealState() {
        val p = FakePort(0, true, true)
        assertEquals("OFF", DiagMinimal.status(p))
        p.nat = true; assertEquals("native flag on while OFF is visible", "OFF (NATIVE ON!)", DiagMinimal.status(p)); p.nat = false
        DiagMinimal.set(true, p); assertEquals("ON", DiagMinimal.status(p))
        p.sh = true; assertEquals("ON (INCONSISTENT)", DiagMinimal.status(p)); p.sh = false
        p.nat = false; assertEquals("ON (INCONSISTENT)", DiagMinimal.status(p)); p.nat = true
        p.pa = 0; assertEquals("ON (INCONSISTENT)", DiagMinimal.status(p)); p.pa = 1
        p.isPlaying = true; assertFalse(DiagMinimal.set(false, p)); assertEquals("refused: still ON", "ON", DiagMinimal.status(p))
        p.isPlaying = false; DiagMinimal.set(false, p); assertEquals("OFF", DiagMinimal.status(p))
    }

    @Test fun hotPrefixesArePinnedAndOnlyThoseLinesAreDropped() {
        val expected = arrayOf("STYLE PATH ", "STYLE NOTE MAP ", "STYLE INVENTORY ", "STYLE SUMMARY ",
            "🎻 STRING NOTE", "🎻 STRING REPLACE ", "🎼 CASM SELECT ", "🎹 RTR ", "ℹ RTR ", "🔇 SUPPRESS ", "  · style event src",
            "🎼 dst", "🎚 CASM AUDIO CACHE HIT ",
            "🎹 LEFT IN ", "🎹 LEFT OFF ", "🎹 Chord release", "🎹 CHORD SETTLE ", "🎼 ACMP chord → ")
        assertArrayEquals("HOT list pinned", expected, DiagMinimal.HOT)
        for (p in DiagMinimal.HOT) for (keep in listOf("❌", "⚠", "✅", "🔌", "⏹", "⏱", "🎼 SECTION", "🎼 FILL", "🎼 INTRO", "🎼 ENDING", "🎹 FIRST CHORD", "CPV PIN", "VOICE OVERRIDE"))
            assertFalse("$p never matches a $keep line", (keep + " x").startsWith(p))
        val hot = DiagMinimal.HOT.map { it + "x=1" }
        val keep = listOf("❌ ERROR MIDI OUT write failed", "✅ MIDI OUT ready", "🎼 SECTION Main A: continuous master clock", "⏱ CASM VOICE APPLY END section=Main A duration_us=1",
            "🎹 FIRST CHORD: 0 MAJOR", "🎼 FILL Fill AA: one-shot → Main A (next bar)", "AUDIO CC ch=11 cc=7 value=1 sent=1")
        DebugLog.clear(); (hot + keep).forEach { DebugLog.add(it) }
        assertEquals("OFF keeps every line", hot.size + keep.size, DebugLog.getFullAll().size)
        DiagMinimal.set(true, FakePort(0, true, true)); DiagMinimal.resetCounters()
        DebugLog.clear(); (hot + keep).forEach { DebugLog.add(it) }
        val lines = DebugLog.getFullAll().map { it.substringAfter("] ") }
        assertEquals("ON keeps exactly the non-HOT lines, same order", keep, lines)
        assertEquals(hot.size.toLong(), DiagMinimal.droppedLogCount())
        DiagMinimal.set(false, FakePort(0, true, true))
    }

    @Test fun noteLogLinesAreNotBuiltWhileOn() {
        NoteLogTuning.lean = false; NoteLogTuning.resetCounter()
        assertFalse(NoteLogTuning.skip())
        DiagMinimal.set(true, FakePort(0, true, true)); DiagMinimal.resetCounters()
        assertTrue(NoteLogTuning.skip()); assertTrue(NoteLogTuning.skip())
        assertEquals(2L, DiagMinimal.noteLogCount()); assertEquals("LEAN counter untouched", 0L, NoteLogTuning.suppressed)
        DiagMinimal.set(false, FakePort(0, true, true))
        assertFalse("OFF: normal again (lean=false)", NoteLogTuning.skip())
    }

    @Test fun metricsAreReportedSeparately() {
        LatencyProbe.reset()
        LatencyProbe.schedulerWake(1_000_000_000L + 40_000_000L, 1_000_000_000L)      // one 40 ms late wake
        LatencyProbe.sectionRequested(); LatencyProbe.sectionBoundary(); LatencyProbe.voiceApplyStart(); LatencyProbe.voiceApplyEnd()
        val start = LatencyProbe.chordApplyStart(); LatencyProbe.chordApplyEnd(start)
        val m = LatencyProbe.diagMetrics().lines().filter { it.startsWith("DIAG_METRICS_KOTLIN metric=") }
        val names = m.map { it.substringAfter("metric=").substringBefore(' ') }
        assertEquals(listOf("schedulerLateness_wake", "schedulerLateness_dispatch", "mainFillTransition_requestToBoundary", "mainFillTransition_voiceApply",
            "mainFillTransition_boundaryToFirstNote", "mainFillTransition_firstNoteLateness", "chordRetarget_applyDuration", "chordRetarget_lastKeyToDone"), names)
        assertTrue(m[0].contains("count=1") && m[0].contains("over32ms=1") && m[0].contains("over64ms=0"))
        assertTrue(m[3].contains("count=1") && m[6].contains("count=1"))
        val full = LatencyProbe.report()
        assertTrue(full.contains("DIAG_MINIMAL on=false") && full.contains("DIAG_METRICS_KOTLIN note=callback_overBudget_and_xrun_are_in_DIAG_METRICS_NATIVE"))
        LatencyProbe.reset()
    }

    // ---------------- G1: production chain, MINIMAL OFF vs ON ----------------
    private fun style(): ParsedStyle = StyleTsv.load().also { assumeTrue("style TSV not set", it != null) }!!
    private class Run(val engine: List<Triple<Char, Int, Int>>, val wire: List<Triple<Int, Int, Int>>, val voice: List<String>, val log: List<String>,
                      val stuck: Int, val orphanOffs: Long, val all: List<Triple<Char, Int, Int>>)

    /** Voice / kit / mixer bridge calls (the sound-relevant non-note JNI surface), in call order. Diagnostic and report calls excluded. */
    private val voiceCall = Regex("native(Sf)?(Set|Pin|Apply|Bind|Select|Resolve|Drum|Program|Preset|Mixer|Controller|Bank).*")
    private val diagCall = Regex(".*(Report|Latency|Probe|Pb0|Pb1a|Pa|Diag|Mark|Capture|Chord|Status|Session|Tick).*")

    private fun run(st: ParsedStyle, minimal: Boolean, fastChords: Boolean): Run {
        val tempo = st.defaultTempoBpm.takeIf { it > 0 } ?: 120
        val bar = st.meter.numerator * 60_000L / tempo
        val port = FakePort(0, true, true)
        assertTrue(DiagMinimal.set(minimal, port))
        DebugLog.clear(); DiagMinimal.resetCounters()
        val r = RtRig(true, tempo, st)
        try {
            r.wireProductionMixerOutput()
            r.brain.setAcmpEnabled(true); r.brain.setLeftVoiceEnabled(false); r.brain.setAutoFill(true); r.settle(30)
            r.brain.selectSection(ArrangerSection.MainA)
            val chords = listOf(listOf(36, 40, 43), listOf(33, 36, 40), listOf(29, 33, 36), listOf(31, 35, 38))   // C Am F G
            var held = chords[0]; held.forEach { r.noteOn(it, 90) }; r.settle(60)
            r.brain.startStop()
            if (fastChords) r.settle(bar * 3 / 32)   // chord keys land between 16th-note grid points (no race with a scheduled onset)
            fun chordsFor(bars: Int) { if (!fastChords) { r.settle(bar * bars); return }
                repeat(bars * 2) { i -> r.settle(bar / 2); held.forEach { r.noteOff(it) }; held = chords[(i + 1) % 4]; held.forEach { r.noteOn(it, 90) } } }
            chordsFor(2)
            r.brain.selectMainVariation(ArrangerSection.MainB); chordsFor(3)     // AutoFill -> Fill -> Main B
            r.brain.selectMainVariation(ArrangerSection.MainA); chordsFor(3)     // Fill -> Main A
            val cut = System.nanoTime() - 400_000_000L                           // compare only events well before STOP
            r.brain.startStop(); r.settle(300)
            val voice = Mockito.mockingDetails(r.bridge).invocations
                .filter { voiceCall.matches(it.method.name) && !diagCall.matches(it.method.name) }
                .map { it.method.name + it.arguments.joinToString(",", "(", ")") }
            return Run(r.engineEvents.filter { it.t < cut }.sortedBy { it.t }.map { Triple(it.kind, it.ch, it.note) },
                r.usbAll.filter { it.t < cut }.sortedBy { it.t }.map { Triple(it.status, it.d1, it.d2) }, voice,
                DebugLog.getFullAll().map { it.substringAfter("] ") }, r.oracle.stuck().values.sum(), r.oracle.orphanOffs,
                r.engineEvents.sortedBy { it.t }.map { Triple(it.kind, it.ch, it.note) })
        } finally { r.close(); DiagMinimal.set(false, port) }
    }

    private fun hot(r: Run) = r.log.count { l -> DiagMinimal.HOT.any { l.startsWith(it) } }

    /** G1a (deterministic): one held chord through Main A -> Fill -> Main B -> Fill -> Main A. Strict identity. */
    @Test fun transitionsIdenticalOffVsOn() {
        val st = style()
        val off = run(st, false, false); val on = run(st, true, false); val off2 = run(st, false, false)
        val n = minOf(off.engine.size, on.engine.size); val m = minOf(off.wire.size, on.wire.size)
        println("DIAGMIN_RT transitions engineEvents off=${off.engine.size} on=${on.engine.size} off2=${off2.engine.size} wire off=${off.wire.size} on=${on.wire.size} " +
            "voiceCalls off=${off.voice.size} on=${on.voice.size} logLines off=${off.log.size} on=${on.log.size} hotLines off=${hot(off)} on=${hot(on)}")
        assertTrue("enough events", n > 200 && m > 200)
        assertTrue("same count within the cut (+-2 boundary events)", Math.abs(off.engine.size - on.engine.size) <= 2)
        assertEquals("engine NOTE ON/OFF identical, same order", off.engine.take(n), on.engine.take(n))
        assertEquals("MIDI OUT bytes identical, same order", off.wire.take(m), on.wire.take(m))
        assertTrue("voice/kit calls observed", off.voice.isNotEmpty())
        assertEquals("control: OFF repeatable (voice/kit calls)", off.voice, off2.voice)
        assertEquals("voice / kit / mixer bridge calls identical, same order", off.voice, on.voice)
        assertTrue("no stuck note, no orphan OFF (OFF)", off.stuck == 0 && off.orphanOffs == 0L)
        assertTrue("no stuck note, no orphan OFF (ON)", on.stuck == 0 && on.orphanOffs == 0L)
        assertTrue("OFF logs HOT lines", hot(off) > 0)
        assertEquals("ON: no HOT line reaches DebugLog", 0, hot(on))
    }

    /**
     * G1b: chord change every half bar during the same tour. The chord keys arrive on a wall clock (as from a real player), so even
     * two OFF runs differ in WHERE a chord lands relative to the Style ticks, and how many notes are retargeted (OFF vs OFF2 control).
     * A per-channel pitch-set equality was tried and dropped: on a slower host the OFF vs OFF2 CONTROL itself differed, so it measured
     * timing, not MINIMAL. Asserted instead (timing-independent): the same voice/kit calls in the same order, NOTE ON/OFF balanced
     * (no stuck, no orphan), the same channels sounding, the same MIDI OUT status bytes. Event counts, pitch sets and the first
     * divergence index (ON vs OFF and the OFF2 control) are printed as evidence, not asserted.
     */
    @Test fun fastChordsSameOutcomeOffVsOn() {
        val st = style()
        val off = run(st, false, true); val on = run(st, true, true); val off2 = run(st, false, true)
        fun firstDiff(a: List<Triple<Char, Int, Int>>, b: List<Triple<Char, Int, Int>>): Int { var i = 0; while (i < minOf(a.size, b.size) && a[i] == b[i]) i++; return i }
        fun pitches(r: Run) = r.all.filter { it.first == 'O' }.groupBy { it.second }.mapValues { e -> e.value.map { it.third }.toSortedSet() }.toSortedMap()
        fun kinds(r: Run) = r.wire.groupBy { it.first }.keys.toSortedSet()
        val dOn = firstDiff(off.engine, on.engine); val dCtl = firstDiff(off.engine, off2.engine)
        println("DIAGMIN_RT fastChords engineEvents off=${off.engine.size} on=${on.engine.size} off2=${off2.engine.size} firstDiff offVsOn=$dOn offVsOff2(control)=$dCtl " +
            "voiceCalls off=${off.voice.size} on=${on.voice.size} logLines off=${off.log.size} on=${on.log.size} hotLines off=${hot(off)} on=${hot(on)}")
        assertTrue("enough events", off.engine.size > 300 && on.engine.size > 300)
        assertEquals("voice / kit / mixer bridge calls identical, same order", off.voice, on.voice)
        assertEquals("control: OFF repeatable (voice/kit calls)", off.voice, off2.voice)
        println("DIAGMIN_RT fastChords pitchSetsEqual offVsOn=${pitches(off) == pitches(on)} offVsOff2(control)=${pitches(off) == pitches(off2)}")
        assertEquals("same channels sounding", pitches(off).keys, pitches(on).keys)
        assertEquals("control: same channels sounding OFF vs OFF2", pitches(off).keys, pitches(off2).keys)
        assertEquals("same MIDI OUT status bytes", kinds(off), kinds(on))
        for (r in listOf(off, on, off2)) assertTrue("NOTE ON/OFF balanced: no stuck note (${r.stuck}), no orphan OFF (${r.orphanOffs})", r.stuck == 0 && r.orphanOffs == 0L)
        assertTrue("OFF logs HOT lines", hot(off) > 0)
        assertEquals("ON: no HOT line reaches DebugLog", 0, hot(on))
    }
}
