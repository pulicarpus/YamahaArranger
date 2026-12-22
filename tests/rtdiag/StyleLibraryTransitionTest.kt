package com.yourapp.rtdiag

import com.yourapp.yamahaarranger.arranger.ArrangerSection
import com.yourapp.yamahaarranger.style.CasmPolicyModel
import com.yourapp.yamahaarranger.style.ParsedStyle
import com.yourapp.yamahaarranger.style.StyleMeter
import com.yourapp.yamahaarranger.style.StyleNoteEvent
import com.yourapp.yamahaarranger.style.StylePartModel
import com.yourapp.yamahaarranger.style.StyleSectionModel
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.mockito.Mockito
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * STYLE LIBRARY, section transitions on the PRODUCTION chain (RtRig: real ArrangerBrain + StyleSequencer + AudioEngineManager, mock synth).
 * For every Style in STYLE_LIB_LIST (file: one TSV path of the production C++ parser per line) each section is played twice: started
 * fresh, and reached through Main A -> Fill -> Main B -> Fill -> Main C -> ... -> Main A. Every NOTE_ON of the first bar carries the
 * channel state the synth has at that moment (preset, CC7, CC11); a transition may not lose, add, mute or re-voice a note.
 * Prints one `SLIB` row per Style with a difference and a summary. Styles are the user's own files and are never committed. HOST only.
 */
class StyleLibraryTransitionTest {
    /** Same reader as StyleTsv, for an explicit path. */
    private fun loadPath(path: String): ParsedStyle {
        val sections = linkedMapOf<String, StyleSectionModel>(); var ppq = 480; var name = ""; var len = 0
        var parts = ArrayList<StylePartModel>(); var events = ArrayList<StyleNoteEvent>(); var policies = ArrayList<CasmPolicyModel>(); var partName: String? = null
        fun closePart() {
            val n = partName ?: return; var msb = 0; var lsb = 0; var program = -1
            events.filter { it.tick == 0 }.forEach { e -> when { e.isControlChange && e.note == 0 -> msb = e.velocity; e.isControlChange && e.note == 32 -> lsb = e.velocity; e.isProgramChange -> program = e.note } }
            parts += StylePartModel(n, events, policies.firstOrNull(), policies, program, msb, lsb); events = ArrayList(); policies = ArrayList(); partName = null
        }
        fun closeSection() { closePart(); if (name.isNotEmpty()) sections[name] = StyleSectionModel(name, len, parts); parts = ArrayList() }
        File(path).readLines(Charsets.ISO_8859_1).forEach { line ->
            val f = line.split('\t')
            when (f[0]) {
                "PPQ" -> ppq = f[1].toInt(); "S" -> { closeSection(); name = f[1]; len = f[2].toInt() }; "P" -> { closePart(); partName = f.getOrElse(1) { "" }.trim() }
                "C" -> policies += CasmPolicyModel(f[1].toInt(), f[2].toInt(), f[3].trim(), f[4].toInt(), f[5].toInt(), f[6].toInt(), f[7].toInt(), f[8].toInt(), f[9].toInt(), f[10].toInt(), f[11].toInt(), f[12] == "1", f[13].toLong(), f[14].toInt(), f[15].toInt())
                "E" -> { val st = f[2].toInt(); if (st in 0x80..0xEF) events += StyleNoteEvent(f[1].toInt(), (st and 0xF0) == 0x90 && f[4].toInt() > 0, f[3].toInt(), f[4].toInt(), st and 0x0F, st) }
            }
        }
        closeSection(); return ParsedStyle(System.getenv("SGAP_STYLE_NAME") ?: "ROSITA.STY", ppq, sections, emptyMap(), 120)
    }
    private data class N(val pos: Int, val ch: Int, val note: Int, val preset: String, val cc7: Int, val cc11: Int)
    private val tempo = 280
    private val mains = listOf(ArrangerSection.MainA, ArrangerSection.MainB, ArrangerSection.MainC, ArrangerSection.MainD)
    private val fills = listOf(ArrangerSection.FillAA, ArrangerSection.FillBB, ArrangerSection.FillCC, ArrangerSection.FillDD)

    private fun notes(r: RtRig): List<Pair<Long, N>> {
        val preset = HashMap<Int, String>(); val v = HashMap<Int, Int>(); val x = HashMap<Int, Int>(); val out = ArrayList<Pair<Long, N>>()
        for (i in Mockito.mockingDetails(r.bridge).invocations) { val a = i.arguments
            when (i.method.name) {
                "nativeSetChannelPreset", "nativeSetChannelPresetWithName" -> preset[a[0] as Int] = "${a[1]}:${a[2]}"
                "nativeSetChannelMixer" -> { v[a[0] as Int] = a[1] as Int; x[a[0] as Int] = a[3] as Int }
                "nativeSetChannelExpression" -> x[a[0] as Int] = a[1] as Int
                "nativeSfNoteOnStyleChannel" -> { val c = a[0] as Int; out += (a[6] as Long) to N(0, c, a[1] as Int, preset[c] ?: "-", v[c] ?: -1, x[c] ?: -1) }
            } }
        return out
    }
    /** voice installs per group between two style notes, as "installs/really changed" (first group = START) */
    private fun bursts(r: RtRig): List<String> {
        val cur = HashMap<Int, String>(); val out = ArrayList<String>(); var n = 0; var ch = 0
        fun close() { if (n > 0) out += "$n/$ch"; n = 0; ch = 0 }
        for (i in Mockito.mockingDetails(r.bridge).invocations) when (i.method.name) {
            "nativeSetChannelPreset", "nativeSetChannelPresetWithName" -> { val a = i.arguments; if ((a[0] as Int) > 3) { val v = "${a[1]}:${a[2]}"; n++; if (cur.put(a[0] as Int, v) != v) ch++ } }
            "nativeSfNoteOnStyleChannel" -> close()
        }
        close(); return out
    }
    private fun rig(path: String): Triple<RtRig, Long, Long> {
        val num = System.getenv("STYLE_LIB_METER_3_4")?.let { File(it).readLines().toSet() } ?: emptySet()
        val s = loadPath(path).let { if (path in num) it.copy(meter = StyleMeter(3, 4, it.ppq)) else it }
        val bar = s.ppq * 4L * s.meter.numerator / s.meter.denominator
        val r = RtRig(false, tempo, s); r.brain.setTempo(tempo); r.brain.setAcmpEnabled(true); r.brain.setLeftVoiceEnabled(false); r.brain.setAutoFill(true)
        return Triple(r, bar, bar * 60_000_000L / tempo / s.ppq)   // bar in ticks, bar in microseconds
    }
    private fun firstBar(all: List<Pair<Long, N>>, start: Long, bar: Long) = all.filter { it.first in start until start + bar }.map { it.second.copy(pos = (it.first - start).toInt()) }

    private fun one(path: String): String? {
        // fresh start of every section
        val fresh = HashMap<ArrangerSection, List<N>>()
        for (sec in mains + fills) {
            val (r, bar, us) = rig(path)
            try { r.brain.selectSection(sec); listOf(36, 40, 43).forEach { r.noteOn(it) }; r.settle(60); r.brain.startStop(); r.settle(us / 1000 + 60); fresh[sec] = firstBar(notes(r), 0, bar); r.brain.startStop() } finally { r.close() }
        }
        val (r, bar, us) = rig(path); val diffs = ArrayList<String>(); var late = 0.0; var cmp = 0
        try {
            r.brain.selectSection(ArrangerSection.MainA); listOf(36, 40, 43).forEach { r.noteOn(it) }; r.settle(60); r.brain.startStop(); val t0 = System.nanoTime()
            fun until(bars: Double) { val d = t0 + (bars * us * 1000).toLong() - System.nanoTime(); if (d > 0) Thread.sleep(d / 1_000_000) }
            val plan = ArrayList<Triple<Long, ArrangerSection, ArrangerSection>>(); var b = 0; var from = ArrangerSection.MainA
            for (to in mains.drop(1) + ArrangerSection.MainA) { until(b + 0.5); r.brain.selectMainVariation(to); val f = fills[mains.indexOf(to)]; plan += Triple(b + 1L, f, from); plan += Triple(b + 2L, to, f); b += 2; from = to }
            until(b + 1.1); val all = notes(r)
            for ((at, sec, prev) in plan) {
                // which Fill the Brain chose is its own rule: accept the one whose authored notes match best
                val got = firstBar(all, at * bar, bar); val cand = if (sec in fills) fills else listOf(sec)
                val want = cand.map { fresh[it]!! }.minByOrNull { w -> val m = w.groupingBy { Triple(it.pos, it.ch, it.note) }.eachCount(); val g = got.groupingBy { Triple(it.pos, it.ch, it.note) }.eachCount(); (m.keys + g.keys).sumOf { k -> Math.abs((m[k] ?: 0) - (g[k] ?: 0)) } }!!
                val key = { n: N -> Triple(n.pos, n.ch, n.note) }; val gm = got.groupBy(key); val wm = want.groupBy(key); cmp += want.size
                val lost = wm.filter { (k, l) -> (gm[k]?.size ?: 0) < l.size }.keys; val extra = gm.filter { (k, l) -> (wm[k]?.size ?: 0) < l.size }.keys
                val pairs = wm.keys.intersect(gm.keys).map { wm[it]!!.last() to gm[it]!!.last() }
                val voice = pairs.filter { it.first.preset != it.second.preset }; val quiet = pairs.filter { it.second.cc7 * it.second.cc11 * 2 < it.first.cc7 * it.first.cc11 }
                if (lost.isNotEmpty() || extra.isNotEmpty() || voice.isNotEmpty() || quiet.isNotEmpty()) diffs += "$prev>$sec lost=${lost.size}/${want.size}${lost.take(2)} extra=${extra.size} wrongVoice=${voice.size}${voice.take(1).map { "ch${it.first.ch} ${it.first.preset}=>${it.second.preset}" }} tooQuiet=${quiet.size}${quiet.take(1).map { "ch${it.first.ch} cc11 ${it.first.cc11}=>${it.second.cc11}" }}"
            }
            println("SLIB CALLS ${File(path).name} " + bursts(r).joinToString(","))
            r.brain.startStop(); r.settle(80); val st = r.oracle.stuck().values.sum(); if (st != 0) diffs += "stuck=$st"
        } finally { r.close() }
        total.addAndGet(cmp.toLong())
        return if (diffs.isEmpty()) null else diffs.joinToString(" ; ")
    }
    private val total = java.util.concurrent.atomic.AtomicLong()

    @Test fun transitionsKeepEveryNoteOfTheLibrary() {
        val list = System.getenv("STYLE_LIB_LIST"); assumeTrue("STYLE_LIB_LIST not set", list != null)
        val paths = File(list!!).readLines().filter { it.isNotBlank() }; val ex = Executors.newFixedThreadPool((System.getenv("STYLE_LIB_JOBS") ?: "10").toInt())
        val bad = java.util.concurrent.atomic.AtomicInteger(); val err = java.util.concurrent.atomic.AtomicInteger()
        for (p in paths) ex.submit { val name = File(p).bufferedReader(Charsets.ISO_8859_1).readLine().substringAfterLast('/')
            try { one(p)?.let { bad.incrementAndGet(); println("SLIB $name | $it") } } catch (e: Throwable) { err.incrementAndGet(); println("SLIB $name | ERROR $e") } }
        ex.shutdown(); ex.awaitTermination(2, TimeUnit.HOURS)
        println("SLIB SUMMARY styles=${paths.size} withDifference=${bad.get()} errors=${err.get()} notesCompared=${total.get()}")
    }
}
