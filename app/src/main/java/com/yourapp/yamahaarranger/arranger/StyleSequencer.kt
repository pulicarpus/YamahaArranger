package com.yourapp.yamahaarranger.arranger

import kotlinx.coroutines.currentCoroutineContext
import com.yourapp.yamahaarranger.audio.AudioEngineManager
import com.yourapp.yamahaarranger.chord.ChordQuality
import com.yourapp.yamahaarranger.chord.DetectedChord
import com.yourapp.midi.MidiInputManager
import com.yourapp.yamahaarranger.style.CasmPolicyModel
import com.yourapp.yamahaarranger.style.StyleNoteEvent
import com.yourapp.yamahaarranger.style.StyleSectionModel
import com.yourapp.yamahaarranger.style.StyleChannelOverride
import com.yourapp.yamahaarranger.style.StylePartModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import java.util.concurrent.atomic.AtomicLong

class StyleSequencer(private val audioEngine: AudioEngineManager, private val midiInputManager: MidiInputManager, private val scope: CoroutineScope) {
    private var playbackJob:Job?=null
    private var r23LastJob:Job?=null
    fun setDrumABMode(resolved:Boolean):Boolean = lifecycle {
        if(playbackJob?.isActive==true || r23LastJob?.isCompleted==false)return@lifecycle false
        if(!audioEngine.setDrumABMode(resolved))return@lifecycle false
        appliedChannelStates.remove(8);appliedChannelStates.remove(9);lastAppliedSection=""
        true
    }
    private fun applyDrumAB(section:StyleSectionModel,ch:Int,msb:Int?,lsb:Int?,pc:Int,source:String) {
        val kit=DrumKitShadowRuntime.resolveAB(section,ch,msb,lsb,pc,source)?.kit
        // An unresolved request invalidates the prior binding; no implicit Prime fallback.
        audioEngine.bindDrumAB(ch,kit?.pdta.orEmpty(),kit?.bank?:-1,kit?.pc?:-1,section.name)
    }
    // Musical position is integrated at each tempo change, never re-scaled from
    // the playback anchor. This monitor protects clock arithmetic only: no
    // native/MIDI calls, callbacks, delay or lifecycle monitor acquisition.
    private val musicalClockLock = Any()
    private data class TempoSegment(val nanos: Long, val quarters: Double, val bpm: Int)
    private class TempoClock(val anchor: Long, bpm: Int) {
        val segments = arrayListOf(TempoSegment(anchor, 0.0, bpm))
    }
    private var tempoClock: TempoClock? = null
    private var tempoRevision = 0L
    @Volatile var tempoBpm:Int=120
        set(value) {
            synchronized(musicalClockLock) {
                val now = System.nanoTime()
                val clock = ensureTempoClock()
                val bpm = value.coerceIn(20, 280)
                if (masterClockStartedAtNanos != 0L && clock.segments.last().bpm != bpm) {
                    val previous = clock.segments.last()
                    val quarters = previous.quarters +
                        (now - previous.nanos).coerceAtLeast(0L) * previous.bpm / 60_000_000_000.0
                    clock.segments.add(TempoSegment(now, quarters, bpm))
                    tempoRevision++
                }
                field = value
            }
            // A suspended worker recalculates its event and transition deadline.
            wakeMusicalClock()
        }

    private fun ensureTempoClock(): TempoClock {
        val anchor = masterClockStartedAtNanos
        val existing = tempoClock
        if (existing != null && existing.anchor == anchor) return existing
        return TempoClock(anchor, tempoBpm.coerceIn(20, 280)).also { tempoClock = it }
    }

    private fun tickDeadlineNanos(tick: Long, ppq: Int,
        clock: TempoClock = synchronized(musicalClockLock) { ensureTempoClock() }): Long = synchronized(musicalClockLock) {
        val resolution = ppq.coerceAtLeast(1)
        val quarters = tick.toDouble() / resolution
        // Retain the original mapping for already admitted/past ticks as well
        // as the latest segment for future ticks (including pending NextBar).
        var lo = 0
        var hi = clock.segments.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (clock.segments[mid].quarters <= quarters) lo = mid else hi = mid - 1
        }
        val segment = clock.segments[lo]
        segment.nanos + ((tick - segment.quarters * resolution) *
            (60_000_000_000.0 / (segment.bpm.toDouble() * resolution))).toLong()
    }
    var currentChord:DetectedChord?=null
        set(value){
            f12Timing.record(7,f12Timing.begin(),0,0,true,tick=value?.rootNote?:-1)
            val old=field
            field=value
            if(value!=null) awaitChord=false
            when {
                old==null&&value!=null -> {
                    // The first detected chord must immediately retarget notes that
                    // started while the arranger was still in the no-chord state.
                    handleChordChange(value,old)
                    com.yourapp.yamahaarranger.ui.DebugLog.add("🎹 FIRST CHORD: " + value.rootNote + " " + value.quality)
                }
                old!=null&&value!=null&&old!=value -> handleChordChange(value,old)
                old!=null&&value==null -> handleNoChord()
            }
        }
    private var loopCount=0
    @Volatile private var barClockStartedAtNanos: Long = 0L
    private var voiceMap:Map<Int,String> = emptyMap()
    private var lastAppliedSection=""
    private var lockedChannels:Set<Int> = emptySet()
    private val channelOverrides = mutableMapOf<Int, StyleChannelOverride>()
    // CPV manual voice pins (internal sound only) and the last style request per channel,
    // so removing a pin restores the style's own voice immediately.
    private val voicePins = mutableMapOf<Int, com.yourapp.yamahaarranger.style.StyleVoicePin>()
    // Style Voice Editor. voicePins above is the part-wide desire; these add the section level and the
    // external (MIDI OUT) voices. Priority everywhere: section-specific, then part-wide, then the Style.
    private val sectionVoicePins = mutableMapOf<String, MutableMap<Int, com.yourapp.yamahaarranger.style.StyleVoicePin>>()
    private val installedPins = mutableMapOf<Int, com.yourapp.yamahaarranger.style.StyleVoicePin>()
    private val partExternal = mutableMapOf<Int, com.yourapp.yamahaarranger.style.ExternalVoice>()
    private val sectionExternal = mutableMapOf<String, MutableMap<Int, com.yourapp.yamahaarranger.style.ExternalVoice>>()
    // Style Voice Editor V2: octave shift per melodic part and drum/kendang note maps. Same priority everywhere:
    // section-specific, then part-wide, then the Style. All reads and writes happen under the Style monitor.
    private val partOctave = mutableMapOf<Int, Int>()
    private val sectionOctave = mutableMapOf<String, MutableMap<Int, Int>>()
    private val partDrumMap = mutableMapOf<Int, Map<Int, Int>>()                              // key = (channel shl 1) or output (0 internal, 1 MIDI OUT)
    private val sectionDrumMap = mutableMapOf<String, MutableMap<Int, Map<Int, Int>>>()
    @Volatile private var voiceSection = ""
    private data class StyleVoiceState(val section: StyleSectionModel, val program: Int, val bank: Int,
        val voiceName: String?, val drum: Boolean, val msb: Int?, val lsb: Int?, val source: String)
    private val lastStyleVoice = mutableMapOf<Int, StyleVoiceState>()
    
    private data class AppliedChannelState(
        val program: Int, val bank: Int, val volume: Int, val pan: Int,
        val expression: Int, val reverbSend: Int, val chorusSend: Int
    )
    private val appliedChannelStates = mutableMapOf<Int, AppliedChannelState>()

    private data class MixerState(
        var volume: Int = 127,
        var pan: Int = 64,
        var expression: Int = 127,
        var reverbSend: Int = 40,
        var chorusSend: Int = 0
    )
    private val mixerStates = Array(16) { MixerState() }
    private var styleBusTrim = 127
    fun setStyleBusTrim(value: Int) {
        styleBusTrim = value.coerceIn(0,127)
        for (channel in 8..15) {
            val state = mixerStates[channel]
            val effective = effectiveExpression(channel, state.expression)
            audioEngine.setChannelExpression(channel, effective)
            appliedChannelStates[channel]?.let { appliedChannelStates[channel] = it.copy(expression = effective) }
        }
    }
    private fun effectiveExpression(channel: Int, source: Int): Int =
        styleTrim(styleTrim(source, channelOverrides[channel]?.expression ?: 127), if(channel in 8..15) styleBusTrim else 127)

    private data class ActiveTransposedNote(
        val sourceChannel:Int,
        val sourceNote:Int,
        var destinationChannel:Int,
        var outputNote:Int,
        val velocity:Int,
        var policy:CasmPolicyModel,
        val policies:List<CasmPolicyModel>,
        val sourcePart:String, val sourceSection:String, val sourceBank:Int,
        val sourceHeaderPC:Int, val sourceTick:Long, val onId:Long,
        /** Octave shift captured at NOTE_ON: a held note keeps it through chord retargets, so ON and OFF always pair on the stored output pitch. */
        val octaveShift:Int = 0
    )
    /**
     * Master Transpose is a CHORD-TARGET transposition owned by ArrangerBrain: the detected chord is transposed before it
     * reaches [currentChord], so CASM (NTR/NTT/RTR, note limits, High Key) derives every part from the target chord exactly
     * as if that chord had been played. Nothing is added to Style output after CASM any more. This value is only a read-only
     * mirror of the ACTIVE transpose for diagnostics/tests; it never changes a pitch.
     */
    @Volatile private var masterTranspose=0
    fun setMasterTranspose(semitones:Int){ masterTranspose=semitones.coerceIn(-12,12) }
    fun masterTransposeValue():Int=masterTranspose
    /**
     * ACMP gate. false = drum-only: Rhythm (destinations resolved by [isDrumDestination]) keeps running, every harmonic part
     * (Bass/Chord/Pad/Phrase) is dropped at NOTE_ON. [awaitChord] keeps harmonic parts silent after OFF->ON until a valid
     * chord is applied, so the old chord is never silently reused.
     */
    @Volatile private var acmpHarmonyEnabled=true
    @Volatile private var awaitChord=false
    fun acmpHarmonyEnabled():Boolean=acmpHarmonyEnabled
    fun awaitingChord():Boolean=awaitChord
    fun setAcmpHarmony(enabled:Boolean){
        if(enabled==acmpHarmonyEnabled) return
        if(enabled){ awaitChord=currentChord==null; acmpHarmonyEnabled=true }
        else { acmpHarmonyEnabled=false; awaitChord=false; currentChord=null }
    }
    private val partPresence = StylePartPresence()
    fun partPresenceReport(style:com.yourapp.yamahaarranger.style.ParsedStyle):String = partPresence.report(style)
    private val chordTrace = ChordChangeDiagnostic()
    fun armChordDiagnostic() { audioEngine.armChordDiagnostic(); chordTrace.arm(); f12Timing.arm() }
    fun stopChordDiagnostic() { f12Timing.stop(); chordTrace.stop(); audioEngine.stopChordDiagnostic() }
    fun chordDiagnosticReport(): String = chordTrace.report()
    fun compactChordDiagnosticReport(): String = f12Timing.report()+chordTrace.compactReport()

    // One monitor for owner identity + complete NOTE_OFF/NOTE_ON lifecycle.
    // Tick waiting and the whole chord-change loop remain outside this lock.
    private val noteLifecycleLock=Any()
    // F12_TIMING_BEGIN
    private val f12Timing=F12Timing()
    // P1: the monitor now guards ONLY owner identity + the ledger. Engine/MIDI OUT/log work is staged (with per-key tickets) while the monitor is held and
    // executed by the same thread after the monitor is released (outermost lifecycle exit), strictly in ticket order per (channel,pitch).
    private val io=OrderedNoteIo()
    private inline fun <T> lifecycle(block:()->T):T {
        val batch=io.batch(); batch.depth++
        try {
            val requested=f12Timing.begin()
            return synchronized(noteLifecycleLock) {
                val acquired=if(requested!=0L) System.nanoTime() else 0L
                try { block() } finally { f12Timing.finish(0,requested,acquired) }
            }
        } finally {
            if(--batch.depth==0) io.flush(batch)
        }
    }
    private fun stageIo(dst:Int,note:Int,run:()->Unit){ val b=io.batch(); if(b.depth>0) io.stage(b,dst,note,run) else run() }
    private fun dlog(msg:String){ val b=io.batch(); if(b.depth>0) io.stageLog(b){ com.yourapp.yamahaarranger.ui.DebugLog.add(msg) } else com.yourapp.yamahaarranger.ui.DebugLog.add(msg) }
    // F12_TIMING_END
    private val activeTransposedNotes=mutableMapOf<String,ActiveTransposedNote>()
    private fun activeNoteSnapshot()=lifecycle { activeTransposedNotes.values.toList() }
    private fun activeNoteCount()=lifecycle { activeTransposedNotes.size }

    // Long-running diagnostic recorder for String/CASM lifecycle.
    private val traceSequence = AtomicLong(0L)
    private val stringTrace = ArrayDeque<String>()
    private val stringTraceLock = Any()
    private val stringTraceMaxEntries = 12000
    @Volatile private var stringTraceEnabled = false

    private fun stringTrace(message:String){
        if(!stringTraceEnabled)return
        val n=traceSequence.incrementAndGet()
        val line="#${n.toString().padStart(5,'0')} t=${System.currentTimeMillis()} $message"
        synchronized(stringTraceLock){
            if(stringTrace.size>=stringTraceMaxEntries)stringTrace.removeFirst()
            stringTrace.addLast(line)
        }
        com.yourapp.yamahaarranger.ui.DebugLog.add("🔬 $line")
    }

    fun setStringTraceEnabled(enabled:Boolean){
        stringTraceEnabled=enabled
        com.yourapp.yamahaarranger.ui.DebugLog.add("🔬 STRING TRACE ${if(enabled) "ON" else "OFF"}")
    }

    fun clearStringTrace(){
        synchronized(stringTraceLock){stringTrace.clear()}
        traceSequence.set(0L)
        com.yourapp.yamahaarranger.ui.DebugLog.add("🔬 STRING TRACE CLEARED")
    }

    fun dumpStringTrace(){
        val snapshot=synchronized(stringTraceLock){stringTrace.toList()}
        val fullText = buildString {
            appendLine("========== YAMAHA ARRANGER FULL STRING/CASM TRACE entries=${snapshot.size} active=${activeNoteCount()} chord=${currentChord?.rootNote}/${currentChord?.quality} ==========")
            snapshot.forEach { appendLine(it) }
            appendLine("========== TRACE END ==========")
        }
        com.yourapp.yamahaarranger.ui.DebugLog.setLongText(fullText)
        com.yourapp.yamahaarranger.ui.DebugLog.add("🔬 FULL TRACE READY: ${snapshot.size} entries — tap SEND LOG to send the complete trace")
        com.yourapp.yamahaarranger.ui.DebugLog.add("========== STRING TRACE BEGIN entries=${snapshot.size} active=${activeNoteCount()} chord=${currentChord?.rootNote}/${currentChord?.quality} ==========")
        snapshot.chunked(80).forEachIndexed{index,chunk->
            com.yourapp.yamahaarranger.ui.DebugLog.add("🔬 TRACE CHUNK ${index+1}/${(snapshot.size+79)/80}")
            chunk.forEach{com.yourapp.yamahaarranger.ui.DebugLog.add(it)}
        }
        com.yourapp.yamahaarranger.ui.DebugLog.add("========== STRING TRACE END entries=${snapshot.size} active=${activeNoteCount()} ==========")
    }


    fun setLockedChannels(channels:Set<Int>){lockedChannels=channels;com.yourapp.yamahaarranger.ui.DebugLog.add("🔒 Locked channels updated: $channels")}
    fun setChannelOverride(channel:Int, override:StyleChannelOverride){com.yourapp.yamahaarranger.audio.PcmSessionControls.observeMute(channel,override.muted);channelOverrides[channel]=override; appliedChannelStates.remove(channel);com.yourapp.yamahaarranger.ui.DebugLog.add("🎚 STYLE CH$channel: vol=${override.volume} prog=${override.program ?: "AUTO"} bank=${override.bank ?: "AUTO"} tr=${override.transpose} mute=${override.muted}")}
    fun channelOverride(channel:Int):StyleChannelOverride = channelOverrides[channel] ?: StyleChannelOverride()
    fun setChannelVolume(channel:Int, volume:Int){
        if(channel !in 4..15) return
        val v=volume.coerceIn(0,127)
        val old=channelOverride(channel)
        setChannelOverride(channel, old.copy(volume=v))
        applyEffectiveMixer(channel)
    }
    fun setChannelMute(channel:Int, muted:Boolean){
        if(channel !in 4..15) return
        val old=channelOverride(channel)
        setChannelOverride(channel, old.copy(muted=muted))
        applyEffectiveMixer(channel)
    }
    fun setChannelMixer(channel:Int, volume:Int, pan:Int?, expression:Int, reverbSend:Int?, chorusSend:Int?){
        if(channel !in 4..15) return
        val old=channelOverride(channel)
        val v=volume.coerceIn(0,127)
        val p=pan?.coerceIn(0,127)
        val e=expression.coerceIn(0,127)
        val r=reverbSend?.coerceIn(0,127)
        val ch=chorusSend?.coerceIn(0,127)
        val state = mixerStates[channel]
        val next=old.copy(volume=v,
            pan=if(p != null && p != (old.pan ?: state.pan)) p else old.pan,
            expression=e,
            reverbSend=if(r != null && r != (old.reverbSend ?: state.reverbSend)) r else old.reverbSend,
            chorusSend=if(ch != null && ch != (old.chorusSend ?: state.chorusSend)) ch else old.chorusSend)
        setChannelOverride(channel,next)
        applyEffectiveMixer(channel)
    }
    fun setChannelProgramOverride(channel:Int, program:Int, bank:Int){
        val old=channelOverride(channel)
        setChannelOverride(channel, old.copy(program=program.coerceIn(0,127), bank=bank.coerceIn(0,16383)))
    }
    private fun effectivePin(section:String, channel:Int): com.yourapp.yamahaarranger.style.StyleVoicePin? =
        sectionVoicePins[section]?.get(channel) ?: voicePins[channel]
    private fun effectiveExternal(section:String, channel:Int): com.yourapp.yamahaarranger.style.ExternalVoice? =
        sectionExternal[section]?.get(channel) ?: partExternal[channel]

    /** Make the native pin of [channel] match the effective pin of [section]. */
    private fun reconcilePin(channel:Int, section:String, restoreStyleVoice:Boolean): Boolean {
        val want = effectivePin(section, channel)
        val have = installedPins[channel]
        if(want==have) return true
        appliedChannelStates.remove(channel)
        if(want==null) {
            audioEngine.unpinStyleChannel(channel)
            installedPins.remove(channel)
            if(restoreStyleVoice) lastStyleVoice[channel]?.let { applyStyleVoice(channel,it) }
            com.yourapp.yamahaarranger.ui.DebugLog.add("CPV PIN released ch$channel; style voice restored")
            return true
        }
        val ok = audioEngine.pinStyleChannel(channel,want)
        if(ok) installedPins[channel]=want else installedPins.remove(channel)
        return ok
    }

    /** CPV: pin (or with null, release) the internal voice of one style channel 4..15 for every section. */
    fun setVoicePin(channel:Int, pin:com.yourapp.yamahaarranger.style.StyleVoicePin?):Boolean = lifecycle {
        if(channel !in 4..15) return@lifecycle false
        if(pin==null) {
            if(voicePins.remove(channel)==null) return@lifecycle true
            reconcilePin(channel,voiceSection,true)
            true
        } else {
            voicePins[channel]=pin
            if(sectionVoicePins[voiceSection]?.containsKey(channel)==true) true // the section-level pin still wins here
            else { appliedChannelStates.remove(channel); val ok=audioEngine.pinStyleChannel(channel,pin); if(ok) installedPins[channel]=pin else installedPins.remove(channel); ok }
        }
    }
    fun voicePin(channel:Int):com.yourapp.yamahaarranger.style.StyleVoicePin? = voicePins[channel]
    /** Style Voice Editor: internal voice for one section only (null releases). Melodic channels 4..7 excluded: Rhythm 8/9 stay with the Style. */
    fun setSectionVoicePin(section:String, channel:Int, pin:com.yourapp.yamahaarranger.style.StyleVoicePin?):Boolean = lifecycle {
        if(channel !in 10..15) return@lifecycle false
        if(pin==null) { sectionVoicePins[section]?.remove(channel); if(sectionVoicePins[section]?.isEmpty()==true) sectionVoicePins.remove(section) }
        else sectionVoicePins.getOrPut(section){mutableMapOf()}[channel]=pin
        if(section==voiceSection) reconcilePin(channel,section,pin==null) else true
    }
    fun sectionVoicePin(section:String, channel:Int) = sectionVoicePins[section]?.get(channel)

    /** Style Voice Editor: replace the Voice sent to MIDI OUT for a melodic channel. Internal sound is not touched. */
    fun setExternalVoice(section:String?, channel:Int, voice:com.yourapp.yamahaarranger.style.ExternalVoice?):Boolean = lifecycle {
        if(channel !in 10..15) return@lifecycle false
        if(voice!=null && (voice.msb !in 0..127 || voice.lsb !in 0..127 || voice.program !in 0..127)) return@lifecycle false
        if(section==null) { if(voice==null) partExternal.remove(channel) else partExternal[channel]=voice }
        else if(voice==null) { sectionExternal[section]?.remove(channel); if(sectionExternal[section]?.isEmpty()==true) sectionExternal.remove(section) }
        else sectionExternal.getOrPut(section){mutableMapOf()}[channel]=voice
        // Explicit user action: show the new effective Voice on the module at once, only for the part that is in use now.
        if(voiceSection.isNotEmpty() && (section==null || section==voiceSection)) resendMidiVoice(channel)
        true
    }
    fun externalVoice(section:String?, channel:Int) = if(section==null) partExternal[channel] else sectionExternal[section]?.get(channel)

    /**
     * Style Voice Editor V2: octave shift (-2..+2) of one melodic part (destination 10..15), part-wide ([section] null) or for one section.
     * Applied to the output pitch after CASM/NTT (chord root, RIGHT, LEFT and Master Transpose are untouched); null removes the entry.
     * A section-level 0 is kept: it overrides a part-wide shift for that section.
     */
    fun setOctaveShift(section:String?, channel:Int, octaves:Int?):Boolean = lifecycle {
        if(channel !in 10..15 || (octaves!=null && octaves !in -2..2)) return@lifecycle false
        if(section==null) { if(octaves==null || octaves==0) partOctave.remove(channel) else partOctave[channel]=octaves }
        else if(octaves==null) { sectionOctave[section]?.remove(channel); if(sectionOctave[section]?.isEmpty()==true) sectionOctave.remove(section) }
        else sectionOctave.getOrPut(section){mutableMapOf()}[channel]=octaves
        true
    }
    fun octaveShift(section:String?, channel:Int):Int = lifecycle { if(section==null) partOctave[channel]?:0 else sectionOctave[section]?.get(channel)?:0 }
    private fun effectiveOctave(section:String, channel:Int):Int = sectionOctave[section]?.get(channel) ?: partOctave[channel] ?: 0

    /**
     * Style Voice Editor V2: drum note map for Rhythm 1/2 (destination 8/9) on one output (0 = internal SF2, 1 = MIDI OUT).
     * [notes] maps the Style's own note to the note actually sent; unlisted notes play unchanged; null/empty removes the entry.
     * Only the pitch number changes: velocity, timing, duration and event order stay as authored.
     */
    fun setDrumMap(section:String?, channel:Int, output:Int, notes:Map<Int,Int>?):Boolean = lifecycle {
        if(channel !in 8..9 || output !in 0..1) return@lifecycle false
        if(notes!=null && notes.any { (k,v) -> k !in 0..127 || v !in 0..127 }) return@lifecycle false
        val key=(channel shl 1) or output
        if(section==null) { if(notes.isNullOrEmpty()) partDrumMap.remove(key) else partDrumMap[key]=notes.toMap() }
        else if(notes.isNullOrEmpty()) { sectionDrumMap[section]?.remove(key); if(sectionDrumMap[section]?.isEmpty()==true) sectionDrumMap.remove(section) }
        else sectionDrumMap.getOrPut(section){mutableMapOf()}[key]=notes.toMap()
        true
    }
    private fun mapDrumNote(section:String, channel:Int, output:Int, note:Int):Int {
        val key=(channel shl 1) or output
        return sectionDrumMap[section]?.get(key)?.get(note) ?: partDrumMap[key]?.get(note) ?: note
    }

    private fun resendMidiVoice(channel:Int) {
        midiInputManager.forgetSentVoice(channel) // explicit user action: send even if the module already holds this voice
        val ext = effectiveExternal(voiceSection,channel)
        if(ext!=null) { midiInputManager.sendProgramChange(channel,ext.program,ext.msb,ext.lsb); return }
        val v = lastStyleVoice[channel] ?: return
        if(v.drum) return
        midiInputManager.sendProgramChange(channel,v.program,(v.bank ushr 7).coerceIn(0,127),(v.bank and 127))
    }

    // ---- Style Voice Editor audition: test notes on one melodic style channel, only while the Style is stopped ----
    @Volatile private var auditionChannel = -1
    /**
     * Prepare [channel] for a test note: [pin] selects an internal preset; otherwise [original] (program, bank, name)
     * selects the Style's own request. [external] is sent to MIDI OUT as Bank/Program Change. Returns null on success,
     * else the reason it was refused. Nothing here is saved; [auditionEnd] puts the effective voice back.
     */
    fun auditionBegin(channel:Int, pin:com.yourapp.yamahaarranger.style.StyleVoicePin?, original:Triple<Int,Int,String?>?,
        external:com.yourapp.yamahaarranger.style.ExternalVoice?):String? = lifecycle {
        if(channel !in 8..15) return@lifecycle "Only Style parts can be auditioned; keyboard channels are left alone."
        if(playbackJob?.isActive==true) return@lifecycle "Stop the Style first: audition uses this part's own channel."
        if(auditionChannel!=-1) return@lifecycle "Another audition is still running."
        if(channel<10) {
            // Rhythm 1/2: internal kit only (never MIDI OUT). A candidate kit binds like a manual kit; "original" re-binds the
            // Style's own kit, which is only known once the Style has played.
            if(pin!=null) { if(!pin.drum || !audioEngine.pinStyleChannel(channel,pin)) return@lifecycle "That kit is not loaded or could not be bound, so it cannot be heard."; installedPins[channel]=pin }
            else if(original!=null) {
                val known = lastStyleVoice[channel] ?: return@lifecycle "Play the Style once so its own kit is known, or audition the replacement."
                audioEngine.unpinStyleChannel(channel); installedPins.remove(channel); applyStyleVoice(channel,known)
            }
            appliedChannelStates.remove(channel)
            auditionChannel=channel
            return@lifecycle null
        }
        if(pin!=null) {
            if(!audioEngine.pinStyleChannel(channel,pin)) return@lifecycle "That preset is not loaded, so it cannot be heard."
            installedPins[channel]=pin
        } else if(original!=null) {
            audioEngine.unpinStyleChannel(channel); installedPins.remove(channel)
            audioEngine.setChannelProgram(channel,original.first,original.second,original.third)
        }
        if(external!=null) { midiInputManager.forgetSentVoice(channel); midiInputManager.sendProgramChange(channel,external.program,external.msb,external.lsb) }
        appliedChannelStates.remove(channel)
        auditionChannel=channel
        null
    }
    /** One test note on the audition channel. Ignored unless that channel is owned by the audition and the Style is stopped. */
    fun auditionNote(channel:Int, note:Int, on:Boolean) = lifecycle {
        if(channel!=auditionChannel || playbackJob?.isActive==true || note !in 0..127) return@lifecycle
        // Rhythm audition stays internal: no note goes to the external keyboard.
        if(on) { audioEngine.noteOnChannel(channel,note,0.7f); if(channel>=10) midiInputManager.sendNoteOn(channel,note,90) }
        else { audioEngine.noteOffChannel(channel,note); if(channel>=10) midiInputManager.sendNoteOff(channel,note) }
    }
    /** Return the channel to its effective voice (section pin, part-wide pin or the Style's request; same for MIDI OUT). */
    fun auditionEnd(channel:Int) = lifecycle {
        if(channel!=auditionChannel) return@lifecycle
        auditionChannel=-1
        audioEngine.unpinStyleChannel(channel); installedPins.remove(channel); appliedChannelStates.remove(channel)
        val want = effectivePin(voiceSection,channel)
        if(want!=null) { if(audioEngine.pinStyleChannel(channel,want)) installedPins[channel]=want }
        else lastStyleVoice[channel]?.let { applyStyleVoice(channel,it) }
        if(channel>=10) resendMidiVoice(channel)
    }

    /** Re-install every pin after an SF2 reload (native font ids change). */
    fun reapplyVoicePins():Map<Int,Boolean> = lifecycle {
        val channels = voicePins.keys + (sectionVoicePins[voiceSection]?.keys ?: emptySet())
        channels.associateWith { ch -> effectivePin(voiceSection,ch)?.let { pin -> audioEngine.pinStyleChannel(ch,pin).also { ok -> if(ok) installedPins[ch]=pin else installedPins.remove(ch) } } ?: false }
    }
    /** After an SF2 reload every native channel is reset: re-apply all style voices at the next section. */
    fun invalidateAppliedVoices() = lifecycle { appliedChannelStates.clear(); lastAppliedSection="" }
    /** A new style starts with no pins; its own saved pins are restored afterwards. */
    fun clearVoicePins() = lifecycle {
        installedPins.keys.toList().forEach { audioEngine.unpinStyleChannel(it); appliedChannelStates.remove(it) }
        voicePins.keys.toList().forEach { if(it !in installedPins) audioEngine.unpinStyleChannel(it) }
        voicePins.clear(); sectionVoicePins.clear(); installedPins.clear(); partExternal.clear(); sectionExternal.clear()
        partOctave.clear(); sectionOctave.clear(); partDrumMap.clear(); sectionDrumMap.clear()
        lastStyleVoice.clear(); voiceSection=""
    }
    private fun applyStyleVoice(channel:Int, v:StyleVoiceState) {
        if(v.drum && audioEngine.drumABResolved) applyDrumAB(v.section,channel,v.msb,v.lsb,v.program,v.source)
        else audioEngine.setChannelProgram(channel,v.program,v.bank,v.voiceName)
    }
    fun setVoiceMap(vm:Map<Int,String>){partPresence.reset();voiceMap=vm;lastAppliedSection="";com.yourapp.yamahaarranger.ui.DebugLog.add("🎼 Legacy VoiceMap received: ${vm.size}; CASM policy takes precedence")}
    private data class PendingSection(
        val section: StyleSectionModel,
        val ppq: Int,
        val loopLimit: Int,
        val onComplete: (() -> Unit)?,
        val onStart: (() -> Unit)? = null
    )

    private data class PendingTransition @JvmOverloads constructor(
        val sections: List<PendingSection>,
        val startTick: Long,
        val nextBarBoundary: Boolean = false
    )

    private val pendingSectionQueue = java.util.ArrayDeque<PendingSection>()
    // Broadcast: playback and a Brain quantization wait must both wake.
    private val musicalClockRevision = MutableStateFlow(0L)
    private fun wakeMusicalClock() {
        // A Main.immediate/Unconfined continuation may resume inline. Emit
        // after releasing the clock monitor, never under that monitor.
        musicalClockRevision.update { it + 1L }
    }
    private suspend fun waitForClockChange(revision: Long, waitMs: Long) {
        withTimeoutOrNull(waitMs) { musicalClockRevision.first { it != revision } }
    }
    @Volatile private var pendingTransition: PendingTransition? = null
    @Volatile private var masterClockStartedAtNanos: Long = 0L
    @Volatile private var masterTimelineTick: Long = 0L

    /**
     * Seamless section request.
     *
     * While Style is running, a new section is queued instead of cancelling
     * the current playback coroutine. The same musical clock therefore spans
     * Main -> Fill -> Main without an all-notes-off or clock reset.
     */
    /**
     * Queue a musical transition without stopping the current section.
     *
     * The transition starts on the next bar of the SAME master clock.
     * The current Main is allowed to finish exactly at that bar boundary,
     * then Fill and the target Main are consumed consecutively.
     */
    fun queueSeamlessTransition(
        sections: List<Pair<StyleSectionModel, Int>>,
        ppq: Int,
        numerator: Int,
        denominator: Int,
        onFinalSectionStarted: (() -> Unit)? = null
    ) {
        if (sections.isEmpty()) return
        if (playbackJob?.isActive != true) {
            val first = sections.first()
            startPlayback(first.first, ppq, first.second, null, seamless = true)
            if (sections.size > 1) {
                pendingTransition = PendingTransition(
                    sections.drop(1).map { PendingSection(it.first, ppq, it.second, null) },
                    startTick = first.first.lengthTicks.toLong().coerceAtLeast(0L)
                )
            }
            return
        }

        val currentTick = currentMasterTick(ppq)

        // Immediate/phase-continuous mode: the button press becomes the
        // transition point on the SAME master clock. The fill is not restarted
        // from tick 0; it is phase-aligned to the beat where the request lands.
        val queue = sections.mapIndexed { index, item ->
            val onStart = if (index == sections.lastIndex) onFinalSectionStarted else null
            PendingSection(item.first, ppq, item.second, null, onStart)
        }
        pendingTransition = PendingTransition(queue, currentTick)
        pendingSectionQueue.clear()
        wakeMusicalClock()

        com.yourapp.yamahaarranger.ui.DebugLog.add(
            "🎼 TRANSITION QUEUED: " +
                queue.joinToString(" → ") +
                " at current masterTick=$currentTick (phase continuous)"
        )
    }

    // Admit a known musical boundary now, rather than racing the worker
    // with a separate Brain timer at that boundary. Existing cleanup/ownership
    // and natural successor handling remain the outer loop's responsibility.
    fun queueScheduledTransition(
        sections: List<Pair<StyleSectionModel, Int>>, ppq: Int, startTick: Long,
        onFirstSectionStarted: (() -> Unit)? = null,
        onFinalSectionStarted: (() -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ): Boolean {
        if (sections.isEmpty() || startTick < 0L || playbackJob?.isActive != true) return false
        val queue = sections.mapIndexed { index, item ->
            PendingSection(item.first, ppq, item.second,
                if (index == sections.lastIndex) onComplete else null,
                { if (index == 0) onFirstSectionStarted?.invoke()
                  if (index == sections.lastIndex) onFinalSectionStarted?.invoke() })
        }
        pendingSectionQueue.clear()
        pendingTransition = PendingTransition(queue, startTick, nextBarBoundary = true)
        wakeMusicalClock()
        return true
    }

    // Narrow NextBar request: outside the unresolved first-beat window.
    // Existing Immediate/AutoFill and first-beat request paths remain unchanged.
    fun queueNextBarMain(section: StyleSectionModel, ppq: Int, numerator: Int,
        denominator: Int, onStarted: (() -> Unit)? = null): Boolean {
        if (playbackJob?.isActive != true || ppq <= 0) return false
        val beatTicks = ppq.toLong() * 4L / denominator.coerceAtLeast(1)
        val barTicks = beatTicks * numerator.coerceAtLeast(1)
        if (beatTicks <= 0L || barTicks <= 0L) return false
        val tick = currentMasterTick(ppq)
        if (tick % barTicks < beatTicks) return false
        pendingSectionQueue.clear()
        pendingTransition = PendingTransition(
            listOf(PendingSection(section, ppq, -1, null, onStarted)),
            (tick / barTicks + 1L) * barTicks, nextBarBoundary = true)
        wakeMusicalClock()
        return true
    }

    private suspend fun waitForNextBarOrEvent(absoluteTick: Long, ppq: Int, clock: TempoClock): Long? {
        while (true) {
            val revision: Long
            val boundaryTick: Long?
            val targetNanos: Long
            val boundaryNanos: Long?
            val now: Long
            synchronized(musicalClockLock) {
                revision = musicalClockRevision.value
                boundaryTick = pendingTransition?.startTick
                targetNanos = tickDeadlineNanos(absoluteTick, ppq, clock)
                boundaryNanos = boundaryTick?.let { tickDeadlineNanos(it, ppq, clock) }
                now = System.nanoTime()
            }
            if (boundaryNanos != null && now >= boundaryNanos) return boundaryTick
            if (now >= targetNanos) return null
            val wakeAt = if (boundaryNanos == null) targetNanos else minOf(targetNanos, boundaryNanos)
            val waitMs = (wakeAt - now) / 1_000_000L
            if (waitMs > 0L) waitForClockChange(revision, waitMs) else {
                // Preserve baseline's sub-millisecond event dispatch tolerance.
                // Future bar boundaries still require a suspended wait.
                if (boundaryNanos != null && boundaryNanos <= targetNanos) delay(1L)
                else return null
            }
        }
    }

    private fun currentMasterTick(ppq: Int): Long = synchronized(musicalClockLock) {
        if (masterClockStartedAtNanos == 0L || ppq <= 0) return@synchronized masterTimelineTick
        val segment = ensureTempoClock().segments.last()
        val quarters = segment.quarters +
            (System.nanoTime() - segment.nanos).coerceAtLeast(0L) * segment.bpm / 60_000_000_000.0
        (quarters * ppq).toLong().coerceAtLeast(masterTimelineTick)
    }

    /** Queue sections after the currently playing section finishes naturally. */
    fun queueAfterCurrentSection(
        sections: List<Pair<StyleSectionModel, Int>>,
        ppq: Int,
        onFinalSectionStarted: (() -> Unit)? = null
    ) {
        if (sections.isEmpty()) return
        pendingTransition = null
        pendingSectionQueue.clear()
        sections.forEachIndexed { index, (section, loopLimit) ->
            val onStart = if (index == sections.lastIndex) onFinalSectionStarted else null
            pendingSectionQueue.addLast(PendingSection(section, ppq, loopLimit, null, onStart))
        }
        com.yourapp.yamahaarranger.ui.DebugLog.add(
            "🎼 QUEUE AFTER CURRENT: " +
                sections.joinToString(" → ") { it.first.name } +
                " (active section is preserved)"
        )
    }

    fun playSeamless(section: StyleSectionModel, ppq: Int, loopLimit: Int = -1, onComplete: (() -> Unit)? = null) {
        if (playbackJob?.isActive == true) {
            pendingTransition = null
            pendingSectionQueue.clear()
            pendingSectionQueue.addLast(PendingSection(section, ppq, loopLimit, onComplete))
            com.yourapp.yamahaarranger.ui.DebugLog.add(
                "🎼 QUEUE seamless " + section.name + " (no cancel/no allNotesOff)"
            )
            return
        }
        startPlayback(section, ppq, loopLimit, onComplete, seamless = true)
    }

    private fun startPlayback(
        section: StyleSectionModel,
        ppq: Int,
        loopLimit: Int,
        onComplete: (() -> Unit)?,
        seamless: Boolean
    ) {
        if (!seamless) clearStringTrace()
        pendingSectionQueue.clear()
        pendingTransition = null
        synchronized(musicalClockLock) {
            masterClockStartedAtNanos = System.nanoTime()
            tempoClock = null
            ensureTempoClock()
        }
        masterTimelineTick = 0L
        barClockStartedAtNanos = masterClockStartedAtNanos
        stringTrace("TRACE_SESSION section=" + section.name + " ppq=" + ppq + " loopLimit=" + loopLimit + " seamless=" + seamless)
        com.yourapp.yamahaarranger.ui.DebugLog.add("🎼 SECTION " + section.name + ": continuous master clock")
        loopCount = 0
        if (lastAppliedSection != section.name) {
            applyVoicesFromCasm(section)
            lastAppliedSection = section.name
        }
        val noteCount = section.parts.sumOf { part -> part.events.count { isNoteEvent(it) } }
        com.yourapp.yamahaarranger.ui.DebugLog.add(
            "▶ PLAY " + section.name + ": parts=" + section.parts.size + ", events=" + section.parts.sumOf { it.events.size } + ", noteEvents=" + noteCount + ", loopLimit=" + loopLimit + ", seamless=" + seamless
        )

        playbackJob = scope.launch(Dispatchers.Default) {
            var active = PendingSection(section, ppq, loopLimit, onComplete)
            active.onStart?.invoke()
            var remainingLoops = loopLimit
            while (true) {
                val result = playOnce(active.section, active.ppq, masterTimelineTick, 0L)
                E343DrumNoteOff.releaseAll("SECTION_END ${active.section.name}") // experiment only; no-op when nothing is open
                masterTimelineTick = result.endTick
                barClockStartedAtNanos = masterClockStartedAtNanos

                if (result.interruptedByTransition) {
                    val transition = pendingTransition
                    pendingTransition = null
                    if (transition != null) {
                        // Release only notes owned by the outgoing section. This
                        // is deliberately NOT allNotesOff(): keyboard voices and
                        // unrelated channels remain untouched.
                        val outgoing = activeNoteSnapshot()
                        outgoing.forEach { releaseActive(it) }
                        if (outgoing.isNotEmpty()) {
                            com.yourapp.yamahaarranger.ui.DebugLog.add(
                                "🎼 TRANSITION: released " + outgoing.size + " outgoing style notes (no global allNotesOff)"
                            )
                        }

                        active = transition.sections.first()
                        active.onStart?.invoke()
                        remainingLoops = active.loopLimit
                        // The transition start is an absolute tick. Every section
                        // in the sequence is placed immediately after the previous
                        // one; no clock reset and no global note-off.
                        val rest = transition.sections.drop(1)
                        pendingSectionQueue.clear()
                        rest.forEach { pendingSectionQueue.addLast(it) }
                        loopCount = 0
                        if (lastAppliedSection != active.section.name) {
                            applyVoicesProbed(active.section)
                            lastAppliedSection = active.section.name
                        }
                        com.yourapp.yamahaarranger.ui.DebugLog.add(
                            "🎼 MASTER CLOCK → " + active.section.name + " at tick=" + masterTimelineTick
                        )
                        continue
                    }
                }

                if (remainingLoops > 0) remainingLoops--

                if (remainingLoops == 0) active.onComplete?.invoke()

                val queued = if (pendingSectionQueue.isEmpty()) null else pendingSectionQueue.removeFirst()
                if (queued != null) {
                    val previousSection = active.section.name // P1: owner of the notes still held at this natural boundary
                    active = queued
                    active.onStart?.invoke()
                    remainingLoops = queued.loopLimit
                    loopCount = 0
                    if (lastAppliedSection != active.section.name) {
                        applyVoicesProbed(active.section)
                        lastAppliedSection = active.section.name
                    }
                    com.yourapp.yamahaarranger.ui.DebugLog.add(
                        "🎼 MASTER CLOCK → " + active.section.name + " at tick=" + masterTimelineTick
                    )
                    // P1 (diagnostics/PSR_E343_MIDI_OUT_FILL_AUDIT.md F1/F2): a queued section starts after the previous one ended
                    // naturally. Notes of that section whose NOTE OFF lay at/after its end (dropped by the parser) are still in the
                    // ledger: release exactly those, at the boundary tick, as the transition path does. Same-section loops are untouched.
                    if (previousSection != active.section.name) {
                        awaitMusicalTick(masterTimelineTick, active.ppq, clockTempoRevision())
                        val outgoing = activeNoteSnapshot().filter { it.sourceSection == previousSection }
                        outgoing.forEach { releaseActive(it) }
                        if (outgoing.isNotEmpty()) com.yourapp.yamahaarranger.ui.DebugLog.add(
                            "🎼 SECTION END: released " + outgoing.size + " notes of " + previousSection + " (no global allNotesOff)")
                    }
                    continue
                }

                if (remainingLoops == 0) break
            }
            playbackJob = null
        }
    }

    fun play(section:StyleSectionModel,ppq:Int,loopLimit:Int=-1,onComplete:(()->Unit)?=null){
        stop()
        clearStringTrace()
        startPlayback(section, ppq, loopLimit, onComplete, seamless = false)
    }

    fun stop(){
        pendingSectionQueue.clear()
        pendingTransition = null
        r23LastJob=playbackJob ?: r23LastJob
        playbackJob?.cancel()
        playbackJob=null
        masterClockStartedAtNanos=0L
        masterTimelineTick=0L
        barClockStartedAtNanos=0L
        if(stringTraceEnabled && synchronized(stringTraceLock){stringTrace.isNotEmpty()}) dumpStringTrace()
        // New session identity: staged-but-unexecuted note commands of the old session are skipped, in-flight ones finish before the global kill.
        io.stopSession(noteLifecycleLock,{ activeTransposedNotes.clear() },{ audioEngine.allNotesOff(); E343DrumNoteOff.releaseAll("STOP"); midiInputManager.allNotesOff() })
        com.yourapp.yamahaarranger.ui.DebugLog.add("⏹ STOP")
    }

    fun queueNextSection(section:StyleSectionModel,ppq:Int)=playSeamless(section,ppq)

    // Capture a musical target at request time, not a wall-time delay. The
    // existing <=25ms admission window is preserved for the Brain caller.
    fun nextBarTargetTick(ppq: Int, numerator: Int = 4, denominator: Int = 4): Long? {
        if (masterClockStartedAtNanos == 0L || ppq <= 0) return null
        val beatTicks = ppq.toLong() * 4L / denominator.coerceAtLeast(1)
        val barTicks = beatTicks * numerator.coerceAtLeast(1)
        if (barTicks <= 0L) return null
        val tick = currentMasterTick(ppq)
        val barTick = tick / barTicks * barTicks
        val sinceBarNanos = System.nanoTime() - tickDeadlineNanos(barTick, ppq)
        val nextBarTick = if (sinceBarNanos in 0L..999_999L) barTick else barTick + barTicks
        val wait = (tickDeadlineNanos(nextBarTick, ppq) - System.nanoTime()) / 1_000_000L
        return if (wait <= 25L) null else nextBarTick
    }

    fun millisToNextBar(ppq: Int, numerator: Int = 4, denominator: Int = 4): Long {
        val tick = nextBarTargetTick(ppq, numerator, denominator) ?: return 0L
        return ((tickDeadlineNanos(tick, ppq) - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
    }

    fun clockTempoRevision(): Long = synchronized(musicalClockLock) { tempoRevision }

    // ---- METRONOME: read-only views of the musical clock. They change no state and send nothing. ----
    @Volatile private var loopOriginTickValue = 0L
    val loopOriginTick: Long get() = loopOriginTickValue
    /** True while a playback job exists (Style started and not stopped / ended). */
    fun clockRunning(): Boolean = masterClockStartedAtNanos != 0L && playbackJob?.isActive == true
    /** CLOCK_MONOTONIC time at which `tick` is due, honouring all tempo changes so far; null when no clock is running. */
    fun tickToNanos(tick: Long, ppq: Int): Long? = if (masterClockStartedAtNanos == 0L || ppq <= 0) null else tickDeadlineNanos(tick, ppq)
    fun masterTickNow(ppq: Int): Long = currentMasterTick(ppq)

    suspend fun awaitMusicalTick(tick: Long, ppq: Int, requestTempoRevision: Long) {
        val clock = synchronized(musicalClockLock) { ensureTempoClock() }
        while (true) {
            val revision = musicalClockRevision.value
            val remaining = tickDeadlineNanos(tick, ppq, clock) - System.nanoTime()
            if (remaining <= 0L) return
            // Preserve baseline sub-ms command admission for unchanged tempo.
            // After a real tempo change, reach the recalculated musical target
            // before posting the command. Same-BPM writes are only wake-ups.
            val waitMs = if (clockTempoRevision() == requestTempoRevision)
                remaining / 1_000_000L else (remaining - 1L) / 1_000_000L + 1L
            if (waitMs <= 0L) return
            waitForClockChange(revision, waitMs)
        }
    }

    private fun handleNoChord(){
        val captureId=chordTrace.begin("previous", "NONE", activeNoteCount())
        if(captureId!=0L) { f12Timing.chord(captureId); val markAt=f12Timing.begin(); audioEngine.markChordDiagnostic(captureId); f12Timing.finish(5,markAt,marker=true) }
        stringTrace("NO_CHORD active="+activeNoteCount())
        val snapshot=activeNoteSnapshot()
        snapshot.forEach{releaseActive(it)}
        if(snapshot.isNotEmpty())com.yourapp.yamahaarranger.ui.DebugLog.add("🎹 NO CHORD: released ${snapshot.size} held style notes")
    }

    private fun handleChordChange(newChord:DetectedChord,oldChord:DetectedChord?){
        val captureId=chordTrace.begin("${oldChord?.rootNote}/${oldChord?.quality}", "${newChord.rootNote}/${newChord.quality}",activeNoteCount())
        if(captureId!=0L) { f12Timing.chord(captureId); val markAt=f12Timing.begin(); audioEngine.markChordDiagnostic(captureId); f12Timing.finish(5,markAt,marker=true) }
        stringTrace("CHORD_CHANGE new="+newChord.rootNote+"/"+newChord.quality+" active="+activeNoteCount())
        if(activeNoteCount()==0){
            stringTrace("CHORD_CHANGE no-active-notes")
            return
        }
        val snapshot=activeNoteSnapshot()
        snapshot.forEach { retargetActive(it,newChord) }
    }

    private fun retargetActive(active:ActiveTransposedNote,newChord:DetectedChord):Unit=lifecycle {
        val eventId=if(chordTrace.active()) StyleAudioPathDiagnostic.nextId() else 0L
        val sourceKey="${active.sourceChannel}:${active.sourceNote}"
        if(activeTransposedNotes[sourceKey] !== active) {
            chordEvent(active,eventId,"STALE_OWNER_SKIP",-1)
            return@lifecycle
        }
        chordEvent(active,eventId,"ACTIVE",active.outputNote)
        stringTrace("ACTIVE src"+active.sourceChannel+":"+active.sourceNote+" dst="+active.destinationChannel+" note="+active.outputNote+" NTR="+(active.policy.ntr and 0x7f)+" NTT="+(active.policy.ntt and 0x7f)+" RTR="+(active.policy.rtr and 0x7f))
        val selectedPolicy=selectPolicy(active.policies,active.sourceNote,newChord)
        if(selectedPolicy==null){
            stringTrace("POLICY_MISS src"+active.sourceChannel+":"+active.sourceNote+" chord="+newChord.rootNote+"/"+newChord.quality+" -> RELEASE")
            chordEvent(active,eventId,"POLICY_MISS_RELEASE",-1)
            releaseActive(active,eventId)
            dlog(
                "🔇 CASM CHORD MUTE src${active.sourceChannel}:${active.sourceNote} chord=${newChord.rootNote}/${newChord.quality}"
            )
            return@lifecycle
        }
        chordTrace.record { "RETARGET_SELECT id=$eventId chordId=${chordTrace.chordId()} src=${active.sourceChannel} original=${active.sourceNote} oldDst=${active.destinationChannel} newDst=${selectedPolicy.destinationChannel} oldVoice='${active.policy.voiceName}' voice='${selectedPolicy.voiceName}' NTR=${selectedPolicy.ntr and 0x7f} NTT=${selectedPolicy.ntt and 0x7f} RTR=${selectedPolicy.rtr and 0x7f} locked=${selectedPolicy.destinationChannel in lockedChannels} muted=${channelOverrides[selectedPolicy.destinationChannel]?.muted} reserved=${selectedPolicy.destinationChannel in 0..3} decision=existing_policy_selected" }
        if(selectedPolicy.destinationChannel!=active.destinationChannel){
            chordOff(active,eventId,1,"DESTINATION_CHANGE_OFF")
            active.destinationChannel=selectedPolicy.destinationChannel
        }
        active.policy=selectedPolicy
        if(selectedPolicy.destinationChannel==13 || active.destinationChannel==13){
            stringTrace("RETARGET src"+active.sourceChannel+":"+active.sourceNote+" chord="+newChord.rootNote+"/"+newChord.quality+" dst="+selectedPolicy.destinationChannel+" NTR="+(selectedPolicy.ntr and 0x7f)+" NTT="+(selectedPolicy.ntt and 0x7f)+" RTR="+(selectedPolicy.rtr and 0x7f)+" range="+selectedPolicy.sourceNoteLow+"-"+selectedPolicy.sourceNoteHigh+" mask="+selectedPolicy.chordMuteMask)
        }
        dlog(
            "🎼 CASM RETARGET src${active.sourceChannel}:${active.sourceNote} chord=${newChord.rootNote}/${newChord.quality} → dst${selectedPolicy.destinationChannel} NTR=${selectedPolicy.ntr and 0x7f} NTT=${selectedPolicy.ntt and 0x7f} RTR=${selectedPolicy.rtr and 0x7f}"
        )
        val rtr=active.policy.rtr and 0x7f
        when(rtr){
            0->{chordEvent(active,eventId,"RTR_STOP",-1);releaseActive(active,eventId);dlog("🎹 RTR STOP src${active.sourceChannel}:${active.sourceNote}")}
            1->updateHeldPitch(active,newChord,rootOnly=false,retrigger=false,eventId=eventId)
            2->updateHeldPitch(active,newChord,rootOnly=true,retrigger=false,eventId=eventId)
            3->updateHeldPitch(active,newChord,rootOnly=false,retrigger=true,eventId=eventId)
            4->updateHeldPitch(active,newChord,rootOnly=true,retrigger=true,eventId=eventId)
            5->{chordEvent(active,eventId,"RTR_DEFERRED_NO_SEND",active.outputNote);dlog("ℹ RTR NOTE GENERATOR src${active.sourceChannel}:${active.sourceNote}: deferred")}
            else->updateHeldPitch(active,newChord,rootOnly=false,retrigger=true,eventId=eventId)
        }
    }

    private fun updateHeldPitch(active:ActiveTransposedNote,chord:DetectedChord,rootOnly:Boolean,retrigger:Boolean,eventId:Long){
        // Root-only keeps the held output octave (which already carries the part's octave shift); a full re-transform adds the shift captured at NOTE_ON.
        val base=if(rootOnly) rootPitchForHeld(active,chord) else CasmNoteTransformer.transform(active.sourceNote,chord,active.policy)?.plus(12*active.octaveShift)
        val target=base?.coerceIn(0,127)
        chordEvent(active,eventId,if(target==null) "TRANSFORM_NULL_NO_SEND" else if(target==active.outputNote) "UNCHANGED_NO_SEND" else "REPLACE",target?:-1)
        com.yourapp.yamahaarranger.audio.LatencyProbe.retargetDecision(target!=null&&target!=active.outputNote) // LATENCY_PROBE (observer)
        if(target==null||target==active.outputNote) return
        if(!retrigger)dlog("🎹 RTR PITCH SHIFT src${active.sourceChannel}:${active.sourceNote} ${active.outputNote}→$target (note replacement)")
        else dlog("🎹 RTR RETRIGGER src${active.sourceChannel}:${active.sourceNote} ${active.outputNote}→$target")
        chordOff(active,eventId,1,"REPLACEMENT_OFF")
        run {
            val dst=active.destinationChannel; val vel=active.velocity
            val traced=chordTrace.active(); val chordId=if(traced) chordTrace.chordId() else 0L
            val sc=active.sourceChannel; val sn=active.sourceNote; val bank=active.sourceBank; val tick=active.sourceTick
            stageIo(dst,target){
                if(traced) audioEngine.noteOnStyleChannel(dst,target,vel/127f,sc,sn,bank,tick,eventId,false,chordId,1)
                else audioEngine.noteOnChannel(dst,target,vel/127f)
                midiInputManager.sendNoteOn(dst,target,vel)
            }
        }
        active.outputNote=target
    }

    private fun chordEvent(active:ActiveTransposedNote,id:Long,stage:String,target:Int) {
        chordTrace.record { "RETARGET id=$id chordId=${chordTrace.chordId()} onId=${active.onId} section='${active.sourceSection}' part='${active.sourcePart}' src=${active.sourceChannel} original=${active.sourceNote} dst=${active.destinationChannel} oldOutput=${active.outputNote} output=$target velocity=${active.velocity} sourceBank=${active.sourceBank} sourceHeaderPC=${active.sourceHeaderPC} originTick=${active.sourceTick} voice='${active.policy.voiceName}' NTR=${active.policy.ntr and 0x7f} NTT=${active.policy.ntt and 0x7f} RTR=${active.policy.rtr and 0x7f} stage=$stage method=${if(stage=="REPLACE") "OFF_ON" else "decision_or_off"} ${if(stage=="ACTIVE") "" else chordOwnerEvidence(active.destinationChannel,active.outputNote,target,active.onId)}" }
    }
    // Read-only snapshot of the existing source ledger, never a voice count or
    // a deduplication/gate. Concurrent mutation makes evidence unknown.
    private fun chordOwnerEvidence(dst:Int,old:Int,target:Int,selfId:Long):String {
        if(dst!=11) return ""
        val snapshot=try { activeNoteSnapshot() } catch (_: RuntimeException) {
            return "oldPeers=-1 targetPeers=-1 owners='CONCURRENT_UNKNOWN'"
        }
        val peers=snapshot.filter { it.destinationChannel==dst && it.onId!=selfId }
        val targetPeers=peers.filter { it.outputNote==target }
        return "oldPeers=${peers.count { it.outputNote==old }} targetPeers=${targetPeers.size} owners='${targetPeers.take(4).joinToString(",") { "${it.sourceChannel}:${it.sourceNote}:${it.onId}" }}'"
    }
    /** Ledger decision made here (under the monitor); engine NOTE_OFF + MIDI OUT NOTE_OFF are staged as ONE ordered command. */
    private fun chordOff(active:ActiveTransposedNote,id:Long,operation:Int,stage:String) {
        chordEvent(active,id,stage,active.outputNote)
        val dst=active.destinationChannel; val note=active.outputNote
        val traced=chordTrace.active(); val chordId=if(traced) chordTrace.chordId() else 0L
        val sc=active.sourceChannel; val sn=active.sourceNote; val bank=active.sourceBank; val tick=active.sourceTick
        stageIo(dst,note){
            if(traced) audioEngine.noteOffStyleChannel(dst,note,sc,sn,bank,tick,id,chordId,operation) else audioEngine.noteOffChannel(dst,note)
            midiInputManager.sendNoteOff(dst,note)
        }
    }

    private fun rootPitchForHeld(active:ActiveTransposedNote,chord:DetectedChord):Int{
        val oldOctave=active.outputNote.coerceAtLeast(0)/12
        return (oldOctave*12+chord.rootNote.coerceIn(0,11)).coerceIn(0,127)
    }

    private fun releaseActive(active:ActiveTransposedNote,eventId:Long=active.onId):Unit=lifecycle {
        val key="${active.sourceChannel}:${active.sourceNote}"
        if(activeTransposedNotes[key] !== active) {
            chordEvent(active,eventId,"STALE_OWNER_SKIP",-1)
            return@lifecycle
        }
        chordOff(active,eventId,1,"RELEASE_OFF")
        activeTransposedNotes.remove(key)
        Unit
    }

    private fun endScheduledNote(sourceChannel:Int,sourceNote:Int):Boolean=lifecycle {
        val active=activeTransposedNotes.remove("$sourceChannel:$sourceNote") ?: return@lifecycle false
        if(active.destinationChannel==13)dlog("🎻 STRING NOTEOFF src"+active.sourceChannel+":"+active.sourceNote+" dst13 note="+active.outputNote)
        chordOff(active,active.onId,0,"SCHEDULED_OFF")
        true
    }

    /** Observer-only wrapper: section boundary and voice-apply timing for LatencyProbe. Same call, same order. */
    private fun applyVoicesProbed(section:StyleSectionModel) {
        com.yourapp.yamahaarranger.audio.LatencyProbe.sectionBoundary(); com.yourapp.yamahaarranger.audio.LatencyProbe.voiceApplyStart()
        applyVoicesFromCasm(section)
        com.yourapp.yamahaarranger.audio.LatencyProbe.voiceApplyEnd()
    }

    private fun applyVoicesFromCasm(section:StyleSectionModel) {
        val f12Requested=f12Timing.begin()
        f12Timing.section(section.name)
        val startedAtNanos = System.nanoTime()
        com.yourapp.yamahaarranger.ui.DebugLog.add("⏱ CASM VOICE APPLY START section=${section.name}")
        voiceSection = section.name
        if(sectionVoicePins.isNotEmpty()) section.parts.forEach { part ->
            val dest = (part.casmPolicies.firstOrNull() ?: part.casm)?.destinationChannel ?: return@forEach
            if(dest in 10..15 && dest !in lockedChannels) reconcilePin(dest, section.name, false)
        }
        val explicitByDestination = linkedMapOf<Int, StylePartModel>()
        section.parts.forEach { part ->
            val policies = part.casmPolicies.ifEmpty { listOfNotNull(part.casm) }
            val c = policies.firstOrNull() ?: return@forEach
            val destination = c.destinationChannel
            if (destination in 0..3 || destination in lockedChannels) return@forEach
            if (part.program in 0..127 && !explicitByDestination.containsKey(destination)) explicitByDestination[destination] = part
        }
        val applied = mutableSetOf<Int>()
        section.parts.forEach { part ->
            val policies = part.casmPolicies.ifEmpty { listOfNotNull(part.casm) }
            val c = policies.firstOrNull() ?: return@forEach
            val destination = c.destinationChannel
            if (destination in lockedChannels || destination in applied) return@forEach
            val drum = isDrumDestination(destination, c.voiceName)
            val override = channelOverrides[destination]
            val explicit = explicitByDestination[destination]
            val sourcePart = explicit ?: part
            val prog = override?.program ?: explicit?.program?.takeIf { it in 0..127 } ?: guessProgramFromVoiceName(c.voiceName)
            if (prog !in 0..127) return@forEach
            val state = mixerStates[destination]
            // SECTION STATE: SInt carries GM System On (CC11 = 127); a fade-out of the previous section must not mute this one.
            state.expression = 127
            sourcePart.events.filter { it.tick == 0 && it.isControlChange }.forEach { e ->
                when (e.note) {
                    7 -> state.volume = e.velocity
                    10 -> state.pan = e.velocity
                    11 -> state.expression = e.velocity
                    91 -> state.reverbSend = e.velocity
                    93 -> state.chorusSend = e.velocity
                }
            }
            // R22_RAW_SETUP_BEGIN
            val r22SourceChannel=sourcePart.casmPolicies.ifEmpty { listOfNotNull(sourcePart.casm) }.filter { it.destinationChannel==destination }.map { it.sourceChannel }.distinct().singleOrNull()
            val r22Msb=sourcePart.events.lastOrNull { it.channel==r22SourceChannel && it.tick==0 && it.isControlChange && it.note==0 }?.velocity
            val r22Lsb=sourcePart.events.lastOrNull { it.channel==r22SourceChannel && it.tick==0 && it.isControlChange && it.note==32 }?.velocity
            val r22Source=if(override?.program!=null) "OVERRIDE_WITHOUT_VERIFIED_KIT_IDENTITY" else if(explicit!=null) "SINT_OR_TICK0_SETUP" else "NAME_GUESS"
            // R22_RAW_SETUP_END
            // R22_OBSERVE_MUTED_BEGIN
            if(drum && override?.muted==true && DrumKitShadowRuntime.active) DrumKitShadowRuntime.observe(section,destination,r22Msb,r22Lsb,prog,r22Source+"_MUTED_NO_PRESET_APPLIED",audioEngine.drumChannelSelection(destination))
            // R22_OBSERVE_MUTED_END
            if (override?.muted == true) { applied += destination; return@forEach }
            val styleBank = sourcePart.bankMsb.coerceIn(0,127) * 128 + sourcePart.bankLsb.coerceIn(0,127)
            val audioBank = if (drum) 128 else styleBank
            val midiMsb = if (drum) 127 else sourcePart.bankMsb.coerceIn(0,127)
            val midiLsb = if (drum) 0 else sourcePart.bankLsb.coerceIn(0,127)
            val stringVoice = c.voiceName.lowercase().let {
                it.contains("string") || it.contains("strg") || it.contains("strings")
            }
            val volume = if (override?.muted == true) 0 else styleTrim(state.volume, override?.volume ?: 127)
            val pan = override?.pan ?: state.pan
            val expression = effectiveExpression(destination, state.expression)
            val reverb = override?.reverbSend ?: state.reverbSend
            val chorus = override?.chorusSend ?: state.chorusSend
            val nativeState = AppliedChannelState(prog, audioBank, volume.coerceIn(0,127), pan.coerceIn(0,127),
                expression.coerceIn(0,127), reverb.coerceIn(0,127), chorus.coerceIn(0,127))
            // String parts are sensitive to stale native BASSMIDI channel state:
            // the CASM layer may legitimately keep the same logical voice while
            // another section/Program Change has touched the destination channel.
            // Re-apply the native preset for explicit string destinations so the
            // soundfont state is authoritative at every section activation.
            val forceNativePreset = stringVoice && destination in 13..14
            lastStyleVoice[destination] = StyleVoiceState(section, prog, audioBank, c.voiceName, drum, r22Msb, r22Lsb, r22Source)
            val pin = effectivePin(section.name, destination)
            if(pin!=null) com.yourapp.yamahaarranger.ui.DebugLog.add("CPV PIN keeps ch$destination=${pin.soundFontName} ${pin.bank}:${pin.program}; style request pc=$prog bank=$audioBank not applied to audio")
            if(pin==null && drum && audioEngine.drumABResolved) applyDrumAB(section,destination,r22Msb,r22Lsb,prog,r22Source)
            if (forceNativePreset || appliedChannelStates[destination] != nativeState) {
                chordTrace.record { "SECTION_PRESET section='${section.name}' part='${sourcePart.name}' dst=$destination requestBank=$audioBank requestPC=$prog voice='${c.voiceName}'" }
                if(pin==null && (!drum || !audioEngine.drumABResolved)) audioEngine.setChannelProgram(destination, prog, audioBank, c.voiceName)
                audioEngine.setChannelMixer(destination, nativeState.volume, nativeState.pan, nativeState.expression,
                    nativeState.reverbSend, nativeState.chorusSend)
                appliedChannelStates[destination] = nativeState
                if (forceNativePreset) {
                    com.yourapp.yamahaarranger.ui.DebugLog.add(
                        "🎻 STRING AUDIO PRESET REAPPLY dst$destination pc=$prog bank=$audioBank"
                    )
                }
            } else {
                com.yourapp.yamahaarranger.ui.DebugLog.add("🎚 CASM AUDIO CACHE HIT dst$destination pc=$prog bank=$audioBank")
            }
            // R22_OBSERVE_SETUP_BEGIN
            if(drum && DrumKitShadowRuntime.active) DrumKitShadowRuntime.observe(section,destination,r22Msb,r22Lsb,prog,r22Source,audioEngine.drumChannelSelection(destination))
            // R22_OBSERVE_SETUP_END
            val external = if (drum) null else effectiveExternal(section.name, destination)
            if (external != null) {
                midiInputManager.sendProgramChange(destination, external.program, external.msb, external.lsb)
                com.yourapp.yamahaarranger.ui.DebugLog.add("VOICE OVERRIDE MIDI OUT ch$destination ${external.msb}:${external.lsb}:${external.program} replaces style request $midiMsb:$midiLsb:$prog")
            } else midiInputManager.sendProgramChange(destination, prog, midiMsb, midiLsb)
            applied += destination
            val source = if (override?.program != null) "STYLE OVERRIDE" else if (explicit != null) "actual MIDI setup" else "fallback name"
            com.yourapp.yamahaarranger.ui.DebugLog.add("🎼 dst$destination: ${c.voiceName} → PC=$prog MIDIbank=$midiMsb:$midiLsb SFbank=$audioBank mix=$volume/$pan/$expression/$reverb/$chorus ($source)")
        }
        f12Timing.finish(1,f12Requested)
        val durationUs = (System.nanoTime() - startedAtNanos) / 1_000L
        com.yourapp.yamahaarranger.ui.DebugLog.add("⏱ CASM VOICE APPLY END section=${section.name} duration_us=$durationUs")
    }

    private fun applyStyleController(destinationChannel:Int, event:StyleNoteEvent) {
        if (destinationChannel !in 4..15) return
        if ((event.status and 0xF0) != 0xB0) return
        val state = mixerStates[destinationChannel]
        when (event.note) {
            7 -> state.volume = event.velocity.coerceIn(0,127)
            10 -> state.pan = event.velocity.coerceIn(0,127)
            11 -> state.expression = event.velocity.coerceIn(0,127)
            91 -> state.reverbSend = event.velocity.coerceIn(0,127)
            93 -> state.chorusSend = event.velocity.coerceIn(0,127)
            else -> return
        }
        val ov = channelOverrides[destinationChannel]
        // An expression event must not resend cached raw CC7 over the effective
        // CC7 trim/mute already installed; CC11 retains the style envelope.
        if (event.note == 11) {
            val effective = effectiveExpression(destinationChannel, state.expression)
            audioEngine.setChannelExpression(destinationChannel, effective)
            appliedChannelStates[destinationChannel]?.let { appliedChannelStates[destinationChannel] = it.copy(expression = effective) }
            return
        }
        applyEffectiveMixer(destinationChannel)
    }

    // A trim never raises the source CC value or destroys intentional zeroes.
    private fun styleTrim(source: Int, trim: Int): Int =
        (source.coerceIn(0,127) * trim.coerceIn(0,127) + 63) / 127

    private fun applyEffectiveMixer(channel: Int) {
        if (channel !in 4..15) return
        val state = mixerStates[channel]
        val ov = channelOverrides[channel]
        audioEngine.setChannelMixer(channel,
            if (ov?.muted == true) 0 else styleTrim(state.volume, ov?.volume ?: 127),
            ov?.pan ?: state.pan, effectiveExpression(channel, state.expression),
            ov?.reverbSend ?: state.reverbSend, ov?.chorusSend ?: state.chorusSend)
        // This cache describes installed state, not only the previous section's
        // tick-zero snapshot. Otherwise equal section headers skip a needed
        // restore after CC automation changed the live synth in between.
        appliedChannelStates[channel]?.let { appliedChannelStates[channel] = it.copy(
            volume = if (ov?.muted == true) 0 else styleTrim(state.volume, ov?.volume ?: 127),
            pan = ov?.pan ?: state.pan, expression = effectiveExpression(channel,state.expression),
            reverbSend = ov?.reverbSend ?: state.reverbSend, chorusSend = ov?.chorusSend ?: state.chorusSend) }
    }

    private fun guessProgramFromVoiceName(name:String):Int{val n=name.lowercase();val numeric=Regex("(?:^|\\D)(\\d{1,3})\\s*$").find(n)?.groupValues?.getOrNull(1)?.toIntOrNull();if(numeric!=null&&numeric in 0..127)return numeric;return when{n.contains("piano")->0;n.contains("e.piano")||n.contains("ep")->4;n.contains("organ")->16;n.contains("accordion")->21;n.contains("guitar")||n.contains("gtr")->24;n.contains("bass")->33;n.contains("violin")->40;n.contains("cello")->42;n.contains("strg")||n.contains("str")->48;n.contains("choir")->52;n.contains("trumpet")->56;n.contains("trombone")->57;n.contains("brass")->61;n.contains("sax")->65;n.contains("oboe")->68;n.contains("clarinet")->71;n.contains("flute")->73;isDrumVoice(n)->0;n.contains("pad")->89;else->-1}}
    // Match the native role contract: Rhythm1/2 are 8/9, destinations
    // 10..15 are melodic. Auxiliary legacy destinations may use voice hints.
    private fun isDrumDestination(destination:Int, voiceName:String):Boolean =
        destination == 8 || destination == 9 || (destination !in 10..15 && isDrumVoice(voiceName))
    private fun isDrumVoice(name:String)=name.lowercase().trim().let{
        it.contains("crash") || it.contains("cymbal") || it.contains("perc") ||
        it.contains("add-dr") || it.contains("drum") || it.contains("kit") ||
        it == "dr" || it.startsWith("dr.") || it.startsWith("dr_") ||
        it.startsWith("dr ") || it.startsWith("dr-")
    }
    private fun yamahaChordType(chord:DetectedChord):Int = when(chord.quality){
        ChordQuality.MAJOR -> 0
        ChordQuality.SIX -> 1
        ChordQuality.MAJ7 -> 2
        ChordQuality.ADD9 -> 4
        ChordQuality.SIX9 -> 6
        ChordQuality.AUG -> 7
        ChordQuality.MINOR -> 8
        ChordQuality.MIN6 -> 9
        ChordQuality.MIN7 -> 10
        ChordQuality.MIN7_FLAT5 -> 11
        ChordQuality.MIN7_11 -> 14
        ChordQuality.DIM -> 17
        ChordQuality.DIM7 -> 18
        ChordQuality.DOM7 -> 19
        ChordQuality.DOM7_SUS4 -> 20
        ChordQuality.DOM7_FLAT5 -> 21
        ChordQuality.SUS4 -> 32
        ChordQuality.SUS2 -> 33
        ChordQuality.POWER5 -> 31
    }

    private fun policyMatchesChord(policy:CasmPolicyModel,chord:DetectedChord):Boolean {
        return policyScore(policy,0,chord)!=null
    }

    /**
     * Resolve one CASM rule for the current source note/chord.
     *
     * Important semantics:
     * - A present Chord Mute/Play mask is a hard selector.
     * - SourceChordType/SourceChordRoot describe the recorded source pattern;
     *   they are metadata, not the currently played chord.
     * - Source-note range is a hard compatibility gate. An out-of-range rule
     *   must never win merely because its metadata happens to score higher.
     * - Among compatible rules, narrower source ranges are more specific.
     * - Source-channel compatibility is a later tie-breaker.
     */
    private fun policyScore(
        policy:CasmPolicyModel,
        eventNote:Int,
        chord:DetectedChord?,
        sourceChannel:Int?=null
    ):Int?{
        var score=0

        // 1) Chord mute/play mask is the strongest selector.
        if(chord!=null && policy.chordMuteMask>=0L){
            val type=yamahaChordType(chord)
            if(type !in 0..33) return null
            if(((policy.chordMuteMask ushr type) and 1L)==0L) return null
            score+=1_000_000
        }

        // 2) Source note range is a hard compatibility gate.
        val low=policy.sourceNoteLow.coerceIn(0,127)
        val high=policy.sourceNoteHigh.coerceIn(low,127)
        if(eventNote !in low..high) return null

        // Narrower matching ranges are more specific than broad ranges.
        val width=high-low
        score+=10_000 + (127-width)*100

        // 3) Prefer source-channel compatibility after range specificity.
        if(sourceChannel!=null && policy.sourceChannel==sourceChannel) score+=10

        // 4) Source-root/type are metadata specificity only. They must not
        // be compared to the currently played chord root/type.
        if(policy.sourceChordRoot in 0..11) score+=1
        if(policy.sourceChordType in 0..34) score+=1

        return score
    }

    private fun selectPolicy(
        policies:List<CasmPolicyModel>,
        eventNote:Int,
        chord:DetectedChord?,
        sourceChannel:Int?=null
    ):CasmPolicyModel?{
        if(policies.isEmpty())return null

        // Every candidate must pass policyScore, including the source-note
        // range gate. This prevents an out-of-range policy from becoming a
        // fallback solely because it has more metadata.
        return policies.mapNotNull{policy->
            policyScore(policy,eventNote,chord,sourceChannel)?.let{score->policy to score}
        }.maxWithOrNull(
            compareBy<Pair<CasmPolicyModel,Int>>{it.second}
                .thenByDescending{it.first.sourceNoteLow}
                .thenBy{it.first.sourceNoteHigh}
                .thenBy{it.first.sourceChannel}
                .thenBy{it.first.destinationChannel}
        )?.first
    }

    private fun selectPolicy(
        part:com.yourapp.yamahaarranger.style.StylePartModel,
        eventNote:Int,
        chord:DetectedChord?
    ):CasmPolicyModel?{
        val policies=part.casmPolicies.ifEmpty{listOfNotNull(part.casm)}
        val sourceChannel=part.events.firstOrNull()?.channel
        return selectPolicy(policies,eventNote,chord,sourceChannel)
    }
    private fun sourceChordTypeFor(chord:DetectedChord):Int=when(chord.quality){ChordQuality.MINOR,ChordQuality.MIN6,ChordQuality.MIN7->10;else->2}
    private fun isNoteEvent(event:StyleNoteEvent):Boolean{val hi=event.status and 0xF0;return hi==0x90||hi==0x80}

    private fun isRhythmSource(channel:Int):Boolean = channel == 8 || channel == 9

    private fun hasOnlyMelodicDeclarations(part:StylePartModel, sourceChannel:Int):Boolean {
        val declarations=part.casmPolicies.ifEmpty { listOfNotNull(part.casm) }
        return declarations.isNotEmpty() && declarations.all {
            it.sourceChannel == sourceChannel && it.destinationChannel in 10..15
        }
    }

    // LoveSong Main D contains a Yamaha MegaVoice articulation source named
    // "StrumFX" (src7). A normal GM/SF2 player cannot reproduce its Yamaha
    // articulation mapping; sending those high trigger notes as ordinary
    // guitar notes creates the audible "tinut-tinut" artifact. Keep the real
    // guitar source (src5) but suppress this articulation-only source.
    private fun isUnsupportedArticulation(policy:CasmPolicyModel?):Boolean =
        policy?.voiceName?.lowercase()?.contains("strumfx") == true

    private data class PlayOnceResult(
        val endTick: Long,
        val interruptedByTransition: Boolean
    )

    private suspend fun playOnce(section:StyleSectionModel,ppq:Int,startAbsoluteTick:Long,phaseStartTick:Long): PlayOnceResult {
        loopCount++
        loopOriginTickValue=startAbsoluteTick // METRONOME (read-only): bar-line origin of this section loop
        if(section.lengthTicks<=0) return PlayOnceResult(startAbsoluteTick, false)

        data class Scheduled(
            val tick:Int,
            val event:StyleNoteEvent,
            val part:com.yourapp.yamahaarranger.style.StylePartModel
        )

        val sectionLength = section.lengthTicks.coerceAtLeast(1).toLong()
        val phase = phaseStartTick.mod(sectionLength)
        val merged=section.parts
            .flatMap{part->
                part.events.map{e->
                    val raw = e.tick.toLong().coerceAtLeast(0L)
                    val relative = (raw - phase + sectionLength) % sectionLength
                    Scheduled(relative.toInt(), e, part)
                }
            }
            .sortedWith(compareBy<Scheduled>{it.tick}.thenBy{it.event.isNoteOn.not()})
        if(merged.isEmpty()) return PlayOnceResult(startAbsoluteTick + sectionLength, false)

        // Retain this iteration's time domain if STOP/START replaces the
        // current anchor. This is clock ownership, not stale-session rejection.
        val clock = synchronized(musicalClockLock) { ensureTempoClock() }
        var interruptedByTransition = false
        var lastProcessedTick = startAbsoluteTick

        // Yamaha styles can issue bank-select + program changes inside a
        // section (T547 does this on the A.Guitar part). Keep a bank state per
        // source part so a later Program Change does not silently fall back to
        // bank 0 and replace the intended SF2 preset.
        val dynamicBankBySource = mutableMapOf<Int, Int>()
        section.parts.forEach { part ->
            val msb = part.bankMsb.coerceIn(0, 127)
            val lsb = part.bankLsb.coerceIn(0, 127)
            val sourceChannel = part.casmPolicies.firstOrNull()?.sourceChannel
                ?: part.casm?.sourceChannel
                ?: part.events.firstOrNull()?.channel
            if (sourceChannel != null) dynamicBankBySource[sourceChannel] = msb * 128 + lsb
        }

        // Session identity: STOP cancels this job BEFORE it takes the monitor, so a dispatch that enters the monitor afterwards belongs to a dead session and is dropped.
        val myJob = currentCoroutineContext()[kotlinx.coroutines.Job]
        val audioPath = StyleAudioPathDiagnostic(section.name, partPresence)
        StyleAudioPathDiagnostic.inventory(section)
        for(s in merged){
            val absoluteTick=startAbsoluteTick+s.tick.toLong()
            val transition = pendingTransition
            if (transition != null && absoluteTick >= transition.startTick &&
                (!transition.nextBarBoundary || System.nanoTime() >=
                    tickDeadlineNanos(transition.startTick, ppq, clock))) {
                interruptedByTransition = true
                lastProcessedTick = transition.startTick
                break
            }
            lastProcessedTick = absoluteTick
            val boundary = waitForNextBarOrEvent(absoluteTick, ppq, clock)
            if (boundary != null) {
                interruptedByTransition = true
                lastProcessedTick = boundary
                break
            }
            // A transition may have arrived while the event was suspended.
            // Revalidate before dispatching an event of the outgoing section.
            val afterWaitTransition = pendingTransition
            if (afterWaitTransition != null && absoluteTick >= afterWaitTransition.startTick &&
                (!afterWaitTransition.nextBarBoundary || System.nanoTime() >=
                    tickDeadlineNanos(afterWaitTransition.startTick, ppq, clock))) {
                interruptedByTransition = true
                lastProcessedTick = afterWaitTransition.startTick
                break
            }
            val targetNanos = tickDeadlineNanos(absoluteTick, ppq, clock)

            if(f12Timing.begin()!=0L) { val now=System.nanoTime(); f12Timing.record(2,now,0,((now-targetNanos)/1000).coerceIn(0,Int.MAX_VALUE.toLong()).toInt(),tick=absoluteTick.toInt()) }
            if(com.yourapp.yamahaarranger.audio.LatencyProbe.enabled) com.yourapp.yamahaarranger.audio.LatencyProbe.schedulerWake(System.nanoTime(),targetNanos) // LATENCY_PROBE
            val chord=currentChord
            val isNote = isNoteEvent(s.event)
            val policy = if (isNote) {
                selectPolicy(s.part, s.event.note, chord)
            } else {
                s.part.casmPolicies.firstOrNull() ?: s.part.casm
            }

            // Tick-0 setup is applied once when the section becomes active.
            if (!isNote && s.tick == 0) continue

            if (!isNote) {
                val destination = policy?.destinationChannel ?: s.event.channel
                if (destination !in 0..3 && destination !in lockedChannels) {
                    if (s.event.isControlChange) {
                        // CC0/32 are part of Yamaha's 14-bit bank selection.
                        // They are consumed here and applied together with the
                        // following Program Change instead of being discarded.
                        when (s.event.note) {
                            0 -> {
                                val oldBank = dynamicBankBySource[s.event.channel] ?: 0
                                dynamicBankBySource[s.event.channel] =
                                    s.event.velocity.coerceIn(0, 127) * 128 + (oldBank and 0x7f)
                            }
                            32 -> {
                                val oldBank = dynamicBankBySource[s.event.channel] ?: 0
                                dynamicBankBySource[s.event.channel] =
                                    ((oldBank ushr 7) and 0x7f) * 128 + s.event.velocity.coerceIn(0, 127)
                            }
                            else -> applyStyleController(destination, s.event)
                        }
                        if(s.event.note==0 || s.event.note==32) chordTrace.record { "SOURCE_BANK chordId=${chordTrace.chordId()} src=${s.event.channel} dst=$destination controller=${s.event.note} value=${s.event.velocity} bank=${dynamicBankBySource[s.event.channel]} tick=$absoluteTick nativeSend=0_until_PROGRAM" }
                    } else if (s.event.isProgramChange) {
                        val drum = isDrumDestination(destination, policy?.voiceName.orEmpty())
                        val styleBank = dynamicBankBySource[s.event.channel]
                            ?: ((s.part.bankMsb.coerceIn(0, 127) * 128) +
                                s.part.bankLsb.coerceIn(0, 127))
                        val bank = if (drum) 128 else styleBank
                        val msb = if (drum) 127 else (bank ushr 7).coerceIn(0, 127)
                        val lsb = if (drum) 0 else (bank and 0x7f)
                        val program = s.event.note.coerceIn(0, 127)
                        chordTrace.record { "DYNAMIC_PROGRAM chordId=${chordTrace.chordId()} section='${section.name}' part='${s.part.name}' src=${s.event.channel} dst=$destination requestBank=$bank requestPC=$program tick=$absoluteTick" }
                        val dynMsb=(styleBank ushr 7).takeIf { s.part.events.any { e->e.channel==s.event.channel && e.tick<=s.tick && e.isControlChange && e.note==0 } }
                        val dynLsb=(styleBank and 127).takeIf { s.part.events.any { e->e.channel==s.event.channel && e.tick<=s.tick && e.isControlChange && e.note==32 } }
                        lastStyleVoice[destination]=StyleVoiceState(section,program,bank,null,drum,dynMsb,dynLsb,"DYNAMIC_PC")
                        val dynamicPin = effectivePin(section.name,destination)
                        val dynamicExternal = if(drum) null else effectiveExternal(section.name,destination)
                        if(dynamicPin!=null) com.yourapp.yamahaarranger.ui.DebugLog.add("CPV PIN keeps ch$destination; DYNAMIC_PC_SUPPRESSED_BY_OVERRIDE pc=$program bank=$bank")
                        else if(drum && audioEngine.drumABResolved) applyDrumAB(section,destination,
                            (styleBank ushr 7).takeIf { s.part.events.any { e->e.channel==s.event.channel && e.tick<=s.tick && e.isControlChange && e.note==0 } },
                            (styleBank and 127).takeIf { s.part.events.any { e->e.channel==s.event.channel && e.tick<=s.tick && e.isControlChange && e.note==32 } },program,"DYNAMIC_PC")
                        else audioEngine.setChannelProgram(destination, program, bank)
                        // SECTION STATE: remember the voice that is now live, or the next section skips the voice it needs as "already applied".
                        if(dynamicPin==null && !(drum && audioEngine.drumABResolved)) appliedChannelStates[destination]?.let {
                            appliedChannelStates[destination] = it.copy(program = program, bank = bank) }
                        // R22_OBSERVE_DYNAMIC_BEGIN
                        if(drum && DrumKitShadowRuntime.active) DrumKitShadowRuntime.observe(section,destination,
                            (styleBank ushr 7).takeIf { s.part.events.any { e->e.channel==s.event.channel && e.tick<=s.tick && e.isControlChange && e.note==0 } },
                            (styleBank and 127).takeIf { s.part.events.any { e->e.channel==s.event.channel && e.tick<=s.tick && e.isControlChange && e.note==32 } },program,"DYNAMIC_PC",audioEngine.drumChannelSelection(destination))
                        // R22_OBSERVE_DYNAMIC_END
                        if(dynamicExternal!=null) com.yourapp.yamahaarranger.ui.DebugLog.add("VOICE OVERRIDE MIDI OUT ch$destination keeps ${dynamicExternal.msb}:${dynamicExternal.lsb}:${dynamicExternal.program}; DYNAMIC_PC_SUPPRESSED_BY_OVERRIDE pc=$program bank=$bank")
                        else midiInputManager.sendProgramChange(destination, program, msb, lsb)
                        com.yourapp.yamahaarranger.ui.DebugLog.add(
                            "DYNAMIC PC src" + s.event.channel + " -> dst" + destination +
                                " PC=" + program + " bank=" + msb + ":" + lsb + " SFbank=" + bank
                        )
                    }
                }
                continue
            }

            lifecycle {
                if(myJob?.isActive==false) return@lifecycle
                if(f12Timing.begin()!=0L) { val now=System.nanoTime(); f12Timing.record(6,now,0,((now-targetNanos)/1000).coerceIn(0,Int.MAX_VALUE.toLong()).toInt(),tick=absoluteTick.toInt()) }
                if(com.yourapp.yamahaarranger.audio.LatencyProbe.enabled) com.yourapp.yamahaarranger.audio.LatencyProbe.styleEventDispatched(System.nanoTime(),targetNanos,s.event.isNoteOn) // LATENCY_PROBE
                val diagChannel = policy?.destinationChannel ?: s.part.casmPolicies.ifEmpty { listOfNotNull(s.part.casm) }.map { it.destinationChannel }.distinct().singleOrNull() ?: s.event.channel
                val diagId = if (s.event.isNoteOn) audioPath.observe(diagChannel) else 0L
                val diagBank = dynamicBankBySource[s.event.channel] ?: (s.part.bankMsb * 128 + s.part.bankLsb)
                fun diagnostic(stage: String, output: Int = -1, detail: String = ""): Boolean {
                    chordTrace.record { "SCHEDULED id=$diagId chordId=${chordTrace.chordId()} section='${section.name}' part='${s.part.name}' partIndex=${section.parts.indexOf(s.part)} src=${s.event.channel} original=${s.event.note} output=$output dst=$diagChannel velocity=${s.event.velocity} sourceBank=$diagBank sourceHeaderPC=${s.part.program} tick=$absoluteTick lagUs=${(System.nanoTime()-targetNanos)/1000} voice='${policy?.voiceName}' stage=$stage ${if(stage=="FORWARD") chordOwnerEvidence(diagChannel,-1,output,diagId) else ""} $detail" }
                    return audioPath.event(
                    diagId, diagChannel, s.event.channel, s.event.note, output, s.event.velocity,
                    diagBank, absoluteTick, policy?.voiceName ?: "UNKNOWN", stage, detail)
                }
                if(policy==null&&chord!=null&&s.event.isNoteOn&&
                    (!isRhythmSource(s.event.channel)||hasOnlyMelodicDeclarations(s.part,s.event.channel))) {
                    val candidates=s.part.casmPolicies.ifEmpty { listOfNotNull(s.part.casm) }
                    if (candidates.isEmpty()) partPresence.missingPolicy(diagChannel)
                    val rules=candidates.map { "${it.sourceNoteLow}-${it.sourceNoteHigh}:mask=${it.chordMuteMask.toString(16)}" }
                    diagnostic("DROP_NO_POLICY_WITH_CHORD", detail="candidateDst=${candidates.map { it.destinationChannel }.distinct()} chord=${chord.rootNote}/${chord.quality} yamahaType=${yamahaChordType(chord)} rules=$rules evidence=policy_rejection_not_missing_part")
                    return@lifecycle
                }
                if(s.event.isNoteOn&&isUnsupportedArticulation(policy)){
                    diagnostic("DROP_UNSUPPORTED_ARTICULATION")
                    dlog("🔇 SUPPRESS " + (policy?.voiceName ?: "unknown") + " src" + s.event.channel + ":" + s.event.note + " (MegaVoice articulation unsupported by SF2)")
                    return@lifecycle
                }

                if(!s.event.isNoteOn){
                    if(!endScheduledNote(s.event.channel,s.event.note)) {
                        // E343 drum NOTE OFF experiment: the Style's NOTE OFF of an in-scope drum note goes to MIDI OUT only (never to the engine). No-op in LEGACY.
                        val offDst=policy?.destinationChannel?:s.event.channel
                        if(E343DrumNoteOff.openCount()>0&&offDst==E343DrumNoteOffExperiment.CHANNEL&&isDrumDestination(offDst,policy?.voiceName.orEmpty())) {
                            val offNote=s.event.note
                            stageIo(offDst,offNote){ E343DrumNoteOff.authoredOff(offDst,offNote) }
                        }
                        diagnostic("OFF_NO_ACTIVE_LEDGER", detail = "NOTE_OFF_FORWARDED=0 oneShotDrumMayBeNormal=1")
                    }
                    return@lifecycle
                }

                val sourceChannel=s.event.channel
                val destinationChannel=policy?.destinationChannel?:sourceChannel
                if(destinationChannel in 0..3){
                    diagnostic("DROP_RESERVED_KEYBOARD")
                    dlog("  · style event src"+sourceChannel+":"+s.event.note+": SKIP dst"+destinationChannel+" (reserved for keyboard voices)")
                    return@lifecycle
                }
                if(destinationChannel in lockedChannels) { diagnostic("DROP_LOCKED"); return@lifecycle }
                val channelOverride=channelOverrides[destinationChannel]
                if(channelOverride?.muted==true) { diagnostic("DROP_MUTED"); return@lifecycle }

                val key=sourceChannel.toString()+":"+s.event.note
                val previousActive=activeTransposedNotes[key]
                if(previousActive!=null){
                    if(previousActive.destinationChannel==13)dlog("🎻 STRING REPLACE src"+previousActive.sourceChannel+":"+previousActive.sourceNote+" oldNote="+previousActive.outputNote)
                    chordOff(previousActive,previousActive.onId,0,"SCHEDULED_REPLACE_OFF")
                    activeTransposedNotes.remove(key)
                }

                partPresence.beforeTransform(destinationChannel)
                val isDrumPart=isDrumDestination(destinationChannel, policy?.voiceName.orEmpty())
                val transformed=if(policy!=null&&!isDrumPart){
                    chord?.let{CasmNoteTransformer.transform(s.event.note,it,policy)}?:s.event.note.coerceIn(0,127)
                }else s.event.note.coerceIn(0,127)
                if (transformed == null) { diagnostic("DROP_TRANSFORM_NULL"); return@lifecycle }
                if(!isDrumPart&&(!acmpHarmonyEnabled||(awaitChord&&chord==null))) {
                    diagnostic("DROP_ACMP_OFF")
                    return@lifecycle
                }
                val octave=if(isDrumPart) 0 else effectiveOctave(section.name,destinationChannel)
                val note=(transformed+(channelOverride?.transpose?:0)+12*octave).coerceIn(0,127)
                val velocity=s.event.velocity.coerceIn(1,127)
                // Drum note map (Rhythm 1/2 only): the engine and MIDI OUT may use different target notes; nothing else about the event changes.
                val internalNote=if(isDrumPart&&destinationChannel in 8..9) mapDrumNote(section.name,destinationChannel,0,note) else note
                val midiNote=if(isDrumPart&&destinationChannel in 8..9) mapDrumNote(section.name,destinationChannel,1,note) else note

                if(policy!=null&&!isDrumPart){
                    val policyList=s.part.casmPolicies.ifEmpty{listOfNotNull(s.part.casm)}
                    activeTransposedNotes[key]=ActiveTransposedNote(sourceChannel,s.event.note,destinationChannel,note,velocity,policy,policyList,s.part.name,section.name,diagBank,s.part.program,absoluteTick,diagId,octave)
                    if(destinationChannel==13)dlog("🎻 STRING NOTEON src"+sourceChannel+":"+s.event.note+" dst13 note="+note+" NTR="+(policy.ntr and 0x7f)+" NTT="+(policy.ntt and 0x7f)+" RTR="+(policy.rtr and 0x7f))
                    if(destinationChannel==13)dlog("🎼 CASM SELECT src"+sourceChannel+":"+s.event.note+" chord="+chord?.rootNote+"/"+chord?.quality+" → dst"+destinationChannel+" NTR="+(policy.ntr and 0x7f)+" NTT="+(policy.ntt and 0x7f)+" SRC="+policy.sourceChordRoot+"/"+policy.sourceChordType+" range="+policy.sourceNoteLow+"-"+policy.sourceNoteHigh+" RTR="+(policy.rtr and 0x7f))
                }

                val sampled = diagnostic("FORWARD", note,
                    "transformAsMelody=${!isDrumPart} nativeRhythmChannel=${destinationChannel == 8 || destinationChannel == 9} transpose=${channelOverride?.transpose ?: 0}" +
                        (if(octave!=0) " octave=$octave" else "") + (if(internalNote!=note||midiNote!=note) " drumMap=internal:$internalNote,midiOut:$midiNote" else ""))
                val traceChordId=chordTrace.chordId(); val srcNote=s.event.note
                stageIo(destinationChannel,internalNote){
                    audioEngine.noteOnStyleChannel(destinationChannel,internalNote,velocity/127f,
                        sourceChannel,srcNote,diagBank,absoluteTick,diagId,sampled,traceChordId)
                    // E343 drum NOTE OFF experiment (LEGACY default = exactly the line below; MIDI OUT only, EnglishWaltz2 ch10 note 26 only)
                    if(isDrumPart&&destinationChannel==E343DrumNoteOffExperiment.CHANNEL) E343DrumNoteOff.noteOn(destinationChannel,srcNote,midiNote,
                        { midiInputManager.sendNoteOn(destinationChannel,midiNote,velocity) },{ n->midiInputManager.sendNoteOff(destinationChannel,n) })
                    else midiInputManager.sendNoteOn(destinationChannel,midiNote,velocity)
                }
            }
        }
        audioPath.finish()
        val naturalEnd = startAbsoluteTick + section.lengthTicks.coerceAtLeast(0).toLong()
        return if (interruptedByTransition) {
            PlayOnceResult(lastProcessedTick, true)
        } else {
            PlayOnceResult(naturalEnd, false)
        }
    }

    private fun ticksToMillis(ticks:Int,ppq:Int,bpm:Int):Long=if(ppq<=0||bpm<=0)0 else((ticks*(60000.0/bpm))/ppq).toLong().coerceAtLeast(0)
}

/**
 * P1 ordered note I/O. The Style lifecycle monitor protects owner identity and the ledger only. Every NOTE_ON/NOTE_OFF (engine + MIDI OUT) decided under
 * the monitor is staged here with a ticket per (channel,pitch) key and executed by the deciding thread AFTER the monitor is released, in ticket order per key
 * (the order in which the ledger changed). Commands of different keys run concurrently. A session epoch plus a read/write gate make STOP/START safe:
 * commands staged before STOP are skipped, commands already executing finish before the global kill.
 * Deadlock-freedom: tickets on every key follow the monitor acquisition order, a thread only waits for commands of strictly earlier monitor sections, and nobody
 * holds the gate (read) or the monitor while waiting for a turn.
 */
internal class OrderedNoteIo {
    class Cmd(@JvmField val key: Int, @JvmField val ticket: Long, @JvmField val epoch: Long, @JvmField val run: () -> Unit)
    class Batch { @JvmField var depth = 0; @JvmField val cmds = ArrayList<Cmd>(16) }

    private val issued = java.util.concurrent.atomic.AtomicLongArray(16 * 128)
    private val done = java.util.concurrent.atomic.AtomicLongArray(16 * 128)
    private val gate = java.util.concurrent.locks.ReentrantReadWriteLock()
    @Volatile private var epoch = 0L
    private val local = ThreadLocal.withInitial { Batch() }
    @Volatile var maxTurnWaitNanos = 0L; private set   // diagnostic: longest wait for an earlier command of the same key

    fun batch(): Batch = local.get()

    /** Caller holds the Style monitor. */
    fun stage(b: Batch, channel: Int, note: Int, run: () -> Unit) {
        val key = ((channel and 15) shl 7) or (note and 127)
        b.cmds.add(Cmd(key, issued.getAndIncrement(key), epoch, run))
    }
    /** Caller holds the Style monitor. Logs are unkeyed: no ordering requirement, executed after the monitor is released. */
    fun stageLog(b: Batch, run: () -> Unit) { b.cmds.add(Cmd(-1, 0L, epoch, run)) }

    /** Outermost lifecycle exit (monitor released). Every staged ticket is retired even if a command throws. */
    fun flush(b: Batch) {
        if (b.cmds.isEmpty()) return
        val arr = b.cmds.toTypedArray(); b.cmds.clear()
        var err: Throwable? = null
        for (c in arr) { try { execute(c) } catch (t: Throwable) { if (err == null) err = t } }
        if (err != null) throw err
    }

    private fun execute(c: Cmd) {
        if (c.key < 0) { c.run(); return }
        val t0 = System.nanoTime(); var spins = 0
        while (done.get(c.key) != c.ticket) { if (spins < 200) { spins++; Thread.onSpinWait() } else java.util.concurrent.locks.LockSupport.parkNanos(20_000L) }
        val waited = System.nanoTime() - t0; if (waited > maxTurnWaitNanos) maxTurnWaitNanos = waited
        try {
            val r = gate.readLock(); r.lock()
            try { if (c.epoch == epoch) c.run() } finally { r.unlock() }
        } finally { done.set(c.key, c.ticket + 1) }
    }

    /** STOP: wait for in-flight commands, start a new session (stale staged commands are skipped), clear the ledger, then the global kill. */
    fun stopSession(monitor: Any, clearLedger: () -> Unit, killAll: () -> Unit) {
        val w = gate.writeLock(); w.lock()
        try { synchronized(monitor) { epoch++; clearLedger() }; killAll() } finally { w.unlock() }
    }
}

/**
 * EXPERIMENT (default OFF = LEGACY): NOTE OFF for ONE drum note on MIDI OUT only, for the PSR-E343 "tres-tres-tres" investigation.
 * Scope is hard-limited: Style file name contains "EnglishWaltz2", Rhythm 2 (destination channel 9, 1-based 10), Style note 26 (Brush Swirl), MIDI OUT.
 * The internal engine (BASSMIDI) never sees anything from here; velocity, Bank/Program, tempo, CASM and the drum note map are untouched
 * (the NOTE OFF uses the number that was actually sent, i.e. after the MIDI OUT drum map).
 *  LEGACY     today's behaviour: no NOTE OFF for drums (byte-identical: the in-scope check is false, the NOTE ON is sent exactly as before).
 *  AUTHORED   NOTE OFF at the Style's own NOTE OFF tick.
 *  SHORT_GATE NOTE OFF [gateMs] after the NOTE ON, or at the authored NOTE OFF if that comes first.
 * Pairing: one open NOTE ON per (channel, sent note). A retrigger first closes the open one; STOP, every section end/transition and a mode change
 * close what is open; if MIDI OUT was disabled/disconnected in between (router epoch changed) the router has already released it, so nothing is sent.
 * Never a global All Notes Off.
 */
enum class E343DrumNoteOffMode { LEGACY, AUTHORED, SHORT_GATE }

/** Plain snapshot of the experiment (no Android types) for the UI. */
data class E343DrumNoteOffSnapshot(val mode: String, val gateMs: Int, val gates: List<Int>, val styleName: String, val styleInScope: Boolean, val routerWired: Boolean,
    val tracked: Long, val offAuthored: Long, val offGate: Long, val offRetrigger: Long, val offRelease: Long, val dropped: Long, val open: Int)

/** The app's single instance (wired in MainViewModel). Tests may create their own [E343DrumNoteOffExperiment]. */
object E343DrumNoteOff : E343DrumNoteOffExperiment()

open class E343DrumNoteOffExperiment {
    companion object {
        const val CHANNEL = 9
        const val NOTE = 26
        val GATES_MS = intArrayOf(40, 80, 120, 200, 300)
    }
    @Volatile var mode = E343DrumNoteOffMode.LEGACY; private set
    @Volatile var gateMs = 120; private set
    /** File name of the loaded Style (set by ArrangerBrain.loadStyle). */
    @Volatile var styleName = ""
    /** Router probe: (channel, note) -> (epoch shl 32) or (NOTE_ONs written and not yet released for that note). Null = no MIDI OUT router wired: never in scope. */
    @Volatile var probe: ((Int, Int) -> Long)? = null

    private class Open(val sentNote: Int, val gen: Long, val epoch: Long, val off: (Int) -> Unit)
    private val lock = Any()
    private val open = HashMap<Int, Open>()       // key = Style note (only NOTE is ever in scope); the entry keeps the number actually sent
    private var gen = 0L
    private val stats = LongArray(6)              // 0 on tracked, 1 off authored, 2 off gate, 3 off retrigger, 4 off release, 5 dropped (epoch changed / not written)
    private val timer by lazy { java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "E343DrumNoteOffGate").apply { isDaemon = true } } }

    fun inScope(channel: Int, styleNote: Int) =
        mode != E343DrumNoteOffMode.LEGACY && channel == CHANNEL && styleNote == NOTE && probe != null && styleName.contains("EnglishWaltz2", ignoreCase = true)

    /** Wraps the MIDI OUT NOTE_ON of a drum event. Out of scope: just [send]. */
    fun noteOn(channel: Int, styleNote: Int, sentNote: Int, send: () -> Unit, off: (Int) -> Unit) {
        if (!inScope(channel, styleNote)) { send(); return }
        val p = probe ?: run { send(); return }
        synchronized(lock) {
            open.remove(styleNote)?.let { closeLocked(it, 3) }      // retrigger: close the previous instance first, then the new NOTE ON
            val before = p(channel, sentNote)
            send()
            val after = p(channel, sentNote)
            if ((after and 0xFFFFFFFFL) <= (before and 0xFFFFFFFFL) || (after ushr 32) != (before ushr 32)) { stats[5]++; return } // not written (muted / off / disconnected)
            val o = Open(sentNote, ++gen, after ushr 32, off); open[styleNote] = o; stats[0]++
            if (mode == E343DrumNoteOffMode.SHORT_GATE) { val g = o.gen; timer.schedule({ gateExpired(styleNote, g) }, gateMs.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS) }
        }
    }

    /** The Style's own NOTE OFF of a drum note (the sequencer drops it otherwise). True if a NOTE OFF was sent. */
    fun authoredOff(channel: Int, styleNote: Int): Boolean {
        if (channel != CHANNEL || styleNote != NOTE) return false
        synchronized(lock) { val o = open.remove(styleNote) ?: return false; return closeLocked(o, 1) }
    }

    /** STOP / section end / transition / mode change: close every open instance (only ours, never All Notes Off). */
    fun releaseAll(reason: String): Int = synchronized(lock) {
        if (open.isEmpty()) return 0
        val list = open.values.toList(); open.clear()
        val n = list.count { closeLocked(it, 4) }
        com.yourapp.yamahaarranger.ui.DebugLog.add("E343 DRUM NOTE OFF release reason=$reason open=${list.size} sent=$n")
        n
    }

    fun setMode(m: E343DrumNoteOffMode) { releaseAll("MODE ${mode.name}->${m.name}"); mode = m; com.yourapp.yamahaarranger.ui.DebugLog.add("E343 DRUM NOTE OFF mode=${m.name} gate=${gateMs}ms scope=EnglishWaltz2 ch10 note$NOTE") }
    fun setGate(ms: Int) { gateMs = ms.coerceIn(10, 1000) }
    /** Explicit mode from the UI (button name = enum name). False for an unknown name; nothing changes then. */
    fun setModeByName(name: String): Boolean {
        val m = E343DrumNoteOffMode.values().firstOrNull { it.name == name } ?: return false
        if (m != mode) setMode(m)
        return true
    }
    /** Saved setting (one small text file). Only the mode and the gate are stored; the scope is fixed in code and is never stored. */
    fun encodeSetting(): String = "mode=" + mode.name + "\ngate=" + gateMs + "\n"
    /**
     * Strict restore. Anything missing, unreadable or invalid gives LEGACY (the global default) and the 120 ms gate;
     * a gate that is not one of [GATES_MS] gives 120 ms. Returns the restored mode.
     */
    fun restoreSetting(text: String?): E343DrumNoteOffMode {
        val kv = (text ?: "").lineSequence().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
        val m = E343DrumNoteOffMode.values().firstOrNull { it.name == kv["mode"] } ?: E343DrumNoteOffMode.LEGACY
        val g = kv["gate"]?.toIntOrNull()?.takeIf { it in GATES_MS } ?: 120
        setGate(g); setMode(m)
        return m
    }
    /** Read-only state for the RIGHT DIAG experiment page. */
    fun snapshot(): E343DrumNoteOffSnapshot = synchronized(lock) {
        E343DrumNoteOffSnapshot(mode.name, gateMs, GATES_MS.toList(), styleName, styleName.contains("EnglishWaltz2", true), probe != null,
            stats[0], stats[1], stats[2], stats[3], stats[4], stats[5], open.size)
    }
    fun nextMode() = setMode(E343DrumNoteOffMode.values()[(mode.ordinal + 1) % E343DrumNoteOffMode.values().size])
    fun nextGate() = setGate(GATES_MS.firstOrNull { it > gateMs } ?: GATES_MS[0])
    fun openCount() = synchronized(lock) { open.size }
    fun resetStats() = synchronized(lock) { stats.fill(0) }
    fun report(): String = synchronized(lock) {
        "E343 DRUM NOTE OFF experiment: mode=${mode.name} gate=${gateMs}ms style='${styleName}' inScopeStyle=${styleName.contains("EnglishWaltz2", true)} " +
            "tracked=${stats[0]} offAuthored=${stats[1]} offGate=${stats[2]} offRetrigger=${stats[3]} offRelease=${stats[4]} dropped=${stats[5]} open=${open.size}"
    }

    private fun gateExpired(styleNote: Int, g: Long) = synchronized(lock) {
        val o = open[styleNote] ?: return@synchronized
        if (o.gen != g) return@synchronized
        open.remove(styleNote); closeLocked(o, 2)
    }

    private fun closeLocked(o: Open, kind: Int): Boolean {
        val p = probe
        val now = p?.invoke(CHANNEL, o.sentNote)
        if (now == null || (now ushr 32) != o.epoch || (now and 0xFFFFFFFFL) == 0L) { stats[5]++; return false } // router already released it (disabled/disconnected/panic)
        o.off(o.sentNote); stats[kind]++
        return true
    }
}
