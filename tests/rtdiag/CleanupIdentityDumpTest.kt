package com.yourapp.rtdiag

import com.yourapp.yamahaarranger.arranger.ArrangerSection
import com.yourapp.yamahaarranger.style.ParsedStyle
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.mockito.Mockito
import java.io.File
import java.security.MessageDigest

/**
 * DIAGNOSTICS CLEANUP identity on the PRODUCTION chain (RtRig: real ArrangerBrain + StyleSequencer + AudioEngineManager +
 * MidiInputManager, mock synth). Deterministic tour (one held chord): Main A -> AutoFill -> Main B -> Fill -> Main A. Writes the
 * engine NOTE ON/OFF sequence, the MIDI OUT bytes and the voice / kit / mixer bridge calls to CLEANUP_DUMP (if set) and prints their
 * SHA-256. Run on the trees before and after the cleanup: the dumps must be identical. HOST evidence only.
 */
class CleanupIdentityDumpTest {
    private val voiceCall = Regex("native(Sf)?(Set|Pin|Apply|Bind|Select|Resolve|Drum|Program|Preset|Mixer|Controller|Bank).*")
    private val diagCall = Regex(".*(Report|Latency|Probe|Pb0|Pb1a|Pa|Diag|Mark|Capture|Chord|Status|Session|Tick).*")

    @Test fun dumpTransitionTour() {
        val st: ParsedStyle = StyleTsv.load().also { assumeTrue("style TSV not set", it != null) }!!
        val tempo = st.defaultTempoBpm.takeIf { it > 0 } ?: 120
        val bar = st.meter.numerator * 60_000L / tempo
        val r = RtRig(true, tempo, st)
        val text = try {
            r.wireProductionMixerOutput()
            r.brain.setAcmpEnabled(true); r.brain.setLeftVoiceEnabled(false); r.brain.setAutoFill(true); r.settle(30)
            r.brain.selectSection(ArrangerSection.MainA)
            listOf(36, 40, 43).forEach { r.noteOn(it, 90) }; r.settle(60)
            r.brain.startStop()
            r.settle(bar * 2)
            r.brain.selectMainVariation(ArrangerSection.MainB); r.settle(bar * 3)
            r.brain.selectMainVariation(ArrangerSection.MainA); r.settle(bar * 3)
            val cut = System.nanoTime() - 400_000_000L
            r.brain.startStop(); r.settle(300)
            val engine = r.engineEvents.filter { it.t < cut }.sortedBy { it.t }.map { "E ${it.kind} ${it.ch} ${it.note}" }
            val wire = r.usbAll.filter { it.t < cut }.sortedBy { it.t }.map { "W ${it.status} ${it.d1} ${it.d2}" }
            val voice = Mockito.mockingDetails(r.bridge).invocations
                .filter { voiceCall.matches(it.method.name) && !diagCall.matches(it.method.name) }
                .map { "V " + it.method.name + it.arguments.joinToString(",", "(", ")") }
            (engine + wire + voice).joinToString("\n")
        } finally { r.close() }
        System.getenv("CLEANUP_DUMP")?.let { File(it).writeText(text) }
        val sha = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        println("CLEANUP_IDENTITY lines=${text.lines().size} engine=${text.lines().count { it.startsWith("E ") }} wire=${text.lines().count { it.startsWith("W ") }} voice=${text.lines().count { it.startsWith("V ") }} sha256=$sha")
    }
}
