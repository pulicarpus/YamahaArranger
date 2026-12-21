package com.yourapp.yamahaarranger.ui

// BEGIN REG PHASE2 IMPORT
import kotlinx.coroutines.async
// END REG PHASE2 IMPORT
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yourapp.yamahaarranger.arranger.ArrangerBrain
import com.yourapp.yamahaarranger.arranger.ArrangerSection
import com.yourapp.yamahaarranger.audio.MixerConsoleState
import com.yourapp.yamahaarranger.audio.KeyboardMixerDetail
import com.yourapp.yamahaarranger.audio.ReleaseControlState
import com.yourapp.yamahaarranger.audio.StyleMixerChannels
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import com.yourapp.yamahaarranger.audio.KeyboardPart
import com.yourapp.yamahaarranger.audio.AudioEngineManager
import com.yourapp.audio.SoundFontInspector
import com.yourapp.midi.MidiInputManager
import com.yourapp.yamahaarranger.style.StyleRepository
import com.yourapp.yamahaarranger.style.StyleChannelOverride
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import com.yourapp.yamahaarranger.lifecycle.ReadyToPlayGate
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock

object DebugLog {
    private const val MAX_LINES = 30
    private const val MAX_FULL_LINES = 30000
    // The monitor protects bounded append/copy/clear only. No external call,
    // formatter, JNI, MIDI or callback is made while holding it.
    private val logLock = Any()
    private val _lines = java.util.ArrayDeque<String>(MAX_LINES)
    private val _fullLines = java.util.ArrayDeque<String>(MAX_FULL_LINES)
    private val timestamp = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }
    private class LogTiming {
        @Volatile var active = true
        val count = java.util.concurrent.atomic.AtomicLong(0)
        val formatNs = java.util.concurrent.atomic.AtomicLong(0)
        val maxFormatNs = java.util.concurrent.atomic.AtomicLong(0)
        val maxWaitNs = java.util.concurrent.atomic.AtomicLong(0)
        val maxHoldNs = java.util.concurrent.atomic.AtomicLong(0)
        fun maximum(a: java.util.concurrent.atomic.AtomicLong, v: Long) {
            var old = a.get()
            while (v > old && !a.compareAndSet(old, v)) old = a.get()
        }
        fun record(format: Long, wait: Long, hold: Long) {
            if (!active) return
            count.incrementAndGet(); formatNs.addAndGet(format)
            maximum(maxFormatNs, format); maximum(maxWaitNs, wait); maximum(maxHoldNs, hold)
        }
    }
    @Volatile private var timing: LogTiming? = null
    fun beginTiming() { timing?.active = false; timing = LogTiming() }
    fun endTiming() { timing?.active = false }
    fun timingReport(): String {
        val t = timing ?: return "F12_LOGGER unavailable=1"
        return "F12_LOGGER active=${t.active} calls=${t.count.get()} formatTotalNs=${t.formatNs.get()} maxFormatNs=${t.maxFormatNs.get()} maxWaitNs=${t.maxWaitNs.get()} maxHoldNs=${t.maxHoldNs.get()} snapshotAtomic=0 audioCauseProven=0"
    }
    @Volatile private var longText: String = ""
    @JvmStatic fun add(msg: String) {
        if (com.yourapp.yamahaarranger.audio.DiagMinimal.dropLog(msg)) return // DIAG_MINIMAL: HOT line dropped before timestamp, lock and retention
        val diagnostic = timing?.takeIf { it.active }
        val began = if (diagnostic != null) System.nanoTime() else 0L
        val formatter = timestamp.get()
        // Preserve system timezone changes as well as the original format.
        formatter.timeZone = java.util.TimeZone.getDefault()
        val line = "[${formatter.format(Date())}] $msg"
        val formatted = if (diagnostic != null) System.nanoTime() else 0L
        var acquired = 0L
        var released = 0L
        synchronized(logLock) {
            if (diagnostic != null) acquired = System.nanoTime()
            if (_lines.size == MAX_LINES) _lines.removeFirst()
            _lines.addLast(line)
            if (_fullLines.size == MAX_FULL_LINES) _fullLines.removeFirst()
            _fullLines.addLast(line)
            if (diagnostic != null) released = System.nanoTime()
        }
        diagnostic?.record(formatted - began, acquired - formatted, released - acquired)
    }
    @JvmStatic fun traceAudio(msg: String) = add("🔊 AUDIO $msg")
    @JvmStatic fun traceMidi(msg: String) = add("📤 MIDI OUT $msg")
    @JvmStatic fun traceError(msg: String) = add("❌ ERROR $msg")
    fun getAll(): List<String> = synchronized(logLock) { _lines.toList() }
    fun getFullAll(): List<String> = synchronized(logLock) { _fullLines.toList() }
    fun setLongText(text: String) { longText = text }
    fun getLongText(): String = longText
    fun getFullText(): String = getFullAll().joinToString("\n")
    fun clear() { synchronized(logLock) { _lines.clear(); _fullLines.clear(); longText = "" } }
}

data class VoiceSlot(
    val channel: Int, val label: String, val program: Int, val bank: Int = 0,
    val locked: Boolean = false, val styleVolume: Int = 127, val styleMuted: Boolean = false,
    val stylePan: Int = 64, val styleExpression: Int = 127,
    val styleReverb: Int = 40, val styleChorus: Int = 0, val sf2Name: String? = null,
    /** CPV manual voice saved for this style, if any. */
    val overridePin: com.yourapp.yamahaarranger.style.StyleVoicePin? = null,
    /** ACTIVE, UNVERIFIED (readback failed) or STALE (saved preset not loaded); null without override. */
    val overrideStatus: String? = null
) {
    val hasOverride: Boolean get() = overridePin != null
    fun displayName(): String {
        val raw = sf2Name?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            val n = raw.lowercase().replace(Regex("\\s+"), "")
            when {
                n == "add-dr" || n == "adddr" -> return "Add Drums"
                n == "main-dr" || n == "maindr" -> return "Main Drums"
                n == "piano00" || n == "piano0" -> return "Acoustic Grand Piano"
                n == "bass33" -> return "Finger Bass"
                n == "guitar27" -> return "Clean Guitar"
            }
            val trailing = n.takeLastWhile { it.isDigit() }.toIntOrNull()
            if (trailing != null && trailing in 0..127) {
                GM_VOICES.firstOrNull { it.second == trailing }?.first?.let { return it }
            }
            return raw
        }
        if (bank == 128) return "DRUM KIT"
        return GM_VOICES.firstOrNull { it.second == program }?.first ?: "prog$program"
    }
    fun isDrum(): Boolean = bank == 128
}

val GM_VOICES: List<Pair<String, Int>> = listOf(
    "Piano" to 0, "Bright Piano" to 1, "E.Grand Piano" to 2, "Honky Tonk" to 3,
    "E.Piano 1" to 4, "E.Piano 2" to 5, "Harpsichord" to 6, "Clavi" to 7,
    "Celesta" to 8, "Glockenspiel" to 9, "Music Box" to 10, "Vibraphone" to 11,
    "Marimba" to 12, "Xylophone" to 13, "Tubular Bells" to 14, "Dulcimer" to 15,
    "Drawbar Organ" to 16, "Perc Organ" to 17, "Rock Organ" to 18, "Church Organ" to 19,
    "Reed Organ" to 20, "Accordion" to 21, "Harmonica" to 22, "Tango Accordion" to 23,
    "Nylon Guitar" to 24, "Steel Guitar" to 25, "Jazz Guitar" to 26, "Clean Guitar" to 27,
    "Muted Guitar" to 28, "Overdrive Gt" to 29, "Distortion Gt" to 30, "Guitar Harmonics" to 31,
    "Acoustic Bass" to 32, "Finger Bass" to 33, "Pick Bass" to 34, "Fretless Bass" to 35,
    "Slap Bass 1" to 36, "Slap Bass 2" to 37, "Synth Bass 1" to 38, "Synth Bass 2" to 39,
    "Violin" to 40, "Viola" to 41, "Cello" to 42, "Contrabass" to 43, "Tremolo Strings" to 44,
    "Pizzicato Strings" to 45, "Orchestral Harp" to 46, "Timpani" to 47,
    "Strings Ensemble 1" to 48, "Strings Ensemble 2" to 49, "Synth Strings 1" to 50, "Synth Strings 2" to 51,
    "Choir Aahs" to 52, "Voice Oohs" to 53, "Synth Voice" to 54, "Orchestra Hit" to 55,
    "Trumpet" to 56, "Trombone" to 57, "Tuba" to 58, "Muted Trumpet" to 59, "French Horn" to 60,
    "Brass Section" to 61, "Synth Brass 1" to 62, "Synth Brass 2" to 63,
    "Soprano Sax" to 64, "Alto Sax" to 65, "Tenor Sax" to 66, "Baritone Sax" to 67,
    "Oboe" to 68, "English Horn" to 69, "Bassoon" to 70, "Clarinet" to 71,
    "Piccolo" to 72, "Flute" to 73, "Recorder" to 74, "Pan Flute" to 75, "Blown Bottle" to 76,
    "Shakuhachi" to 77, "Whistle" to 78, "Ocarina" to 79,
    "Synth Lead (Square)" to 80, "Synth Lead (Saw)" to 81, "Synth Lead (Calliope)" to 82,
    "Synth Lead (Chiff)" to 83, "Synth Lead (Charang)" to 84, "Synth Lead (Voice)" to 85,
    "Synth Lead (Fifths)" to 86, "Synth Lead (Bass+Lead)" to 87,
    "Synth Pad (New Age)" to 88, "Synth Pad (Warm)" to 89, "Synth Pad (Polysynth)" to 90,
    "Synth Pad (Choir)" to 91, "Synth Pad (Bowed)" to 92, "Synth Pad (Metallic)" to 93,
    "Synth Pad (Halo)" to 94, "Synth Pad (Sweep)" to 95,
    "FX (Rain)" to 96, "FX (Soundtrack)" to 97, "FX (Crystal)" to 98, "FX (Atmosphere)" to 99,
    "FX (Brightness)" to 100, "FX (Goblins)" to 101, "FX (Echoes)" to 102, "FX (Sci-Fi)" to 103,
    "Sitar" to 104, "Banjo" to 105, "Shamisen" to 106, "Koto" to 107, "Kalimba" to 108,
    "Bagpipe" to 109, "Fiddle" to 110, "Shanai" to 111, "Tinkle Bell" to 112, "Agogo" to 113,
    "Steel Drums" to 114, "Woodblock" to 115, "Taiko Drum" to 116, "Melodic Tom" to 117,
    "Synth Drum" to 118, "Reverse Cymbal" to 119, "Guitar Fret Noise" to 120, "Breath Noise" to 121,
    "Seashore" to 122, "Bird Tweet" to 123, "Telephone Ring" to 124, "Helicopter" to 125,
    "Applause" to 126, "Gunshot" to 127
)

fun defaultVoices(): List<VoiceSlot> = (0..15).map { ch ->
    when (ch) {
        9 -> VoiceSlot(9, "Ch9 (Drum)", 0, 128)
        10 -> VoiceSlot(10, "Ch10 (Bass)", 33)
        11 -> VoiceSlot(11, "Ch11 (Chord1)", 0)
        12 -> VoiceSlot(12, "Ch12 (Chord2)", 24)
        13 -> VoiceSlot(13, "Ch13 (Pad)", 48)
        14 -> VoiceSlot(14, "Ch14 (Phrase1)", 56)
        15 -> VoiceSlot(15, "Ch15 (Phrase2)", 65)
        else -> VoiceSlot(ch, "Ch$ch", 0)
    }
}

data class KeyboardVoiceSlot(
    val layer: Int,
    val label: String,
    val program: Int,
    val bank: Int = 0,
    val enabled: Boolean = false,
    val name: String? = null,
    val soundFontId: Long = 0,
    val soundFontName: String = "",
    val available: Boolean = true
) {
    fun displayName(): String {
        if (!available) return "Unavailable: ${name.orEmpty()}"
        name?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return GM_VOICES.firstOrNull { it.second == program }?.first ?: "prog$program"
    }
}

fun defaultKeyboardVoices(): List<KeyboardVoiceSlot> = listOf(
    KeyboardVoiceSlot(0, "RIGHT 1", 0, 0, enabled = true, name = "Piano"),
    KeyboardVoiceSlot(1, "RIGHT 2", 0, 0, enabled = false, name = "Piano"),
    KeyboardVoiceSlot(2, "RIGHT 3", 0, 0, enabled = false, name = "Piano"),
    KeyboardVoiceSlot(3, "LEFT", 0, 0, enabled = true, name = "Piano")
)

data class MainUiState(
    val styleName: String = "No Style Loaded", val tempoBpm: Int = 120, val transpose: Int = 0,
    val isPlaying: Boolean = false, val activeSection: String = "Main A", val detectedChordLabel: String = "", val autoFill: Boolean = true,
    val midiStatus: String = "No MIDI device", val midiOutEnabled: Boolean = false, val soundFontName: String = "None",
    val styleVolume: Int = 127, val leftVolume: Int = 100, val right1Volume: Int = 100, val right2Volume: Int = 100, val right3Volume: Int = 100, val masterVolume: Int = 100,
    val activeBank: Int = 1, val activeRegSlot: Int = 0, val voiceName: String = "GrandPiano",
    val right2Name: String = "OFF", val splitPoint: String = "C4",
    val acmpEnabled: Boolean = true, val leftVoiceEnabled: Boolean = true,
    val activeTranspose: Int = 0, val pendingTranspose: Int? = null, val rightOctaves: List<Int> = listOf(0, 0, 0), val sustainEnabled: Boolean = false, val releaseTime: Int = 64, val releaseEnabled: Boolean = true, val effectiveReleaseTime: Int = 64,
    val rightVoices: List<KeyboardVoiceSlot> = defaultKeyboardVoices(),
    val voiceAssignments: List<VoiceSlot> = emptyList(),
    val availableSoundFonts: List<Pair<Uri, String>> = emptyList(),
    val styleFolders: List<StyleFolder> = emptyList(),
    val styleFiles: List<Pair<Uri, String>> = emptyList(),
    val sf2Presets: List<AudioEngineManager.SfPreset> = emptyList(),
    val sf2Reports: List<SoundFontInspector.Report> = emptyList(),
    val sf2ScanInProgress: Boolean = false,
    val startReady: Boolean = false,
    val readinessReason: String = "Preparing resources..."
)

@HiltViewModel
class MainViewModel @Inject constructor(
    private val arrangerBrain: ArrangerBrain,
    private val styleRepository: StyleRepository,
    private val contentResolver: ContentResolverProvider,
    private val midiInputManager: MidiInputManager,
    private val audioEngine: AudioEngineManager
) : ViewModel() {
    // BEGIN LIVE PHASE3 STATE
    private val liveRegistrationState = MutableStateFlow(LiveRegistrationState())
    val liveRegistration: StateFlow<LiveRegistrationState> = liveRegistrationState
    private val liveRequestId = java.util.concurrent.atomic.AtomicLong()

    /** In-memory wiring only; bank creation/SAVE and disk persistence belong to Phase 4. */
    fun installLiveRegistrationBanks(banks: List<com.yourapp.yamahaarranger.registration.RegistrationBank>,
        freeze: com.yourapp.yamahaarranger.registration.FreezeFlags = com.yourapp.yamahaarranger.registration.FreezeFlags()) {
        require(banks.map { it.id }.distinct().size == banks.size && banks.all { it.slots.size == 8 })
        liveRequestId.incrementAndGet()
        liveRegistrationState.value = LiveRegistrationState(banks=banks.map { it.copy(slots=it.slots.toList()) },
            freeze=freeze,message=if(banks.isEmpty()) "NO BANK LOADED" else "READY")
    }
    fun onLiveBankChange(delta: Int) {
        val library=phase4Library
        if(library==null) liveRegistrationState.update { it.move(delta) }
        else { val target=liveRegistrationState.value.move(delta).bank ?: return
            viewModelScope.launch { library.selectBank(target.id) } }
    }
    fun onLiveRegRecall(index: Int): Boolean {
        if(phase4Library?.state?.value?.saving==true) return false
        val snapshot=liveRegistrationState.value
        val bank=snapshot.bank ?: return false
        if(bank.id in (phase4Library?.state?.value?.readOnly ?: emptySet())) return false
        val slot=snapshot.slot(index) ?: return false
        val token=liveRequestId.incrementAndGet()
        liveRegistrationState.update { it.copy(selectedBankId=bank.id,selectedSlot=index,
            selectedMode=slot.outputMode,selectedHasExternal=slot.parts.any { p -> p.external!=null },
            recalling=true,report=null,message="RECALL ${bank.name} ${index+1}…") }
        val completion=registrationCoordinator.recall("${bank.id}:$index",slot,snapshot.freeze)
        viewModelScope.launch {
            val report=try { completion.await() } catch(_: CancellationException) { null }
            if(liveRequestId.get()!=token) return@launch
            liveRegistrationState.update { current -> current.copy(recalling=false,report=report,
                message=liveRecallMessage(report)) }
        }
        return true
    }
    private val liveMainLetter=MutableStateFlow("A")
    init {
        viewModelScope.launch {
            arrangerBrain.state.collect { state ->
                val letter=when(state.currentSection) {
                    ArrangerSection.MainA -> "A"; ArrangerSection.MainB -> "B"
                    ArrangerSection.MainC -> "C"; ArrangerSection.MainD -> "D"; else -> null
                }
                if(letter!=null) liveMainLetter.value=letter
            }
        }
    }
    fun onLiveMainSelected(letter: String) {
        require(letter in listOf("A","B","C","D"))
        liveMainLetter.value=letter
        onSectionSelected("Main $letter")
    }
    fun onLiveFill() { onSectionSelected("Fill ${liveMainLetter.value}") }
    // END LIVE PHASE3 STATE

    // BEGIN LIVE V3 STATE
    /** Read-only: which sections the loaded style's parsed table contains. UNKNOWN until a style has been parsed. */
    private val liveSectionInventoryState = MutableStateFlow(LiveSectionInventory.UNKNOWN)
    val liveSectionInventory: StateFlow<LiveSectionInventory> = liveSectionInventoryState
    // END LIVE V3 STATE

    // BEGIN LIVE PHASE4 ADDITIONS
    private var phase4Library: com.yourapp.yamahaarranger.registration.RegistrationLibraryController? = null
    private val phase4State = MutableStateFlow(com.yourapp.yamahaarranger.registration.RegistrationLibraryState())
    val liveLibrary: StateFlow<com.yourapp.yamahaarranger.registration.RegistrationLibraryState> = phase4State
    fun initializeLiveLibrary(directory: java.nio.file.Path) {
        if(phase4Library!=null) return
        val library=com.yourapp.yamahaarranger.registration.RegistrationLibraryController(
            com.yourapp.yamahaarranger.registration.AtomicBankStore(directory))
        phase4Library=library
        viewModelScope.launch {
            library.state.collect { saved ->
                phase4State.value=saved
                if(saved.loaded) liveRegistrationState.update { old -> old.copy(banks=saved.banks,
                    bankIndex=saved.banks.indexOfFirst { it.id==saved.manifest.activeBankId }.coerceAtLeast(0),
                    freeze=saved.manifest.freeze,message=if(old.recalling) old.message else saved.message) }
            }
        }
        viewModelScope.launch { library.load() }
        viewModelScope.launch { while(true) { delay(100);library.tick() } }
    }
    fun onLiveSaveArm(heldMs: Long) { phase4Library?.arm(heldMs,registrationCoordinator.busy.value) }
    fun onLiveSaveOptions(mode: com.yourapp.yamahaarranger.registration.OutputMode, tempo: Boolean, transpose: Boolean) {
        phase4Library?.options(mode,tempo,transpose)
    }
    fun onLiveSlotTap(index: Int, name: String) {
        val library=phase4Library ?: return
        if(library.state.value.save.armed(System.nanoTime()/1_000_000)) {
            viewModelScope.launch {
                library.saveSlot(index,name,{ registrationCoordinator.busy.value }) {
                    // Wait for any already-started native voice operation, then snapshot actual state.
                    awaitRegistrationVoicesIdle()
                    check(!registrationCoordinator.busy.value) { "WAIT: RECALLING" }
                    check(!audioEngine.readiness.operations.isLocked) { "WAIT: ENGINE OPERATION" }
                    registrationPort.snapshot()
                }
            }
        } else onLiveRegRecall(index)
    }
    fun onLiveUndoSave() { val library=phase4Library ?: return
        viewModelScope.launch { library.undoSave(registrationCoordinator.busy.value) } }
    fun onLiveCreateBank(name: String) { val library=phase4Library ?: return
        if(!registrationCoordinator.busy.value) viewModelScope.launch { library.createBank(name) } }
    fun onLiveFreeze(flags: com.yourapp.yamahaarranger.registration.FreezeFlags) { val library=phase4Library ?: return
        viewModelScope.launch { library.freeze(flags) } }
    fun onLiveDefaultMode(mode: com.yourapp.yamahaarranger.registration.OutputMode) { val library=phase4Library ?: return
        viewModelScope.launch { library.defaultMode(mode) } }
    fun onLiveAddExternal(voice: com.yourapp.yamahaarranger.registration.ExternalVoice) { val library=phase4Library ?: return
        viewModelScope.launch { library.addExternal(voice) } }
    fun onLiveExternalSelected(channel: Int, voice: com.yourapp.yamahaarranger.registration.ExternalVoice) {
        if(registrationCoordinator.busy.value || phase4State.value.saving) return
        selectExternalVoice(KeyboardPart.fromChannel(channel),voice)
    }
    // END LIVE PHASE4 ADDITIONS

    // BEGIN REG PHASE2 ADDITIONS
    private val registrationExternal = MutableStateFlow<List<com.yourapp.yamahaarranger.registration.ExternalVoice?>>(List(4) { null })
    val currentExternal: StateFlow<List<com.yourapp.yamahaarranger.registration.ExternalVoice?>> = registrationExternal
    private val registrationVoiceMutex = kotlinx.coroutines.sync.Mutex()
    private val registrationPending = java.util.concurrent.ConcurrentLinkedQueue<kotlinx.coroutines.Deferred<com.yourapp.yamahaarranger.registration.VoiceResult>>()

    /** Recall SF2 never mirrors bank/program to MIDI OUT; legacy manual API below is unchanged. */
    suspend fun applyKeyboardVoice(part: KeyboardPart, preset: AudioEngineManager.SfPreset,
        mirrorToMidiOut: Boolean = false, isCurrent: () -> Boolean = { true }, timeoutMs: Long = 1500): com.yourapp.yamahaarranger.registration.VoiceResult {
        val failed = com.yourapp.yamahaarranger.registration.VoiceResult.FAILED
        val superseded = com.yourapp.yamahaarranger.registration.VoiceResult.SUPERSEDED
        if(mirrorToMidiOut || timeoutMs <= 0) return failed
        if(!isCurrent()) return superseded
        val layer=part.channel
        val request=voiceRequestIds.incrementAndGet(layer)
        val operation=viewModelScope.async(Dispatchers.Default) {
            withContext(NonCancellable) {
                registrationVoiceMutex.withLock {
                    if(!isCurrent() || voiceRequestIds.get(layer)!=request) return@withLock superseded
                    try {
                        val ok=audioEngine.selectKeyboardPreset(layer,preset) { isCurrent() && voiceRequestIds.get(layer)==request }
                        if(voiceRequestIds.get(layer)!=request) return@withLock superseded
                        // Publish physical native completion even when recall generation changed.
                        // Next serial recall must diff against what the synth actually applied (R-B).
                        if(ok) _rightVoices.update { slots -> slots.map { slot ->
                            if(slot.layer==layer) slot.copy(program=preset.program,bank=preset.bank,name=preset.name,
                                soundFontId=preset.soundFontId,soundFontName=preset.soundFontName,available=true) else slot
                        } }
                        if(!isCurrent()) superseded else if(ok) com.yourapp.yamahaarranger.registration.VoiceResult.APPLIED else failed
                    } catch(_: Exception) { failed }
                }
            }
        }
        registrationPending.add(operation)
        return withContext(NonCancellable) {
            try { kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { operation.await() }
                ?: com.yourapp.yamahaarranger.registration.VoiceResult.TIMEOUT }
            catch(_: CancellationException) { superseded }
            catch(_: Exception) { failed }
        }
    }

    suspend fun awaitRegistrationVoicesIdle() {
        withContext(NonCancellable) {
            while(true) {
                val op=registrationPending.peek() ?: break
                try { op.await() } catch(_: Exception) { /* Result already reported; always release the queue. */ }
                registrationPending.remove(op)
            }
        }
    }

    /**
     * The normal voice selector's external side: remember the identity the external keyboard is told about (so SAVE stores
     * what is on screen, never a stale EXT-list entry) and send exactly Bank MSB/LSB + Program, then the release time.
     * Registration recall reuses [selectExternalVoice] with the same values; there is no second mapping.
     */
    fun mirrorKeyboardVoiceToExternal(layer: Int, bank: Int, program: Int, name: String) {
        val voice=com.yourapp.yamahaarranger.registration.Sf2ExternalMapping.voiceFor(bank,program,name)
        registrationExternal.update { list -> list.mapIndexed { i, old -> if(i==layer) voice else old } }
        if(voice!=null && midiInputManager.midiOutEnabled) {
            midiInputManager.sendProgramChange(layer,voice.program,voice.msb,voice.lsb)
            // A voice change may restore the external voice's own release.
            if(layer in 0..2) midiInputManager.sendReleaseTime(layer,_releaseControl.value.effectiveValue)
        }
    }

    /** Explicit external identity only. OFF stores the selection, never queues MIDI for reconnect. */
    fun selectExternalVoice(part: KeyboardPart, voice: com.yourapp.yamahaarranger.registration.ExternalVoice) {
        require(voice.msb in 0..127 && voice.lsb in 0..127 && voice.program in 0..127)
        registrationExternal.update { list -> list.mapIndexed { i, old -> if(i==part.channel) voice else old } }
        if(midiInputManager.midiOutEnabled) midiInputManager.sendProgramChange(part.channel,voice.program,voice.msb,voice.lsb)
    }
    fun nudgeTempo(delta: Int) { arrangerBrain.setTempo((arrangerBrain.state.value.tempoBpm.toLong()+delta).coerceIn(20,280).toInt()) }

    val registrationCoordinator by lazy { com.yourapp.yamahaarranger.registration.RegistrationCoordinator(viewModelScope, registrationPort) }
    private val registrationPort = object : com.yourapp.yamahaarranger.registration.RegistrationPort {
        override suspend fun snapshot(): com.yourapp.yamahaarranger.registration.RecallSnapshot {
            val brain=arrangerBrain.state.value
            return com.yourapp.yamahaarranger.registration.RecallSnapshot(_rightVoices.value.map { slot ->
                com.yourapp.yamahaarranger.registration.PartSetup(
                    if(slot.soundFontId>0 && slot.available) com.yourapp.yamahaarranger.registration.Sf2VoiceRef(slot.soundFontName,slot.bank,slot.program,slot.name.orEmpty()) else null,
                    registrationExternal.value[slot.layer],if(slot.layer==3) brain.leftVoiceEnabled else slot.enabled,keyboardVolume(slot.layer).value)
            },com.yourapp.yamahaarranger.registration.ReleaseSetup(_releaseControl.value.knobValue,_releaseControl.value.enabled),
                brain.tempoBpm,_transpose.value,List(4) { voiceRequestIds.get(it) },brain.acmpEnabled,brain.rightOctaves)
        }
        override suspend fun catalog() = audioEngine.loadedSoundFontPresets().map {
            com.yourapp.yamahaarranger.registration.Sf2VoiceRef(it.soundFontName,it.bank,it.program,it.name)
        }
        override fun midiOutActive() = midiInputManager.midiOutEnabled
        override suspend fun applySf2(part: com.yourapp.yamahaarranger.registration.Part, voice: com.yourapp.yamahaarranger.registration.Sf2VoiceRef, isCurrent: () -> Boolean): com.yourapp.yamahaarranger.registration.VoiceResult {
            if(!isCurrent()) return com.yourapp.yamahaarranger.registration.VoiceResult.SUPERSEDED
            val matches=audioEngine.loadedSoundFontPresets().filter { it.soundFontName==voice.sf2FileName && it.bank==voice.bank && it.program==voice.program && it.name==voice.presetName }
            val preset=matches.singleOrNull() ?: return com.yourapp.yamahaarranger.registration.VoiceResult.FAILED
            val result=applyKeyboardVoice(KeyboardPart.fromChannel(part.channel),preset,mirrorToMidiOut=false,isCurrent=isCurrent)
            // Keep the saved-external identity in step with the SF2 voice now on screen (no MIDI here: INTERNAL stays silent).
            if(result==com.yourapp.yamahaarranger.registration.VoiceResult.APPLIED) {
                val derived=com.yourapp.yamahaarranger.registration.Sf2ExternalMapping.voiceFor(preset.bank,preset.program,preset.name)
                registrationExternal.update { list -> list.mapIndexed { i, old -> if(i==part.channel) derived else old } }
            }
            return result
        }
        override suspend fun awaitSf2Idle() = awaitRegistrationVoicesIdle()
        override suspend fun apply(step: com.yourapp.yamahaarranger.registration.RecallStep, isCurrent: () -> Boolean): com.yourapp.yamahaarranger.registration.VoiceResult {
            if(!isCurrent()) return com.yourapp.yamahaarranger.registration.VoiceResult.SUPERSEDED
            when(step) {
                is com.yourapp.yamahaarranger.registration.RecallStep.External -> {
                    if(!midiInputManager.midiOutEnabled) return com.yourapp.yamahaarranger.registration.VoiceResult.FAILED
                    selectExternalVoice(KeyboardPart.fromChannel(step.part.channel),step.voice)
                    // Same follow-up as the normal selector (a voice change may restore the external voice's own release).
                    if(step.part.channel in 0..2) midiInputManager.sendReleaseTime(step.part.channel,_releaseControl.value.effectiveValue)
                }
                is com.yourapp.yamahaarranger.registration.RecallStep.Enabled -> {
                    if(step.part.channel==3) setLeftVoiceEnabled(step.value)
                    else if(_rightVoices.value[step.part.channel].enabled!=step.value) toggleRightVoice(step.part.channel)
                }
                is com.yourapp.yamahaarranger.registration.RecallStep.Volume -> when(step.part.channel) {
                    0 -> onRight1VolumeChange(step.value); 1 -> onRight2VolumeChange(step.value)
                    2 -> onRight3VolumeChange(step.value); 3 -> onLeftVolumeChange(step.value)
                }
                is com.yourapp.yamahaarranger.registration.RecallStep.Release -> _releaseControl.value=ReleaseControlState(step.value.knobValue.coerceIn(0,127),step.value.enabled)
                is com.yourapp.yamahaarranger.registration.RecallStep.Transpose -> {
                    _transpose.value=step.value.coerceIn(-12,12); arrangerBrain.setKeyboardTranspose(_transpose.value)
                }
                is com.yourapp.yamahaarranger.registration.RecallStep.Acmp -> arrangerBrain.setAcmpEnabled(step.value)
                is com.yourapp.yamahaarranger.registration.RecallStep.RightOctave -> arrangerBrain.setRightOctave(step.layer,step.value)
                is com.yourapp.yamahaarranger.registration.RecallStep.Tempo -> arrangerBrain.setTempo(step.value.coerceIn(20,280))
                is com.yourapp.yamahaarranger.registration.RecallStep.Sf2 -> return com.yourapp.yamahaarranger.registration.VoiceResult.FAILED
            }
            return com.yourapp.yamahaarranger.registration.VoiceResult.APPLIED
        }
    }
    // END REG PHASE2 ADDITIONS

    private val _styleName = MutableStateFlow("No Style Loaded")
    private val _midiStatus = MutableStateFlow("No MIDI device")
    private val _midiOutEnabled = MutableStateFlow(false)
    private val _transpose = MutableStateFlow(0)
    private val _sustainEnabled = MutableStateFlow(false)
    private val _releaseControl = MutableStateFlow(ReleaseControlState())
    private val _soundFontName = MutableStateFlow("None")
    private val _availableSoundFonts = MutableStateFlow<List<Pair<Uri, String>>>(emptyList())
    private val _styleFolders = MutableStateFlow<List<StyleFolder>>(emptyList())
    private val _styleFiles = MutableStateFlow<List<Pair<Uri, String>>>(emptyList())
    private val _sf2Presets = MutableStateFlow<List<AudioEngineManager.SfPreset>>(emptyList())
    private val _sf2Reports = MutableStateFlow<List<SoundFontInspector.Report>>(emptyList())
    private val _sf2ScanInProgress = MutableStateFlow(false)
    private val _styleVolume = MutableStateFlow(127)
    private val _leftVolume = MutableStateFlow(100)
    private val _right1Volume = MutableStateFlow(100)
    private val _right2Volume = MutableStateFlow(100)
    private val _right3Volume = MutableStateFlow(100)
    private val _masterVolume = MutableStateFlow(100)
    private val _mixerConsole = MutableStateFlow(MixerConsoleState())
    val mixerConsole: StateFlow<MixerConsoleState> = _mixerConsole
    private val _keyboardMixerDetails = MutableStateFlow(List(4) { KeyboardMixerDetail() })
    val keyboardMixerDetails: StateFlow<List<KeyboardMixerDetail>> = _keyboardMixerDetails
    private fun keyboardVolume(channel: Int) = listOf(_right1Volume, _right2Volume, _right3Volume, _leftVolume)[channel]
    private fun sendKeyboardGain(channel: Int) {
        com.yourapp.yamahaarranger.audio.PcmSessionControls.observeMute(channel,_mixerConsole.value.muted(channel))
        audioEngine.setChannelExpression(channel,_mixerConsole.value.keyboardGain(channel, keyboardVolume(channel).value))
    }
    private fun syncMixerMidiMute() {
        val focus = _mixerConsole.value
        midiInputManager.setMixerMutedChannels((0..3).filter { focus.muted(it) }.toSet() +
            _voiceAssignments.value.filter { focus.muted(it.channel, it.styleMuted) }.map { it.channel })
    }
    private fun applyMixerFocus() {
        syncMixerMidiMute()
        (0..3).forEach(::sendKeyboardGain)
        _voiceAssignments.value.forEach { slot ->
            arrangerBrain.setStyleChannelMute(slot.channel, _mixerConsole.value.muted(slot.channel, slot.styleMuted))
        }
    }
    fun toggleMixerKeyboardMute(channel: Int) {
        _mixerConsole.update { it.toggleMute(channel) }; syncMixerMidiMute(); sendKeyboardGain(channel)
    }
    fun toggleMixerSolo(channel: Int) {
        if (channel !in 0..3 && _voiceAssignments.value.none { it.channel == channel }) return
        _mixerConsole.update { it.toggleSolo(channel) }; applyMixerFocus()
    }
    fun clearMixerSolo() {
        if (_mixerConsole.value.solo.isEmpty()) return
        _mixerConsole.update { it.copy(solo = emptySet()) }; applyMixerFocus()
    }
    fun reconcileMixerChannels() {
        val channels = (0..3).toSet() + _voiceAssignments.value.map { it.channel }
        val previous = _mixerConsole.value
        _mixerConsole.update { it.retainChannels(channels) }
        syncMixerMidiMute()
        if (previous != _mixerConsole.value || _mixerConsole.value.solo.isNotEmpty() || _mixerConsole.value.keyboardMuted.isNotEmpty()) applyMixerFocus()
    }
    fun setKeyboardMixerDetail(channel: Int, detail: KeyboardMixerDetail) {
        require(channel in 0..3)
        val clamped = detail.copy(pan = detail.pan.coerceIn(0, 127), reverb = detail.reverb.coerceIn(0, 127), chorus = detail.chorus.coerceIn(0, 127))
        _keyboardMixerDetails.update { list -> list.mapIndexed { index, old -> if (index == channel) clamped else old } }
        audioEngine.setChannelMixer(channel, 127, clamped.pan,
            _mixerConsole.value.keyboardGain(channel, keyboardVolume(channel).value), clamped.reverb, clamped.chorus)
    }

    private val _activeBank = MutableStateFlow(1)
    private val _activeRegSlot = MutableStateFlow(0)
    private val _voiceAssignments = MutableStateFlow<List<VoiceSlot>>(emptyList())
    private val _rightVoices = MutableStateFlow(defaultKeyboardVoices())
    private val voiceRequestIds = java.util.concurrent.atomic.AtomicLongArray(4)
    private var activeChordNotes: List<Int> = emptyList()

    private val volumeState = combine(
        combine(_styleVolume, _leftVolume, _right1Volume, _right2Volume, _right3Volume) { s, l, r1, r2, r3 ->
            listOf(s, l, r1, r2, r3)
        },
        _masterVolume
    ) { volumes, master -> volumes to master }

    private val sf2InspectorState = combine(_sf2Reports, _sf2ScanInProgress) { reports, scanning ->
        reports to scanning
    }

    private val voiceAndSoundFontState = combine(
        combine(_activeBank, _activeRegSlot, _voiceAssignments) { b, r, v -> Triple(b, r, v) },
        combine(
            _rightVoices,
            combine(_availableSoundFonts, combine(_styleFolders, _styleFiles) { folders, styles -> folders to styles }) { sf, folderAndStyles -> sf to folderAndStyles },
            _sf2Presets,
            sf2InspectorState
        ) { rightVoices, filesAndStyles, presets, inspector ->
            Triple(rightVoices, filesAndStyles, presets) to inspector
        }
    ) { voiceData, sfData -> voiceData to sfData }

    private val baseUiState: StateFlow<MainUiState> = combine(
        arrangerBrain.state,
        combine(_styleName, _midiStatus) { s, m -> s to m },
        combine(_transpose, combine(_sustainEnabled, _releaseControl) { sustain, release -> sustain to release }, _soundFontName) { t, sustainRelease, sf -> Triple(t, sustainRelease, sf) },
        volumeState,
        voiceAndSoundFontState
    ) { arranger, styleMidi, transposeSf, volumesMaster, voiceDataSf ->
        val (styleName, midi) = styleMidi
        val (transpose, sustainRelease, sfName) = transposeSf
        val (sustain, releaseControl) = sustainRelease
        val (voiceVolumes, masterVol) = volumesMaster
        val (voiceData, sfData) = voiceDataSf
        val (bank, regSlot, voices) = voiceData
        val sfDataCore = sfData.first
        val inspectorData = sfData.second
        val rightVoices = sfDataCore.first
        val sfFiles = sfDataCore.second.first
        val styleFolders = sfDataCore.second.second.first
        val styleFiles = sfDataCore.second.second.second
        val sfPresets = sfDataCore.third
        val sf2Reports = inspectorData.first
        val sf2ScanInProgress = inspectorData.second
        MainUiState(
            styleName = styleName,
            styleFolders = styleFolders,
            styleFiles = styleFiles,
            tempoBpm = arranger.tempoBpm,
            transpose = transpose,
            isPlaying = arranger.isPlaying,
            activeSection = displayLabelFor(arranger.currentSection),
            detectedChordLabel = arranger.currentChordLabel,
            autoFill = arranger.autoFill,
            acmpEnabled = arranger.acmpEnabled,
            leftVoiceEnabled = arranger.leftVoiceEnabled,
            activeTranspose = arranger.activeTranspose, pendingTranspose = arranger.pendingTranspose, rightOctaves = arranger.rightOctaves,
            sustainEnabled = sustain,
            releaseTime = releaseControl.knobValue,
            releaseEnabled = releaseControl.enabled,
            effectiveReleaseTime = releaseControl.effectiveValue,
            midiStatus = midi,
            midiOutEnabled = _midiOutEnabled.value,
            soundFontName = sfName,
            styleVolume = voiceVolumes[0],
            leftVolume = voiceVolumes[1],
            right1Volume = voiceVolumes[2],
            right2Volume = voiceVolumes[3],
            right3Volume = voiceVolumes[4],
            masterVolume = masterVol,
            sf2Presets = sfPresets,
            sf2Reports = sf2Reports,
            sf2ScanInProgress = sf2ScanInProgress,
            activeBank = bank,
            activeRegSlot = regSlot,
            voiceName = rightVoices.getOrNull(0)?.displayName() ?: "OFF",
            right2Name = if (rightVoices.getOrNull(1)?.enabled == true) rightVoices.getOrNull(1)?.displayName() ?: "OFF" else "OFF",
            rightVoices = rightVoices.map { slot ->
                slot.copy(enabled = if (slot.layer == 3) arranger.leftVoiceEnabled else slot.enabled,
                    available = slot.soundFontId == 0L || sfPresets.any {
                        it.soundFontId == slot.soundFontId && it.bank == slot.bank && it.program == slot.program
                    })
            },
            voiceAssignments = voices,
            availableSoundFonts = sfFiles
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, MainUiState())

    val uiState = combine(baseUiState, audioEngine.readiness.state) { ui, ready ->
        val section = SECTION_BUTTON_MAP[ui.activeSection]?.styleName.orEmpty()
        ui.copy(startReady = ready.permits(section), readinessReason =
            if (ready.phase == ReadyToPlayGate.Phase.READY && !ready.permits(section))
                "Selected section unavailable" else ready.reason)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, MainUiState())

    private fun launchFontRequest(block: suspend (ReadyToPlayGate.Request) -> Unit) {
        _sf2Presets.value = emptyList()
        val request = audioEngine.readiness.beginFonts()
        viewModelScope.launch {
            var ok = false
            try {
                audioEngine.readiness.fontRequests.withLock {
                    if (!audioEngine.readiness.current(request)) return@withLock
                    fontRequestSucceeded = false
                    block(request)
                    ok = audioEngine.readiness.current(request) && fontRequestSucceeded
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DebugLog.add("❌ SF2 load failed: ${error.javaClass.simpleName}")
            } finally {
                try {
                    if (audioEngine.readiness.current(request)) {
                        val presets = withContext(NonCancellable + Dispatchers.Default) { audioEngine.loadedSoundFontPresets() }
                        if (audioEngine.readiness.current(request)) _sf2Presets.value = presets
                    }
                } finally { audioEngine.readiness.finishFonts(request, ok) }
            }
        }
    }
    // Serialized by the shared fontRequests mutex, including cache writes.
    private var fontRequestSucceeded = false

    init { com.yourapp.yamahaarranger.arranger.E343DrumNoteOff.probe = midiInputManager::midiOutNoteProbe } // read-only probe; the experiment stays LEGACY until switched in RIGHT DIAG
    init {
        audioEngine.onMixerControllers = midiInputManager::setMixerControllers
        audioEngine.onMixerMasterVolume = midiInputManager::setMixerMasterVolume
        midiInputManager.onOutputReady = {
            for (channel in 0..2) midiInputManager.sendReleaseTime(channel, _releaseControl.value.effectiveValue)
        }
        arrangerBrain.attachScope(viewModelScope)
        // Serial/conflated delivery keeps the last knob value authoritative,
        // without blocking the UI on a concurrent large SF2 load.
        viewModelScope.launch(Dispatchers.Default) {
            _releaseControl.map { it.effectiveValue }.distinctUntilChanged().collect { value ->
                arrangerBrain.setKeyboardReleaseTime(value)
                // Mirror RELEASE separately as CC72; mixer controllers use the effective-value observer.
                for (channel in 0..2) midiInputManager.sendReleaseTime(channel, value)
            }
        }
        DebugLog.add("🎵 ViewModel init")
        DebugLog.add("📂 SF2 folder: /storage/emulated/0/YamahaArranger/SF2")

        // IMPORTANT: initialize/load SF2 before opening the Oboe stream.
        // Loading a second SoundFont while the render stream is already
        // running has been the crash path on the device. FluidSynth can load
        // multiple SoundFonts, but SF2 loading is a non-realtime operation.
        // We therefore discover/copy/load first, enumerate presets, then start
        // the audio callback exactly once.
        launchFontRequest { request ->
            fontRequestSucceeded = false
            try {
                withContext(Dispatchers.IO) {
                    contentResolver.ensureSoundFontFolder()
                    _availableSoundFonts.value = contentResolver.listSoundFonts()
                }
                autoLoadSoundFont(request)
                DebugLog.add("📋 Cached SF2 inventory will be published after loading")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Exception) {
                DebugLog.add("❌ Startup SF2 init failed: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                withContext(Dispatchers.Default) { audioEngine.start() }
            }
        }

        // SET BY KEY: when armed, the next key press (USB or touch) becomes the split point and is NOT played; its release is swallowed.
        midiInputManager.onNoteOn = { note, velocity ->
            val picked = splitByKey.onPress(com.yourapp.yamahaarranger.audio.KeySource.USB_MIDI, note)
            if (picked != null) applySplit(picked) else arrangerBrain.onKeyboardNoteOn(note, velocity / 127f, com.yourapp.yamahaarranger.audio.RightInputSource.USB)
        }
        midiInputManager.onNoteOff = { note ->
            com.yourapp.yamahaarranger.audio.RightInputProbe.usbNoteOff(note)
            if (!splitByKey.onRelease(com.yourapp.yamahaarranger.audio.KeySource.USB_MIDI, note)) arrangerBrain.onKeyboardNoteOff(note)
        }
        midiInputManager.onSustainChange = { enabled ->
            _sustainEnabled.value = enabled
            arrangerBrain.setKeyboardSustain(enabled)
        }
    }

    /** Auto-connect at start and the CONNECT button: DEVICE ROUTING V1 opens the saved MIDI IN / MIDI OUT choices (AUTO = the previous rule). */
    fun connectFirstAvailableMidiDevice() {
        routingStarted = true
        deviceRouting.start()
        deviceRouting.reconnect()
    }
    fun refreshMidiConnection() { _midiStatus.value = "Connecting…"; connectFirstAvailableMidiDevice() }
    fun toggleMidiOut() {
        val newVal = !_midiOutEnabled.value
        if (newVal) {
            midiInputManager.setMixerStyleChannels(_voiceAssignments.value.map { it.channel }.toSet())
            midiInputManager.setMixerMasterVolume(_masterVolume.value)
            syncMixerMidiMute()
        }
        _midiOutEnabled.value = newVal; midiInputManager.midiOutEnabled = newVal
        if (newVal) for (channel in 0..2) midiInputManager.sendReleaseTime(channel, _releaseControl.value.effectiveValue)
        DebugLog.add(if (newVal) "📤 MIDI OUT: ON" else "📤 MIDI OUT: OFF")
        if (!routingNotifySuppressed) deviceRouting.onMidiOutToggled(newVal)
    }

    // ---- DEVICE ROUTING V1: SETTINGS -> MIDI & AUDIO ----
    @Volatile private var routingNotifySuppressed = false
    @Volatile private var routingStarted = false
    val deviceRouting by lazy {
        com.yourapp.yamahaarranger.routing.DeviceRoutingController(contentResolver.appContext(), midiInputManager, audioEngine,
            contentResolver.deviceRoutingFile(), viewModelScope)
    }
    init {
        // OUTPUT MODE: MIDI OUT through the existing MIDI OUT switch (same setup as the bar button), internal through the engine's output gate.
        deviceRouting.onOutputMode = { midiOut, internal ->
            if (_midiOutEnabled.value != midiOut) { routingNotifySuppressed = true; try { toggleMidiOut() } finally { routingNotifySuppressed = false } }
            if (audioEngine.internalMuted == internal) audioEngine.setInternalMuted(!internal)
        }
        deviceRouting.onE343Device = { ok ->
            if (ok != e343DeviceOk) { e343DeviceOk = ok; e343ApplyEffective(); DebugLog.add("E343 OUT profile ${if (ok) "ACTIVE (confirmed PSR-E343)" else "inactive (MIDI OUT device not confirmed as PSR-E343)"}"); e343OutRefresh() }
        }
        viewModelScope.launch {
            deviceRouting.ui.collect { u ->
                if (!routingStarted) return@collect
                val inText = if (u.inOpen) u.midiIn.endpoint?.label ?: "-" else u.midiIn.text
                val outText = if (u.settings.midiOut == com.yourapp.yamahaarranger.routing.RoutingSettings.OFF) "OFF" else if (u.outOpen) u.midiOut.endpoint?.label ?: "-" else u.midiOut.text
                _midiStatus.value = "IN $inText · OUT $outText · ${u.settings.mode.label}"
            }
        }
    }
    override fun onCleared() {
        audioEngine.onMixerControllers = null; audioEngine.onMixerMasterVolume = null
        midiInputManager.onOutputReady = null
        songPlayer.shutdown()   // MIDI SONG: ends only the Song's own notes
        if (recorder.isRecording) recorderStop("app closing")   // MIDI RECORDER: the take is closed and autosaved
        metronome.release(); midiInputManager.close(); audioEngine.stop(); super.onCleared()
    }

    fun onKeyboardNoteOn(midiNote: Int, velocity: Float) = arrangerBrain.onKeyboardNoteOn(midiNote, velocity)
    fun onKeyboardNoteOff(midiNote: Int) = arrangerBrain.onKeyboardNoteOff(midiNote)
    fun toggleAutoFill() = arrangerBrain.setAutoFill(!arrangerBrain.state.value.autoFill)
    fun setRightOctave(layer: Int, octave: Int) = arrangerBrain.setRightOctave(layer, octave)
    fun toggleAcmp() = arrangerBrain.toggleAcmp()
    fun setAcmpEnabled(enabled: Boolean) = arrangerBrain.setAcmpEnabled(enabled)
    fun toggleLeftVoice() = arrangerBrain.toggleLeftVoice()
    fun setLeftVoiceEnabled(enabled: Boolean) = arrangerBrain.setLeftVoiceEnabled(enabled)

    fun onSectionSelected(sectionLabel: String) {
        val section = SECTION_BUTTON_MAP[sectionLabel] ?: return
        if (section in MAIN_VARIATIONS) arrangerBrain.selectMainVariation(section) else arrangerBrain.selectSection(section)
    }
    fun onSyncStart() { }
    fun onStartStop() { if (!arrangerBrain.state.value.isPlaying) stopSongForStyle(); arrangerBrain.startStop() }

    // ---------------- MIDI SONG (V1A) ----------------
    // Own player thread, own BASSMIDI stream (internal) and raw MIDI OUT path; never the keyboard/Style channels.
    // Policy: PLAY SONG is refused while the Style runs; START STYLE stops a playing/paused Song cleanly (only the Song's notes).
    private val songPlayer = com.yourapp.yamahaarranger.song.SongPlayer().also { it.start() }
    private val songInternal = com.yourapp.yamahaarranger.song.InternalSongOutput({ audioEngine.songEvents(it) }, { audioEngine.songSysEx(it) })
    private val songExternal = com.yourapp.yamahaarranger.song.ExternalSongOutput { midiInputManager.sendSongBytes(it) }
    private val _songRouting = MutableStateFlow(com.yourapp.yamahaarranger.song.SongRouting.INTERNAL)
    val songRouting: StateFlow<com.yourapp.yamahaarranger.song.SongRouting> = _songRouting
    @Volatile private var songNote: String? = null
    init {
        songPlayer.setOutputs(com.yourapp.yamahaarranger.song.songOutputsFor(_songRouting.value, songInternal, songExternal))
        // SONG MIXER (V1A.2): user voices go to the Song stream only (Song channel pins), never the keyboard/Style mapping
        songPlayer.voiceBinder = com.yourapp.yamahaarranger.song.SongVoiceBinder { ch, v ->
            val r = audioEngine.songSetChannelVoice(ch, v?.fontId ?: 0L, v?.bank ?: 0, v?.program ?: 0)
            DebugLog.add("🎚 SONG CH${ch + 1} voice=${v?.label ?: "MIDI"} result=$r")
            when (r) { 1 -> com.yourapp.yamahaarranger.song.VoiceBind.VERIFIED; 0 -> com.yourapp.yamahaarranger.song.VoiceBind.BOUND
                2 -> com.yourapp.yamahaarranger.song.VoiceBind.CLEARED; else -> com.yourapp.yamahaarranger.song.VoiceBind.NOT_FOUND }
        }
        songPlayer.onStopped = {
            audioEngine.songSetActive(false); audioEngine.songReset()            // Song stream only
            midiInputManager.forgetAllSentMidiState()                           // the Style router resends its voices to the module next time
            DebugLog.add("🎵 SONG stopped: Song notes ended, Style/keyboard untouched")
        }
    }
    fun songStatus(): com.yourapp.yamahaarranger.song.SongStatus = songPlayer.status()
    fun songNotice(): String? = songNote ?: songPlayer.status().message
    fun openSong(uri: Uri) {
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { contentResolver.readBytes(uri) } ?: run { songNote = "Cannot read the file"; return@launch }
                val name = contentResolver.fileName(uri) ?: uri.path?.substringAfterLast('/') ?: "song.mid"
                val smf = withContext(Dispatchers.Default) { com.yourapp.yamahaarranger.song.Smf.parse(bytes) }
                val t = withContext(Dispatchers.Default) { com.yourapp.yamahaarranger.song.SongTimeline.from(smf) }
                val routed = applySongVoiceRoutes(smf)
                songPlayer.load(t, name)
                songNote = "Loaded $name: SMF Type ${t.format}, PPQ ${t.ppq}, ${t.channelEventCount} events, ${t.bars} bars" +
                    (if (t.sysExCount > 0) " (SysEx: ${t.sysExForwarded} XG/GS/GM setup to INTERNAL only, ${t.sysExCount - t.sysExForwarded} ignored)" else "") +
                    (routed?.let { " · YA voices $it" } ?: "")
                DebugLog.add("🎵 SONG $songNote")
            } catch (e: com.yourapp.yamahaarranger.song.SmfException) { songNote = "Not a playable MIDI file: ${e.message}"; DebugLog.add("🎵 SONG ${songNote}") }
            catch (e: Exception) { songNote = "Cannot open: ${e.javaClass.simpleName}"; DebugLog.add("🎵 SONG ${songNote}") }
        }
    }
    fun songPlayPause() {
        when (songPlayer.status().state) {
            com.yourapp.yamahaarranger.song.SongState.PLAYING -> { songPlayer.pause(); songNote = null }
            else -> {
                if (arrangerBrain.state.value.isPlaying) { songNote = "STYLE is playing: stop the Style first (SONG and STYLE do not play together in V1)"; return }
                audioEngine.songSetActive(true)
                songNote = songPlayer.play()
            }
        }
    }
    fun songStop() { songPlayer.stop(); songNote = null }
    fun songSeekFraction(f: Float) { val d = songPlayer.status().durationUs; songPlayer.seekUs((d * f.coerceIn(0f, 1f).toDouble()).toLong()) }
    fun songSeekBars(delta: Int) { val bb = songPlayer.status().barBeat ?: return; songPlayer.seekBar((bb.bar + delta).coerceAtLeast(1)) }
    fun songToggleMute(channel: Int) { songPlayer.setMute(channel, !songPlayer.status().muted[channel]) }
    fun songSetTempoPercent(p: Int) { songPlayer.setTempoPercent(p) }
    // SONG TEMPO / SONG TRANSPOSE: the Song player only (never the Style tempo or Master Transpose)
    fun songNudgeTempo(deltaBpm: Int) { songPlayer.nudgeTempoBpm(deltaBpm) }
    fun songResetTempo() { songPlayer.resetTempo() }
    fun songSetTranspose(semitones: Int) { songPlayer.setTranspose(semitones); songNote = "SONG TRANSPOSE ${if (semitones > 0) "+" else ""}$semitones (drum channels unchanged)" }
    fun songSetRouting(r: com.yourapp.yamahaarranger.song.SongRouting) {
        _songRouting.value = r
        songPlayer.setOutputs(com.yourapp.yamahaarranger.song.songOutputsFor(r, songInternal, songExternal))
    }
    // ---------------- SONG MIXER (V1A.2) ----------------
    /** Every preset of the SF2s loaded now (melodic and drum kits), for the Song Voice Selector. */
    fun songVoices(): List<com.yourapp.yamahaarranger.song.SongVoice> =
        audioEngine.loadedSoundFontPresets().filter { it.soundFontId > 0 }
            .map { com.yourapp.yamahaarranger.song.SongVoice(it.soundFontId, it.soundFontName, it.bank, it.program, it.name) }
    fun songSetVoice(channel: Int, voice: com.yourapp.yamahaarranger.song.SongVoice?) {
        val r = songPlayer.setVoice(channel, voice)
        songNote = "CH${channel + 1}: ${voice?.label ?: "MIDI voice"} — ${r.label}"
    }
    fun songSetVolume(channel: Int, value: Int?) { songPlayer.setVolume(channel, value) }
    fun songSetPan(channel: Int, value: Int?) { songPlayer.setPan(channel, value) }
    fun songSetSustain(channel: Int, mode: com.yourapp.yamahaarranger.song.SustainMode) {
        songPlayer.setSustainMode(channel, mode); songNote = "CH${channel + 1}: sustain ${mode.label}"
    }
    fun songToggleSolo(channel: Int) { songPlayer.setSolo(channel, !songPlayer.status().solo[channel]) }
    fun songResetChannel(channel: Int) { songPlayer.resetChannel(channel); songNote = "CH${channel + 1}: back to the MIDI file's settings" }
    /** Live readback of the internal Song synth (which SF2 preset each channel really plays). */
    fun songChannelReport(): String = audioEngine.songChannelReport()

    // ---------------- MIDI RECORDER V1B (KEYBOARD ONLY) ----------------
    // One tap at the engine (what RIGHT1/2/3 + LEFT really sound); MIDI OUT is never tapped, so nothing is recorded twice.
    private val recorder = com.yourapp.yamahaarranger.song.MidiRecorder()
    @Volatile private var recorderNote: String? = null
    private var recorderSnapshotJob: kotlinx.coroutines.Job? = null
    private val recorderTap = object : AudioEngineManager.NoteTap {
        override fun noteOn(channel: Int, note: Int, velocity01: Float) = recorder.noteOn(channel, note, velocity01)
        override fun noteOff(channel: Int, note: Int) = recorder.noteOff(channel, note)
        override fun partStopped(channel: Int) = recorder.channelStopped(channel)
        override fun allStopped() = recorder.allStopped()
        override fun sustain(on: Boolean) = recorder.sustain(on)
        override fun keyboardVoice(channel: Int, bank: Int, program: Int, name: String, sf2: String) =
            recorder.voice(channel, com.yourapp.yamahaarranger.song.RecVoice(bank, program, name, sf2, src = resolvedSource(channel)))
        override fun styleVoice(channel: Int, bank: Int, program: Int, name: String, sf2: String, bank14: Boolean) =
            recorder.voice(channel, com.yourapp.yamahaarranger.song.RecVoice(bank, program, name, sf2, bank14, resolvedSource(channel)))
        override fun controllers(channel: Int, pairs: IntArray) = recorder.controllers(channel, pairs)
    }
    /** V1C fix: the loaded SF2 preset the live engine really plays on [channel] (readback, right after its voice was resolved). */
    private fun resolvedSource(channel: Int): com.yourapp.yamahaarranger.song.SrcPreset? =
        audioEngine.channelResolvedSource(channel)?.let { a -> com.yourapp.yamahaarranger.song.SrcPreset(a[1], a[2].toIntOrNull() ?: return@let null, a[3].toIntOrNull() ?: return@let null) }
    /**
     * V1C fix: install the file's YAMAP routes on the Song stream, so a YA take's Bank/Program select the presets the live engine used.
     * Files without YAMAP (any other MIDI file) keep the Song stream's plain lookup. Returns "routed/total" or null.
     */
    private fun applySongVoiceRoutes(f: com.yourapp.yamahaarranger.song.SmfFile): String? {
        audioEngine.songSetVoiceRoute(-1, 0, 0, 0, 0L, 0, 0)
        val routes = com.yourapp.yamahaarranger.song.YaVoiceMap.parse(f)
        if (routes.isEmpty()) return null
        val presets = audioEngine.loadedSoundFontPresets()
        var ok = 0
        for (r in routes) {
            val p = presets.firstOrNull { it.soundFontName == r.src.sf2 && it.bank == r.src.bank && it.program == r.src.program }
            if (p != null && audioEngine.songSetVoiceRoute(r.channel, r.msb, r.lsb, r.program, p.soundFontId, p.bank, p.program)) ok++
            else DebugLog.add("🎵 SONG YAMAP not loaded: ch${r.channel + 1} ${r.msb}/${r.lsb}/${r.program} -> ${r.src}")
        }
        DebugLog.add("🎵 SONG YAMAP voice routes $ok/${routes.size}")
        return "$ok/${routes.size}"
    }
    @Volatile var recorderMode = com.yourapp.yamahaarranger.song.RecordMode.KEYBOARD; private set
    @Volatile var recorderFlavor = com.yourapp.yamahaarranger.song.ExportFlavor.NATIVE; private set
    fun recorderSetMode(m: com.yourapp.yamahaarranger.song.RecordMode) { if (!recorder.isRecording) recorderMode = m }
    fun recorderSetFlavor(f: com.yourapp.yamahaarranger.song.ExportFlavor) { recorderFlavor = f }
    init {
        viewModelScope.launch { arrangerBrain.state.collect { s -> if (recorder.isRecording) recorder.tempo(s.tempoBpm.toDouble()) } }
    }
    private fun recordingsDir(): java.io.File = java.io.File(contentResolver.getFilesDir(), "recordings").apply { mkdirs() }
    fun recorderToggle() { if (recorder.isRecording) recorderStop("STOP") else recorderStart() }
    private fun recorderStart() {
        val full = recorderMode == com.yourapp.yamahaarranger.song.RecordMode.FULL
        val voices = (0..3).mapNotNull { ch ->
            audioEngine.keyboardVoiceIdentity(ch)?.let { a -> ch to com.yourapp.yamahaarranger.song.RecVoice(a[0] as Int, a[1] as Int, a[2] as String, a[3] as String, src = resolvedSource(ch)) }
        }.toMap() + (if (full) (4..15).mapNotNull { ch ->
            audioEngine.styleVoiceIdentity(ch)?.let { a -> ch to com.yourapp.yamahaarranger.song.RecVoice(a[0] as Int, a[1] as Int, a[2] as String, a[3] as String, a[4] as Boolean, resolvedSource(ch)) }
        }.toMap() else emptyMap())
        val controllers = if (full) (4..15).mapNotNull { ch -> audioEngine.channelControllerSnapshot(ch)?.let { ch to it } }.toMap() else emptyMap()
        val title = "YA take " + java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss", java.util.Locale.US).format(java.util.Date())
        recorder.start(arrangerBrain.state.value.tempoBpm.toDouble(), voices, _sustainEnabled.value, title,
            if (full) (0..15).toSet() else (0..3).toSet(), recorderMode, controllers)
        audioEngine.noteTap = recorderTap
        recorderNote = if (full) "RECORDING (FULL ARRANGER): keyboard + every Style part as they sound, one timeline. Use START / sections / chords as usual."
                       else "RECORDING (KEYBOARD ONLY): RIGHT1/2/3 + LEFT as they sound"
        DebugLog.add("⏺ RECORDER start tempo=${arrangerBrain.state.value.tempoBpm} voices=${voices.keys}")
        recorderSnapshotJob = viewModelScope.launch(Dispatchers.IO) {
            while (recorder.isRecording) {                                     // a valid file on disk even if the app is killed
                kotlinx.coroutines.delay(10_000)
                recorder.snapshot()?.let { java.io.File(recordingsDir(), "recording_in_progress.mid").writeBytes(it.bytes) }
            }
        }
    }
    private fun recorderStop(reason: String) {
        audioEngine.noteTap = null
        recorderSnapshotJob?.cancel(); recorderSnapshotJob = null
        val take = recorder.stop() ?: return
        try {
            java.io.File(recordingsDir(), "last_take.mid").writeBytes(take.bytes)
            if (take.mode == com.yourapp.yamahaarranger.song.RecordMode.FULL) java.io.File(recordingsDir(), "last_take_GM.mid").writeBytes(take.gmBytes)
            java.io.File(recordingsDir(), "recording_in_progress.mid").delete()
        } catch (e: Exception) { DebugLog.add("⏺ RECORDER autosave failed: ${e.javaClass.simpleName}") }
        recorderNote = "Recorded ${take.info} (autosaved). SAVE MIDI to export, or LOAD TAKE to play it back."
        DebugLog.add("⏺ RECORDER stop ($reason) ${take.info}")
    }
    fun recorderStatus(): com.yourapp.yamahaarranger.song.RecorderStatus = recorder.status()
    fun recorderNotice(): String? = recorderNote
    fun recorderSuggestedName(): String = (recorder.lastTake()?.title ?: "YA take").replace(' ', '_') +
        (if (recorder.lastTake()?.mode == com.yourapp.yamahaarranger.song.RecordMode.FULL && recorderFlavor == com.yourapp.yamahaarranger.song.ExportFlavor.GM) "_GM" else "") + ".mid"
    fun recorderSave(uri: Uri) {
        val take = recorder.lastTake() ?: run { recorderNote = "Nothing recorded yet"; return }
        viewModelScope.launch {
            val bytes = take.bytesFor(recorderFlavor)
            val ok = withContext(Dispatchers.IO) { contentResolver.writeBytes(uri, bytes) }
            recorderNote = if (ok) "Saved ${contentResolver.fileName(uri) ?: "MIDI file"} (${bytes.size} bytes, SMF Type 1" +
                (if (take.mode == com.yourapp.yamahaarranger.song.RecordMode.FULL) ", ${recorderFlavor.label}" else "") + ")" else "SAVE failed"
            DebugLog.add("⏺ RECORDER save ok=$ok ${take.info}")
        }
    }
    /** Re-read the take with the SONG parser and load it into the player (record → play back). */
    fun recorderLoadIntoPlayer() {
        val take = recorder.lastTake() ?: run { recorderNote = "Nothing recorded yet"; return }
        if (recorder.isRecording) { recorderNote = "Stop the recording first"; return }
        try {
            val smf = com.yourapp.yamahaarranger.song.Smf.parse(take.bytesFor(recorderFlavor))
            val t = com.yourapp.yamahaarranger.song.SongTimeline.from(smf)
            val routed = applySongVoiceRoutes(smf)
            songPlayer.load(t, take.title + (if (take.mode == com.yourapp.yamahaarranger.song.RecordMode.FULL && recorderFlavor == com.yourapp.yamahaarranger.song.ExportFlavor.GM) " (GM)" else "") + ".mid")
            recorderNote = "Take loaded into the player: ${t.channelEventCount} events, ${t.bars} bars" + (routed?.let { ", live voices routed $it" } ?: "")
        } catch (e: Exception) { recorderNote = "Take could not be re-read: ${e.message}" }
    }

    private fun stopSongForStyle() {
        val st = songPlayer.status().state
        if (st == com.yourapp.yamahaarranger.song.SongState.PLAYING || st == com.yourapp.yamahaarranger.song.SongState.PAUSED) {
            songPlayer.stop(); songNote = "SONG stopped because the Style started"; DebugLog.add("🎵 $songNote")
        }
    }
    fun onTapTempo() { }
    fun onTempoDown() { arrangerBrain.setTempo((arrangerBrain.state.value.tempoBpm - 5).coerceIn(20, 280)) }
    fun onTempoUp() { arrangerBrain.setTempo((arrangerBrain.state.value.tempoBpm + 5).coerceIn(20, 280)) }
    fun onTransposeDown() {
        val value = (_transpose.value - 1).coerceIn(-12, 12)
        _transpose.value = value
        arrangerBrain.setKeyboardTranspose(value)
    }
    fun onTransposeUp() {
        val value = (_transpose.value + 1).coerceIn(-12, 12)
        _transpose.value = value
        arrangerBrain.setKeyboardTranspose(value)
    }
    /**
     * DATA CONTROL rotary knob: [steps] detents on [param]. The current value is read from the real state (ArrangerBrain tempo,
     * requested transpose, release knob), clamped like the existing +/- paths, and sent through the same calls, only when it changes.
     */
    fun dataKnobSteps(param: String, steps: Int) {
        when (param) {
            "TEMPO" -> DataParamSpec.TEMPO.target(arrangerBrain.state.value.tempoBpm, steps)?.let { arrangerBrain.setTempo(it) }
            "TRANSPOSE" -> DataParamSpec.TRANSPOSE.target(_transpose.value, steps)?.let { _transpose.value = it; arrangerBrain.setKeyboardTranspose(it) }
            "RELEASE" -> DataParamSpec.RELEASE.target(_releaseControl.value.knobValue, steps)?.let { v -> _releaseControl.update { it.copy(knobValue = v) } }
        }
    }
    fun onReleaseDown() { _releaseControl.update { it.step(-1) } }
    fun onReleaseUp() { _releaseControl.update { it.step(1) } }
    fun toggleRelease() { _releaseControl.update { it.toggle() } }
    fun toggleSustain() {
        val enabled = !_sustainEnabled.value
        _sustainEnabled.value = enabled
        arrangerBrain.setKeyboardSustain(enabled)
    }
    fun onStyleVolumeChange(value: Int) {
        val v = value.coerceIn(0, 127); _styleVolume.value = v
        audioEngine.setAuxiliaryStyleBusTrim(v)
        arrangerBrain.setStyleBusTrim(v)
    }
    fun onLeftVolumeChange(value: Int) { keyboardVolume(3).value = value.coerceIn(0, 127); sendKeyboardGain(3) }
    fun onRight1VolumeChange(value: Int) { keyboardVolume(0).value = value.coerceIn(0, 127); sendKeyboardGain(0) }
    fun onRight2VolumeChange(value: Int) { keyboardVolume(1).value = value.coerceIn(0, 127); sendKeyboardGain(1) }
    fun onRight3VolumeChange(value: Int) { keyboardVolume(2).value = value.coerceIn(0, 127); sendKeyboardGain(2) }

    /** Assign RIGHT1/2/3 or LEFT by an exact loaded SF2 identity. */
    fun setKeyboardVoice(part: KeyboardPart, preset: AudioEngineManager.SfPreset, onResult: (Boolean) -> Unit = {}) {
        val layer = part.channel
        val requestId = voiceRequestIds.incrementAndGet(layer)
        DebugLog.add("VOICE UI part=${part.label} channel=$layer request=$requestId fontId=${preset.soundFontId} bank=${preset.bank} pc=${preset.program}")
        viewModelScope.launch(Dispatchers.Default) {
            val ok = audioEngine.selectKeyboardPreset(layer, preset) { voiceRequestIds.get(layer) == requestId }
            if (voiceRequestIds.get(layer) != requestId) return@launch
            if (ok) {
                _rightVoices.update { slots -> slots.map { slot ->
                    if (slot.layer == layer) slot.copy(program = preset.program, bank = preset.bank,
                        name = preset.name, soundFontId = preset.soundFontId,
                        soundFontName = preset.soundFontName, available = true) else slot
                } }
                // An external MIDI device cannot receive an SF2 identity. Only
                // mirror standard MIDI-sized values; never clamp a native preset.
                mirrorKeyboardVoiceToExternal(layer, preset.bank, preset.program, preset.name)
            } else {
                DebugLog.add("❌ VOICE selection unavailable/failed: ${preset.soundFontName} ${preset.bank}:${preset.program}")
            }
            withContext(Dispatchers.Main) { if (voiceRequestIds.get(layer) == requestId) onResult(ok) }
        }
    }


    fun toggleRightVoice(layer: Int) {
        if (layer == 3) { arrangerBrain.toggleLeftVoice(); return }
        if (layer !in 0..2) return
        _rightVoices.update { slots -> slots.map { slot ->
            if (slot.layer == layer) slot.copy(enabled = !slot.enabled) else slot
        } }
        val slot = _rightVoices.value.first { it.layer == layer }
        arrangerBrain.setRightVoiceEnabled(layer, slot.enabled)
        DebugLog.add("🎹 " + slot.label + ": " + if (slot.enabled) "ON" else "OFF")
    }

    fun onMasterVolumeChange(value: Int) { _masterVolume.value = value.coerceIn(0, 127); audioEngine.setMasterVolume(_masterVolume.value) }

    // Temporary registration-as-chord pads for style development/testing.
    fun onBankChange(bank: Int) { _activeBank.value = bank.coerceIn(1, 8) }
    fun onRegSlotTap(slot: Int) {
        // Chord-test pads must stay inside the ACMP range (<= split note 54).
        // Use one octave lower than the original pads so every test note is
        // interpreted as a chord note instead of leaking its top note to RIGHT 1.
        val chords = listOf(
            "C" to intArrayOf(36, 40, 43), "Dm" to intArrayOf(38, 41, 45),
            "Em" to intArrayOf(40, 43, 47), "F" to intArrayOf(41, 45, 48),
            "G" to intArrayOf(43, 47, 50), "Am" to intArrayOf(45, 48, 52),
            "Bdim" to intArrayOf(47, 50, 53), "C7" to intArrayOf(36, 40, 43, 46)
        )
        val index = slot.coerceIn(0, 7)
        activeChordNotes.forEach(arrangerBrain::onKeyboardNoteOff)
        activeChordNotes = chords[index].second.toList()
        activeChordNotes.forEach { arrangerBrain.onKeyboardNoteOn(it, 0.82f) }
        _activeRegSlot.value = index
        DebugLog.add("🎹 CHORD PAD ${index + 1}: ${chords[index].first} (${activeChordNotes.joinToString()})")
    }
    fun onRegSlotSave(slot: Int) { Timber.i("Save reg bank=${_activeBank.value} slot=$slot") }

    /** Build the mixer from channels/instruments actually present in the loaded style. */
    private fun voiceSlotsFromStyle(style: com.yourapp.yamahaarranger.style.ParsedStyle): List<VoiceSlot> {
        data class Candidate(val name: String, val program: Int, val bank: Int, val pan: Int, val reverb: Int, val chorus: Int)
        val candidates = linkedMapOf<Int, Candidate>()

        style.sections.values.forEach { section ->
            section.parts.forEach { part ->
                StyleMixerChannels.destinations(part).forEach { channel ->
                    val policy = part.casmPolicies.firstOrNull { it.destinationChannel == channel } ?: part.casm
                    val rawName = policy?.voiceName?.trim().orEmpty()
                    val styleName = rawName.ifBlank {
                        style.voiceMap[channel]?.trim().orEmpty()
                    }.ifBlank {
                        GM_VOICES.firstOrNull { it.second == part.program }?.first ?: "Ch$channel"
                    }
                    val drum = channel == 8 || channel == 9 || rawName.lowercase().let {
                        it.contains("drum") || it.contains("kit") || it.contains("perc") || it.startsWith("dr")
                    }
                    val program = if (part.program in 0..127) part.program else
                        GM_VOICES.firstOrNull { it.first.equals(styleName, ignoreCase = true) }?.second ?: 0
                    val bank = if (drum) 128 else (part.bankMsb.coerceIn(0, 127) * 128 + part.bankLsb.coerceIn(0, 127))

                    // Keep the first explicit instrument for a destination. CASM can
                    // legitimately have multiple source channels feeding one destination.
                    if (channel !in candidates) candidates[channel] = Candidate(styleName, program, bank, part.pan.takeIf { it in 0..127 } ?: 64,
                        part.reverbSend.takeIf { it in 0..127 } ?: 40, part.chorusSend.takeIf { it in 0..127 } ?: 0)
                }
            }
        }

        return candidates.toSortedMap().map { (channel, candidate) ->
            val role = when (channel) {
                8 -> "Rhythm1"
                9 -> "Rhythm2"
                10 -> "Bass"
                11 -> "Chord1"
                12 -> "Chord2"
                13 -> "Pad"
                14 -> "Phrase1"
                15 -> "Phrase2"
                else -> "Style"
            }
            VoiceSlot(
                channel = channel,
                label = "Ch$channel ($role)",
                program = candidate.program,
                bank = candidate.bank,
                sf2Name = candidate.name, stylePan = candidate.pan,
                styleReverb = candidate.reverb, styleChorus = candidate.chorus
            )
        }
    }

    fun setChannelVoice(channel: Int, program: Int, bank: Int) {
        val updated = _voiceAssignments.value.map { slot ->
            if (slot.channel == channel) {
                audioEngine.setChannelProgram(channel, program, bank,
                    _sf2Presets.value.firstOrNull { it.bank == bank && it.program == program }?.name)
                midiInputManager.sendProgramChange(channel, program, bank)
                DebugLog.add("🎼 Ch$channel → prog$program (bank$bank)")
                slot.copy(program = program, bank = bank, sf2Name = _sf2Presets.value.firstOrNull { it.bank == bank && it.program == program }?.name)
            } else slot
        }
        _voiceAssignments.value = updated
    }
    fun setStyleChannelVolume(channel: Int, volume: Int) {
        val v = volume.coerceIn(0, 127)
        val slot = _voiceAssignments.value.firstOrNull { it.channel == channel } ?: return
        _voiceAssignments.value = _voiceAssignments.value.map { if (it.channel == channel) it.copy(styleVolume = v) else it }
        arrangerBrain.setStyleChannelVolume(channel, v)
    }

    fun setStyleChannelMixer(channel: Int, volume: Int, pan: Int, expression: Int, reverb: Int, chorus: Int) {
        val previous = _voiceAssignments.value.firstOrNull { it.channel == channel } ?: return
        val v = volume.coerceIn(0, 127)
        val p = pan.coerceIn(0, 127)
        val e = expression.coerceIn(0, 127)
        val r = reverb.coerceIn(0, 127)
        val c = chorus.coerceIn(0, 127)
        _voiceAssignments.value = _voiceAssignments.value.map { slot ->
            if (slot.channel == channel) slot.copy(styleVolume = v, stylePan = p, styleExpression = e, styleReverb = r, styleChorus = c) else slot
        }
        arrangerBrain.setStyleChannelMixer(channel, v, p.takeIf { it != previous.stylePan }, e,
            r.takeIf { it != previous.styleReverb }, c.takeIf { it != previous.styleChorus })
    }

    fun toggleStyleChannelMute(channel: Int) {
        val slot = _voiceAssignments.value.firstOrNull { it.channel == channel } ?: return
        val muted = !slot.styleMuted
        _voiceAssignments.value = _voiceAssignments.value.map { if (it.channel == channel) it.copy(styleMuted = muted) else it }
        syncMixerMidiMute()
        arrangerBrain.setStyleChannelMute(channel, _mixerConsole.value.muted(channel, muted))
        DebugLog.add(if (muted) "🔇 STYLE CH$channel muted" else "🔊 STYLE CH$channel unmuted")
    }

    // ---- Style / Voice browser memory (last folder + item per context; survives restart) ----
    private val browserStore by lazy { com.yourapp.yamahaarranger.browser.BrowserMemoryStore(contentResolver.browserMemoryPath()) }
    private val _browserMemory = MutableStateFlow<com.yourapp.yamahaarranger.browser.BrowserMemory?>(null)
    /** Null until the file has been read, so a restore never races the load. */
    val browserMemory: StateFlow<com.yourapp.yamahaarranger.browser.BrowserMemory?> = _browserMemory
    private val _sf2Attachments = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    /** Per SF2 file in the managed folder beyond Colombo/Tyros: attached manual-only, or not attached and why. */
    val sf2Attachments: StateFlow<List<Pair<String, String>>> = _sf2Attachments
    private val browserWriteLock = kotlinx.coroutines.sync.Mutex()
    init { viewModelScope.launch(Dispatchers.IO) { _browserMemory.value = browserStore.read() } }
    private fun updateBrowserMemory(change: (com.yourapp.yamahaarranger.browser.BrowserMemory) -> com.yourapp.yamahaarranger.browser.BrowserMemory) {
        val next = change(_browserMemory.value ?: com.yourapp.yamahaarranger.browser.BrowserMemory())
        _browserMemory.value = next
        viewModelScope.launch(Dispatchers.IO) { browserWriteLock.withLock { try { browserStore.write(next) } catch (e: Exception) { DebugLog.add("Browser memory not saved: ${e.javaClass.simpleName}") } } }
    }
    fun rememberStylePosition(p: com.yourapp.yamahaarranger.browser.SavedPosition?) = updateBrowserMemory { it.withStyle(p) }
    /** [context] is RIGHT1, RIGHT2, RIGHT3, LEFT or STYLE_EDITOR; contexts never share a position. */
    fun rememberVoicePosition(context: String, p: com.yourapp.yamahaarranger.browser.SavedPosition?) = updateBrowserMemory { it.withVoice(context, p) }

    // ---- CPV per-style manual voice overrides ----
    private val overrideStore by lazy { com.yourapp.yamahaarranger.style.StyleOverrideStore(contentResolver.styleOverrideDirectory()) }
    private var currentStyleSha: String? = null
    private var currentStyleFileName: String = ""
    private var currentOverrides: com.yourapp.yamahaarranger.style.StyleOverrideRecord? = null
    private var overridesWritable = true

    // Style Voice Editor state: working profile (currentOverrides) vs what is on disk (savedOverrides).
    private var savedOverrides: com.yourapp.yamahaarranger.style.StyleOverrideRecord? = null
    private val overrideStates = HashMap<String, String>()
    private fun stateKey(external: Boolean, scope: com.yourapp.yamahaarranger.style.OverrideScope, section: String?, channel: Int) =
        "${if (external) "X" else "S"}|$scope|${section ?: "*"}|$channel"
    data class StyleEditorUiState(val dirty: Boolean = false, val writable: Boolean = true, val savedAt: Long = 0L,
        val revision: Long = 0L, val message: String = "", val auditioning: Boolean = false)
    private val _styleEditorUi = MutableStateFlow(StyleEditorUiState())
    val styleEditorUi: StateFlow<StyleEditorUiState> = _styleEditorUi
    private fun editorSnapshot(message: String = _styleEditorUi.value.message): StyleEditorUiState {
        val empty = com.yourapp.yamahaarranger.style.StyleOverrideRecord(currentStyleSha ?: "0".repeat(64), currentStyleFileName, emptyList())
        val w = currentOverrides ?: empty; val sv = savedOverrides ?: empty
        val dirty = w.overrides != sv.overrides || w.externalOverrides != sv.externalOverrides || w.octaveShifts != sv.octaveShifts || w.drumMaps != sv.drumMaps || w.midiOutOctaves != sv.midiOutOctaves
        return StyleEditorUiState(dirty, overridesWritable, sv.savedAt, w.revision, message, _styleEditorUi.value.auditioning)
    }
    /** Lock-free: the Style load calls this while holding the engine operation lock (see StyleOverrideRestorer). */
    private fun loadedPdtaByFile(): Map<String, String> = audioEngine.soundFontPdtaByFile()

    private fun refreshAssignmentsFromRecord() {
        val record = currentOverrides
        _voiceAssignments.value = _voiceAssignments.value.map { slot ->
            val entry = record?.overrides?.firstOrNull { it.channel == slot.channel && it.scope == com.yourapp.yamahaarranger.style.OverrideScope.ALL }
            slot.copy(overridePin = entry?.pin,
                overrideStatus = entry?.let { overrideStates[stateKey(false, it.scope, it.section, it.channel)] ?: "UNVERIFIED" })
        }
        _styleEditorUi.value = editorSnapshot()
    }

    /** Apply the saved overrides that match the loaded presets; others stay visible as STALE with their reason. */
    private fun restoreStyleOverrides() {
        val record = currentOverrides
        overrideStates.clear()
        midiInputManager.clearStyleOctaveCorrections() // a Style without a stored correction always starts at 0
        if (record != null) {
            val results = com.yourapp.yamahaarranger.style.StyleOverrideRestorer.restore(record,
                pdtaByFile = { loadedPdtaByFile() },
                loadedPresetName = { pin -> audioEngine.findLoadedPreset(pin)?.name },
                setSf2Pin = { channel, section, pin -> if (section == null) arrangerBrain.setStyleVoicePin(channel, pin) else arrangerBrain.setStyleSectionVoicePin(section, channel, pin) },
                setExternal = { channel, section, voice -> arrangerBrain.setStyleExternalVoice(section, channel, voice) },
                log = { DebugLog.add(it) },
                setOctave = { channel, section, octaves -> arrangerBrain.setStyleOctaveShift(section, channel, octaves) },
                setDrumMap = { channel, section, output, notes -> arrangerBrain.setStyleDrumMap(section, channel, output.ordinal, notes) },
                setMidiOutOctave = { channel, octaves -> midiInputManager.setStyleOctaveCorrection(channel, octaves) })
            results.forEach { overrideStates[when (it.kind) {
                "OCTAVE" -> extraKey(false, it.channel, it.scope, it.section, null)
                "DRUM_MAP" -> extraKey(true, it.channel, it.scope, it.section, it.output)
                else -> stateKey(it.external, it.scope, it.section, it.channel) }] = it.state }
        }
        refreshAssignmentsFromRecord()
    }

    /** After an SF2 (re)load the native font ids change: re-check and re-install pins. */
    private fun reapplyStyleVoicePins() {
        arrangerBrain.invalidateAppliedVoices()
        if (currentOverrides != null) restoreStyleOverrides()
    }

    /** Pick a Colombo/Tyros preset for a style channel; saved for this style immediately. */
    fun pickStyleChannelVoice(channel: Int, preset: AudioEngineManager.SfPreset, onResult: (Boolean) -> Unit = {}) {
        val sha = currentStyleSha ?: return onResult(false)
        val pin = com.yourapp.yamahaarranger.style.StyleVoicePin(preset.soundFontName, preset.bank, preset.program, preset.name, preset.isDrum)
        viewModelScope.launch {
            val ok = withContext(Dispatchers.Default) { arrangerBrain.setStyleVoicePin(channel, pin) }
            overrideStates[stateKey(false, com.yourapp.yamahaarranger.style.OverrideScope.ALL, null, channel)] = if (ok) "ACTIVE" else "UNVERIFIED"
            _voiceAssignments.value = _voiceAssignments.value.map {
                if (it.channel == channel) it.copy(overridePin = pin, overrideStatus = if (ok) "ACTIVE" else "UNVERIFIED") else it
            }
            persistOverride(sha, channel, pin)
            onResult(ok)
        }
    }

    /** Load the cached native preset snapshot for the Mixer picker. */
    fun refreshLoadedPresets() {
        viewModelScope.launch(Dispatchers.Default) { _sf2Presets.value = audioEngine.loadedSoundFontPresets() }
    }

    /** Remove the manual voice; the style's own request plays again. */
    fun resetStyleChannelVoice(channel: Int) {
        val sha = currentStyleSha ?: return
        viewModelScope.launch {
            withContext(Dispatchers.Default) { arrangerBrain.setStyleVoicePin(channel, null) }
            overrideStates.remove(stateKey(false, com.yourapp.yamahaarranger.style.OverrideScope.ALL, null, channel))
            _voiceAssignments.value = _voiceAssignments.value.map {
                if (it.channel == channel) it.copy(overridePin = null, overrideStatus = null) else it
            }
            persistOverride(sha, channel, null)
        }
    }

    private suspend fun persistOverride(sha: String, channel: Int, pin: com.yourapp.yamahaarranger.style.StyleVoicePin?) {
        if (!overridesWritable) { DebugLog.add("CPV overrides not saved: stored file is newer or damaged (kept read-only)"); return }
        val empty = com.yourapp.yamahaarranger.style.StyleOverrideRecord(sha, currentStyleFileName, emptyList())
        val pdta = pin?.let { withContext(Dispatchers.Default) { loadedPdtaByFile()[it.soundFontName] } }.orEmpty()
        fun change(r: com.yourapp.yamahaarranger.style.StyleOverrideRecord) =
            if (pin == null) r.withAllSectionPin(channel, null)
            else r.withSf2(com.yourapp.yamahaarranger.style.StyleVoiceOverride(channel, com.yourapp.yamahaarranger.style.OverrideScope.ALL, null, pin, pdta))
        // The Mixer saves at once, but only its own change: unsaved Style Voice Editor edits stay unsaved.
        currentOverrides = change(currentOverrides ?: savedOverrides ?: empty)
        val next = change(savedOverrides ?: empty).copy(styleFileName = currentStyleFileName, savedAt = System.currentTimeMillis())
        savedOverrides = next
        try {
            withContext(Dispatchers.IO) {
                if (next.isEmpty) overrideStore.delete(sha) else overrideStore.write(next)
            }
            DebugLog.add("CPV overrides saved style=$currentStyleFileName entries=${next.overrides.size}")
        } catch (error: Exception) {
            DebugLog.add("❌ CPV overrides save failed: ${error.javaClass.simpleName}")
        }
        _styleEditorUi.value = editorSnapshot()
    }

    fun setStyleChannelVoice(channel: Int, program: Int, bank: Int) {
        val slot = _voiceAssignments.value.firstOrNull { it.channel == channel } ?: return
        _voiceAssignments.value = _voiceAssignments.value.map { if (it.channel == channel) it.copy(program = program, bank = bank, sf2Name = _sf2Presets.value.firstOrNull { p -> p.bank == bank && p.program == program }?.name) else it }
        arrangerBrain.setStyleChannelProgram(channel, program, bank)
        DebugLog.add("🎼 STYLE CH$channel → prog$program bank$bank")
    }

    fun toggleChannelLock(channel: Int) {
        val updated = _voiceAssignments.value.map { slot ->
            if (slot.channel == channel) {
                val newLock = !slot.locked
                DebugLog.add(if (newLock) "🔒 Ch$channel locked" else "🔓 Ch$channel unlocked")
                slot.copy(locked = newLock)
            } else slot
        }
        _voiceAssignments.value = updated
        arrangerBrain.updateLockedChannels(updated.filter { it.locked }.map { it.channel }.toSet())
    }
    fun logKeyboardVoiceSnapshot() {
        viewModelScope.launch(Dispatchers.Default) {
            DebugLog.add("KEYBOARD UI release=${_releaseControl.value.effectiveValue} knob=${_releaseControl.value.knobValue} releaseEnabled=${_releaseControl.value.enabled} sustain=${_sustainEnabled.value} " +
                _rightVoices.value.joinToString { "${it.label}:enabled=${it.enabled},fontId=${it.soundFontId},bank=${it.bank},pc=${it.program}" })
            audioEngine.keyboardVoiceSnapshot().lineSequence().filter { it.isNotBlank() }.forEach(DebugLog::add)
        }
    }

    /** On-screen keyboard: plays RIGHT 1/2/3 through ArrangerBrain's virtual path (engine only, never MIDI OUT). */
    val virtualKeyboard = com.yourapp.yamahaarranger.audio.VirtualKeyboardController(object : com.yourapp.yamahaarranger.audio.VirtualKeyboardSink {
        private val base = arrangerBrain.virtualKeyboardSink
        // V1C: lower-area keys follow the USB split / ACMP / LEFT policy (chord + LEFT); upper area = the unchanged on-screen RIGHT path
        private val router = com.yourapp.yamahaarranger.audio.VirtualKeyRouter(
            split = { arrangerBrain.splitNoteValue() }, acmp = { arrangerBrain.state.value.acmpEnabled }, left = { arrangerBrain.state.value.leftVoiceEnabled },
            lowerOn = { p, v -> arrangerBrain.onKeyboardNoteOn(p, v) }, lowerOff = { p -> arrangerBrain.onKeyboardNoteOff(p) }, right = base)
        override fun noteOn(pitch: Int, velocity127: Int) {
            val picked = splitByKey.onPress(com.yourapp.yamahaarranger.audio.KeySource.TOUCH, pitch)
            if (picked != null) applySplit(picked) else router.noteOn(pitch, velocity127)
        }
        override fun noteOff(pitch: Int) { if (!splitByKey.onRelease(com.yourapp.yamahaarranger.audio.KeySource.TOUCH, pitch)) router.noteOff(pitch) }
        override fun setSustain(enabled: Boolean) = base.setSustain(enabled)
        override fun releaseAll() = router.releaseAll()
    })
    private val _virtualKeyboardEpoch = MutableStateFlow(0)
    /** Bumps whenever the keyboard was force-closed (pause/focus loss) so the panel resyncs its controls. */
    val virtualKeyboardEpoch: StateFlow<Int> = _virtualKeyboardEpoch
    fun closeVirtualKeyboard() { virtualKeyboard.closePanel(); _virtualKeyboardEpoch.update { it + 1 } }

    // ---- RIGHT latency A/B (docs/latency/RIGHT_LATENCY_AB.md). Nothing here is persisted: every launch starts at A. ----
    private val _bufferMode = MutableStateFlow(0)
    val bufferMode: StateFlow<Int> = _bufferMode
    private var bufferTickJob: kotlinx.coroutines.Job? = null

    fun setBufferMode(mode: Int) {
        val clamped = mode.coerceIn(0, 3)
        _bufferMode.value = clamped
        bufferTickJob?.cancel(); bufferTickJob = null
        viewModelScope.launch(Dispatchers.Default) {
            val frames = audioEngine.setBufferMode(clamped)
            DebugLog.add("LATENCY BUFFER mode=$clamped bufferNow=$frames")
        }
        if (clamped == 3) bufferTickJob = viewModelScope.launch(Dispatchers.Default) {
            while (_bufferMode.value == 3) { audioEngine.bufferTick(); delay(250) }
        }
    }

    /** A/B: B skips the keyboard NOTE log lines (measured ~0.6 ms each on the MIDI thread). Not persisted. */
    fun setLeanNoteLog(on: Boolean) {
        com.yourapp.yamahaarranger.audio.NoteLogTuning.lean = on
        com.yourapp.yamahaarranger.audio.NoteLogTuning.resetCounter()
    }
    // ---- METRONOME (click generator after BASSMIDI; Follow mode reads the Style clock; no MIDI, no Style/ACMP/ownership impact) ----
    private val styleClock = com.yourapp.yamahaarranger.audio.ArrangerBrainClock(arrangerBrain)
    private val metronome = com.yourapp.yamahaarranger.audio.MetronomeController(
        sink = com.yourapp.yamahaarranger.audio.AudioEngineMetronomeSink(audioEngine),
        clock = { styleClock },
        threadSetup = { try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) } catch (_: Throwable) {} })
    val metronomeState: StateFlow<com.yourapp.yamahaarranger.audio.MetronomeUiState> = metronome.state
    init {
        viewModelScope.launch(Dispatchers.Default) {
            arrangerBrain.state.map { it.tempoBpm }.distinctUntilChanged().collect { metronome.setTempo(it) }
        }
    }
    fun metronomeSetEnabled(on: Boolean) = metronome.setEnabled(on)
    fun metronomeSetMode(mode: com.yourapp.yamahaarranger.audio.MetronomeMode) = metronome.setMode(mode)
    fun metronomeSetRunning(running: Boolean) = metronome.setStandaloneRunning(running)
    fun metronomeSetMeter(meter: com.yourapp.yamahaarranger.audio.MetronomeMeter) = metronome.setMeter(meter)
    fun metronomeSetVolume(permille: Int) = metronome.setVolumePermille(permille)
    fun metronomeRefresh() = metronome.refreshStyleFacts()
    /** Packed beat counter (beatSeq shl 2 or accent level) for the visual indicator; one atomic read. */
    fun metronomeBeat(): Long = audioEngine.metronomeBeat()

    fun leanNoteLog(): Boolean = com.yourapp.yamahaarranger.audio.NoteLogTuning.lean

    /** Path A (live render) vs path B (isolated decode) for the next RIGHT note; style must be stopped. */
    suspend fun armLiveOnset(): String = withContext(Dispatchers.Default) {
        if (audioEngine.armLiveOnset { !arrangerBrain.state.value.isPlaying }) "armed" else "refused: stop the style first"
    }
    suspend fun liveOnsetStatusText(): String = withContext(Dispatchers.Default) { audioEngine.liveOnsetStatus() }
    suspend fun liveOnsetReportText(): String = withContext(Dispatchers.Default) { audioEngine.liveOnsetReport() }

    suspend fun bufferStatusText(): String = withContext(Dispatchers.Default) { audioEngine.bufferStatus() }
    suspend fun latencyReportText(): String = withContext(Dispatchers.Default) { audioEngine.bufferStatus() + audioEngine.latencyReport() }

    /** Offline onset of the first enabled RIGHT part at C4 (MIDI 60). Needs the style stopped. */
    suspend fun runOnsetTest(): String = withContext(Dispatchers.Default) {
        val layer = _rightVoices.value.firstOrNull { it.layer in 0..2 && it.enabled }?.layer
            ?: return@withContext "ONSET unavailable: no RIGHT part is ON"
        audioEngine.rightOnsetReport(layer, 60) { !arrangerBrain.state.value.isPlaying }
    }

    /** App-side (NOT backend-read) values for one RIGHT layer; the panel labels them as APP STATE. */
    data class RightDiagApp(
        val label: String, val enabled: Boolean, val voiceName: String, val soundFontName: String,
        val bank: Int, val program: Int, val volumeKnob: Int, val expressionSent: Int, val reverb: Int, val chorus: Int
    )
    data class RightDiagSnapshot(
        val backend: List<com.yourapp.yamahaarranger.audio.RightVoiceDiagRow>,
        val app: List<RightDiagApp>
    )

    /** Read-only. Backend readback plus app state; never changes voice, SF2 or controllers. */
    suspend fun rightVoiceDiagSnapshot(): RightDiagSnapshot = withContext(Dispatchers.Default) {
        val backend = com.yourapp.yamahaarranger.audio.RightVoiceDiagParser.parse(audioEngine.rightVoiceDiagnostic())
        val details = _keyboardMixerDetails.value
        val app = _rightVoices.value.filter { it.layer in 0..2 }.map { slot ->
            RightDiagApp(slot.label, slot.enabled, slot.displayName(), slot.soundFontName, slot.bank, slot.program,
                keyboardVolume(slot.layer).value, _mixerConsole.value.keyboardGain(slot.layer, keyboardVolume(slot.layer).value),
                details[slot.layer].reverb, details[slot.layer].chorus)
        }
        RightDiagSnapshot(backend, app)
    }

    /** Read-only: what the SoundFont file itself asks for (chorus/reverb send, vibrato/LFO pitch, tuning, such modulators) for each enabled RIGHT voice at keys 48/60/72/84. */
    suspend fun rightSf2PitchFxReport(): String = withContext(Dispatchers.IO) {
        val sb = StringBuilder("SF2 PITCH/FX REQUESTS (file's own generators; BASSMIDI's implicit CC1/pressure vibrato modulators are NOT listed)\n")
        for (slot in _rightVoices.value.filter { it.layer in 0..2 && it.enabled }) {
            val uri = contentResolver.listSoundFonts().firstOrNull { it.second == slot.soundFontName }?.first
            sb.append("${slot.label} '${slot.displayName()}' sf2=${slot.soundFontName} bank=${slot.bank} pc=${slot.program}\n")
            for (key in intArrayOf(48, 60, 72, 84)) {
                val fx = try { uri?.let { contentResolver.openInputStream(it)?.buffered()?.use { st -> com.yourapp.yamahaarranger.audio.Sf2PitchFx.read(st, slot.bank, slot.program, key) } } } catch (e: Exception) { null }
                sb.append("  key=$key ").append(fx?.summary() ?: "not proven (file/preset not readable at this bank/program)").append(if (fx != null && fx.asksForChorus) "  <- SF2 itself requests chorus" else "").append(if (fx != null && fx.asksForPitchModulation) "  <- SF2 itself requests pitch modulation" else "").append('\n')
            }
        }
        sb.toString().also { DebugLog.add(it) }
    }

    private val touchStore by lazy { com.yourapp.yamahaarranger.audio.TouchResponseStore(java.io.File(contentResolver.browserMemoryPath().toFile().parentFile, "touch_response.txt")) }
    private val _touchResponse = MutableStateFlow(com.yourapp.yamahaarranger.audio.RightUsbTouch.response)
    val touchResponse: StateFlow<com.yourapp.yamahaarranger.audio.TouchResponse> = _touchResponse
    init { viewModelScope.launch(Dispatchers.IO) { val v = touchStore.read(); com.yourapp.yamahaarranger.audio.RightUsbTouch.response = v; _touchResponse.value = v; _touchCustom.value = com.yourapp.yamahaarranger.audio.TouchCustom.gamma to com.yourapp.yamahaarranger.audio.TouchCustom.floor } }
    /** USB-MIDI -> RIGHT 1/2/3 only; persisted; takes effect from the next NOTE_ON. */
    fun setTouchResponse(v: com.yourapp.yamahaarranger.audio.TouchResponse) {
        com.yourapp.yamahaarranger.audio.RightUsbTouch.response = v; _touchResponse.value = v
        DebugLog.add("🎹 TOUCH RESPONSE (USB→RIGHT) = ${v.label}")
        viewModelScope.launch(Dispatchers.IO) { try { touchStore.write(v) } catch (e: Exception) { DebugLog.add("Touch response not saved: ${e.javaClass.simpleName}") } }
    }
    private val _touchCustom = MutableStateFlow(com.yourapp.yamahaarranger.audio.TouchCustom.gamma to com.yourapp.yamahaarranger.audio.TouchCustom.floor)
    val touchCustom: StateFlow<Pair<Double, Int>> = _touchCustom
    /** CUSTOM curve parameters (gamma 0.30..1.50, floor 1..100). Only used while Touch Response = Custom; persisted with the mode. */
    fun setTouchCustom(gamma: Double, floor: Int) {
        com.yourapp.yamahaarranger.audio.TouchCustom.set(gamma, floor)
        _touchCustom.value = com.yourapp.yamahaarranger.audio.TouchCustom.gamma to com.yourapp.yamahaarranger.audio.TouchCustom.floor
        setTouchResponse(_touchResponse.value)
    }
    private val gainStore by lazy { com.yourapp.yamahaarranger.audio.InternalGainStore(java.io.File(contentResolver.browserMemoryPath().toFile().parentFile, "internal_gain.txt")) }
    private val _internalGainDb = MutableStateFlow(0)
    val internalGainDb: StateFlow<Int> = _internalGainDb
    init { viewModelScope.launch(Dispatchers.IO) { val v = gainStore.read(); audioEngine.setInternalGainDb(v.toFloat()); _internalGainDb.value = v } }
    /** INTERNAL OUTPUT GAIN 0..12 dB on the BASSMIDI mix only (0 = legacy default / rollback). Saved; never sent to MIDI OUT. */
    fun setInternalGainDb(db: Int) {
        val v = com.yourapp.yamahaarranger.audio.InternalGain.clamp(db)
        _internalGainDb.value = v
        DebugLog.add("🔊 INTERNAL GAIN = +$v dB (BASSMIDI mix only, MIDI OUT unchanged)")
        viewModelScope.launch(Dispatchers.IO) { audioEngine.setInternalGainDb(v.toFloat()); audioEngine.resetInternalGainStats(); try { gainStore.write(v) } catch (e: Exception) { DebugLog.add("Internal gain not saved: ${e.javaClass.simpleName}") } }
    }
    fun internalGainReport(): com.yourapp.yamahaarranger.audio.InternalGain.Report? = com.yourapp.yamahaarranger.audio.InternalGain.parse(audioEngine.internalGainReport())
    fun resetInternalGainStats() { audioEngine.resetInternalGainStats() }
    /** Real output level (peak of the last audio block, 0..1) for the Mixer's MASTER meter. */
    fun masterLevel(): Float = audioEngine.masterLevel()
    /** Which keys of the physical keyboard are down (original MIDI IN notes), for the on-screen keyboard. */
    val liveKeys: com.yourapp.midi.LiveKeyState get() = midiInputManager.liveKeys
    // ---- Split point + MIDI IN channels (persisted in keyboard_input.txt; defaults = baseline: split 54 / F#3, channel 1 only) ----
    private val splitByKey = com.yourapp.yamahaarranger.audio.SplitByKey()
    private val keyboardInputStore by lazy { com.yourapp.yamahaarranger.audio.KeyboardInputSettingsStore(java.io.File(contentResolver.browserMemoryPath().toFile().parentFile, "keyboard_input.txt")) }
    private val _splitNote = MutableStateFlow(com.yourapp.yamahaarranger.audio.SplitPoint.DEFAULT)
    /** Highest key of the LEFT area (a key AT the split is LEFT). */
    val splitNote: StateFlow<Int> = _splitNote
    private val _splitArmed = MutableStateFlow(false)
    val splitArmed: StateFlow<Boolean> = _splitArmed
    private val _extraInputChannels = MutableStateFlow(0)
    /** Bit n = MIDI IN channel n+1 (2..8) is also played as keyboard. */
    val extraInputChannels: StateFlow<Int> = _extraInputChannels
    init {
        viewModelScope.launch(Dispatchers.IO) {
            val s = keyboardInputStore.read()
            midiInputManager.extraInputChannels = s.extraChannels; _extraInputChannels.value = s.extraChannels
            _splitNote.value = arrangerBrain.setSplitNote(s.split)
        }
    }
    private fun persistKeyboardInput() {
        val s = com.yourapp.yamahaarranger.audio.KeyboardInputSettings(_splitNote.value, _extraInputChannels.value)
        viewModelScope.launch(Dispatchers.IO) { try { keyboardInputStore.write(s) } catch (e: Exception) { DebugLog.add("Keyboard input settings not saved: ${e.javaClass.simpleName}") } }
    }
    private fun applySplit(note: Int) {
        _splitNote.value = arrangerBrain.setSplitNote(note); _splitArmed.value = false; persistKeyboardInput()
    }
    fun nudgeSplit(semitones: Int) { splitByKey.cancel(); _splitArmed.value = false; applySplit(com.yourapp.yamahaarranger.audio.SplitPoint.step(_splitNote.value, semitones)) }
    fun resetSplit() { splitByKey.cancel(); _splitArmed.value = false; applySplit(com.yourapp.yamahaarranger.audio.SplitPoint.DEFAULT) }
    fun armSplitByKey() { splitByKey.arm(); _splitArmed.value = true; DebugLog.add("🎹 SET BY KEY armed: press a key on the E343 or on the screen keyboard") }
    fun cancelSplitByKey() { splitByKey.cancel(); _splitArmed.value = false }
    /** Also play MIDI IN channel [channel] (2..8) as keyboard (e.g. the E343 Split voice). Takes effect from the next NOTE_ON; held notes are untouched. */
    fun toggleInputChannel(channel: Int) {
        if (channel !in 1..7) return
        val next = _extraInputChannels.value xor (1 shl channel)
        midiInputManager.extraInputChannels = next; _extraInputChannels.value = next; persistKeyboardInput()
    }
    /** What the keyboard sent so far, per MIDI channel, and whether it was played or ignored by the channel filter. */
    fun midiInReport(): String = midiInputManager.inputStats.summary(_splitNote.value)
    fun resetMidiInReport() { midiInputManager.inputStats.reset() }
    /** What MIDI OUT has really been sent (per channel: Bank/Program, controllers, written notes); also copied to the debug log. */
    fun midiOutReport(): String = midiInputManager.midiOutReport().also { DebugLog.add(it) }
    fun resetMidiOutReport() { midiInputManager.resetMidiOutReport() }
    /** EXPERIMENT (default LEGACY): PSR-E343 NOTE OFF for EnglishWaltz2 Rhythm 2 note 26 on MIDI OUT only. */
    fun e343DrumNoteOffLabel(): String = com.yourapp.yamahaarranger.arranger.E343DrumNoteOff.let { "E343 26 OFF: " + it.mode.name + (if (it.mode == com.yourapp.yamahaarranger.arranger.E343DrumNoteOffMode.SHORT_GATE) " " + it.gateMs + "ms" else "") }
    fun e343DrumNoteOffNextMode() { com.yourapp.yamahaarranger.arranger.E343DrumNoteOff.nextMode() }
    fun e343DrumNoteOffNextGate() { com.yourapp.yamahaarranger.arranger.E343DrumNoteOff.nextGate() }
    fun e343DrumNoteOffReport(): String = com.yourapp.yamahaarranger.arranger.E343DrumNoteOff.report().also { DebugLog.add(it) }
    /** Experiment page state, read from the experiment itself (what the engine really uses, not a UI copy). */
    fun e343ExperimentUi(): E343ExperimentUiState = com.yourapp.yamahaarranger.arranger.E343DrumNoteOff.snapshot().let { x ->
        E343ExperimentUiState(x.mode, x.gateMs, x.gates, x.styleName, x.styleInScope, x.routerWired, x.tracked, x.offAuthored, x.offGate, x.offRetrigger, x.offRelease, x.dropped, x.open)
    }
    fun e343SetMode(name: String) { if (com.yourapp.yamahaarranger.arranger.E343DrumNoteOff.setModeByName(name)) persistE343() }
    fun e343SetGate(ms: Int) { com.yourapp.yamahaarranger.arranger.E343DrumNoteOff.setGate(ms); DebugLog.add("E343 DRUM NOTE OFF gate=${ms}ms"); persistE343() }
    // Saved E343 experiment choice (e343_drum_noteoff.txt next to keyboard_input.txt). No file / unreadable / invalid -> LEGACY + 120 ms.
    // The saved mode still acts only on EnglishWaltz2, Rhythm 2, note 26, MIDI OUT (scope is in code, never in the file).
    private val e343File by lazy { java.io.File(contentResolver.browserMemoryPath().toFile().parentFile, "e343_drum_noteoff.txt") }
    private fun persistE343() {
        val text = com.yourapp.yamahaarranger.arranger.E343DrumNoteOff.encodeSetting()
        viewModelScope.launch(Dispatchers.IO) {
            try { val tmp = java.io.File(e343File.path + ".tmp"); tmp.writeText(text); if (!tmp.renameTo(e343File)) { e343File.writeText(text); tmp.delete() } }
            catch (e: Exception) { DebugLog.add("E343 experiment setting not saved: ${e.javaClass.simpleName}") }
        }
    }
    init {
        viewModelScope.launch(Dispatchers.IO) {
            val text = try { if (e343File.isFile && e343File.length() <= 4096) e343File.readText() else null } catch (e: Exception) { null }
            val m = com.yourapp.yamahaarranger.arranger.E343DrumNoteOff.restoreSetting(text)
            DebugLog.add("E343 DRUM NOTE OFF restored mode=${m.name} gate=${com.yourapp.yamahaarranger.arranger.E343DrumNoteOff.gateMs}ms (acts on EnglishWaltz2 only)")
        }
    }
    fun e343ResetStats() { com.yourapp.yamahaarranger.arranger.E343DrumNoteOff.resetStats() }
    fun logRightInputProbe() { DebugLog.add(com.yourapp.yamahaarranger.audio.RightInputProbe.report()) }

    fun resetRightDiagStats() {
        com.yourapp.yamahaarranger.audio.RightInputProbe.reset()
        com.yourapp.yamahaarranger.audio.RightVelocityMonitor.shared.reset()
        viewModelScope.launch(Dispatchers.Default) { audioEngine.resetRightVelocityStats() }
    }

    fun runKeyboardReleaseProbe(part: KeyboardPart, onResult: (ByteArray) -> Unit) {
        viewModelScope.launch(Dispatchers.Default) {
            var wav = byteArrayOf()
            try {
                val probe = audioEngine.diagnosticKeyboardRelease(part) { !arrangerBrain.state.value.isPlaying }
                wav = probe.wav
                probe.report.lineSequence().filter { it.isNotBlank() }.forEach(DebugLog::add)
                DebugLog.add("RELEASE CONTEXT part=${part.label} knob=${_releaseControl.value.knobValue} effective=${_releaseControl.value.effectiveValue} releaseEnabled=${_releaseControl.value.enabled} panelSustain=${_sustainEnabled.value} " +
                    "midiOut=${_midiOutEnabled.value} externalAudioUsesCC72=${_midiOutEnabled.value}")
                audioEngine.keyboardVoiceSnapshot().lineSequence().filter { it.isNotBlank() }.forEach(DebugLog::add)
            } catch (error: Exception) {
                DebugLog.add("❌ RELEASE PCM failed: ${error.javaClass.simpleName}: ${error.message}")
            } finally { withContext(NonCancellable + Dispatchers.Main) { onResult(wav) } }
        }
    }

    fun playTestTone() {
        viewModelScope.launch {
            DebugLog.add("🔊 TEST TONE")
            for (note in intArrayOf(60, 64, 67)) { audioEngine.testTone(note, 0.9f); delay(400); audioEngine.noteOff(note) }
        }
    }

    // Snapshot of the parsed style for explicit read-only Inspector export.
    // Does not record inside the note/timing loop or modify ArrangerBrain.
    private var drumAuditStyle: com.yourapp.yamahaarranger.style.ParsedStyle? = null

    suspend fun diagnosticDrumWav(bank: Int, pc: Int, key: Int, velocity: Int): ByteArray {
        if (uiState.value.isPlaying) return byteArrayOf()
        val style = drumAuditStyle ?: return byteArrayOf()
        val profiles = style.sections.keys.map {
            com.yourapp.yamahaarranger.arranger.DrumStyleAuditProfile.from(style, it)
        }
        // Only audition an event key/velocity present in the loaded raw style; no guessed remap.
        if (profiles.none { profile -> profile.histogram.toList().chunked(4).any { it[1] == key && it[2] == velocity } })
            return byteArrayOf()
        return withContext(Dispatchers.IO) {
            if (uiState.value.isPlaying) byteArrayOf() else audioEngine.diagnosticDrumWav(bank, pc, key, velocity)
        }
    }

    fun armChordDiagnostic() {
        DebugLog.beginTiming()
        arrangerBrain.armChordDiagnostic()
        DebugLog.add("CHORD CAPTURE armed for 60s; play C -> F -> G -> C, then END CAPTURE and SAVE CHORD (small file)")
    }
    fun stopChordDiagnostic() {
        arrangerBrain.stopChordDiagnostic()
        DebugLog.endTiming()
        DebugLog.add("CHORD CAPTURE ended; SAVE CHORD exports the small focused report")
    }

    suspend fun compactChordReport(): String = withContext(Dispatchers.Default) {
        val header = "YAMAHA ARRANGER CHORD CAPTURE (compact)\nStyle=${uiState.value.styleName.take(64)} section=${uiState.value.activeSection} maxFileBytes=49152\nNo SF2 inventories/zone dumps. Channel numbers zero-based.\n"
        val rows = (DebugLog.timingReport() + "\n" + arrangerBrain.compactChordDiagnosticReport() + "\n" + audioEngine.compactChordDiagnosticReport()).lineSequence().toList()
        com.yourapp.yamahaarranger.arranger.ChordReportBounds.lines(header, rows)
    }

    fun diagnosticSoloStrings2() {
        for (channel in 8..15) {
            val muted = channel != 14
            _voiceAssignments.value = _voiceAssignments.value.map {
                if (it.channel == channel) it.copy(styleMuted = muted) else it
            }
            arrangerBrain.setStyleChannelMute(channel, muted)
        }
        DebugLog.add("DIAGNOSTIC SOLO Strings2 ch14=UNMUTED otherStyleChannels=MUTED; wait a full MainD section for new notes")
    }

    /** File-only scanner: no AudioEngineManager/ArrangerBrain calls, no import or cache writes. */
    suspend fun exportSf2Metadata(output: java.io.OutputStream, full: Boolean): com.yourapp.audio.Sf2SemanticInventory.Summary {
        check(!uiState.value.isPlaying) { "STOP before SF2 metadata export" }
        return withContext(Dispatchers.IO) {
            val sources = contentResolver.sf2MetadataSources()
            com.yourapp.audio.Sf2SemanticInventory.export(sources, output, full)
        }
    }

    /** File-only selection and independent JNI backend; no production audio/arranger calls. */
    suspend fun managedAuditionFonts(): List<com.yourapp.audio.ManagedSf2Audition.Font> {
        check(!uiState.value.isPlaying) { "STOP before scanning audition fingerprints" }
        return withContext(Dispatchers.IO) {
            com.yourapp.audio.ManagedSf2Audition.fonts(contentResolver.sf2MetadataSources())
        }
    }

    suspend fun managedSf2Audition(
        request: com.yourapp.audio.ManagedSf2Audition.Request,
        scratch: java.io.File,
        backend: (java.io.File, com.yourapp.audio.ManagedSf2Audition.Request) -> com.yourapp.audio.ManagedSf2Audition.NativeResult =
            com.yourapp.audio.ManagedSf2AuditionNative::decode
    ): com.yourapp.audio.ManagedSf2Audition.Result {
        check(!uiState.value.isPlaying) { "STOP before diagnostic audition" }
        return withContext(Dispatchers.IO) {
            com.yourapp.audio.ManagedSf2Audition.render(request, contentResolver.sf2MetadataSources(), scratch,
                { !uiState.value.isPlaying }, backend)
        }
    }

    private val drumShadowCache = com.yourapp.audio.DrumShadowPlanner.Cache()

    /** Whole-demand generic milestone; resource/lane attestation absence causes per-note ABSTAIN. */
    suspend fun exportGenericDrumShadow(allowApproximation: Boolean = false, requestExperimental: Boolean = false): String {
        check(!uiState.value.isPlaying) { "STOP before preparing generic shadow resolver" }
        val style=drumAuditStyle ?: error("Load a style first")
        return withContext(Dispatchers.IO) {
            val p=com.yourapp.audio.DrumShadowPlanner
            val fonts=p.inventory(contentResolver.sf2MetadataSources())
            val demand=p.requests(style)
            val registry=com.yourapp.audio.DrumSemanticEvidenceRegistry.bundled()
            check(!uiState.value.isPlaying && drumAuditStyle===style) { "Style/playback changed; STOP and retry" }
            val before=p.snapshot(audioEngine.shadowDrumSnapshot(),fonts)
            val generic=com.yourapp.audio.GenericDrumResolver
            // No native resource/lane adapter is invented from a metadata-only readiness observation.
            val plan=generic.compile(demand,fonts,registry,before,before,com.yourapp.audio.GenericDrumResolver.Policy(allowApproximation),sourceDigest=p.styleDigest(style))
            val after=p.snapshot(audioEngine.shadowDrumSnapshot(),fonts)
            check(!uiState.value.isPlaying && drumAuditStyle===style) { "Style/playback changed during resolver preparation; retry" }
            val result=if(com.yourapp.audio.DrumEngineeringProof.generation(before,after).status==com.yourapp.audio.DrumEngineeringProof.Status.PASS)plan
                else generic.compile(demand,fonts,registry,before,after,com.yourapp.audio.GenericDrumResolver.Policy(allowApproximation),sourceDigest=p.styleDigest(style))
            check(!uiState.value.isPlaying && drumAuditStyle===style) { "Style/playback changed during final shadow compilation; retry" }
            val rehearsal=com.yourapp.audio.GenericDrumShadowRehearsal
            val legacy=rehearsal.replay(style,result,after,false)
            val proposed=rehearsal.replay(style,result,after,true)
            check(!uiState.value.isPlaying && drumAuditStyle===style) { "Style/playback changed during rehearsal; retry" }
            com.yourapp.audio.GenericDrumShadowExport.export(result,requestExperimental,
                "legacy=$legacy proposed=$proposed projectionTraceIdentical=${legacy.traceSHA256==proposed.traceSHA256};scope=RAW_SOURCE_TOKEN_CONTRACT_NOT_OBSERVED_PRODUCTION_SCHEDULER")
        }
    }

    /** Explicit STOP preparation/export only. No sequencer or runtime activation. */
    suspend fun exportShadowDrum(evidenceText: String = "", allowApproximation: Boolean = false, useAuditedRegistry: Boolean = true): String {
        check(!uiState.value.isPlaying) { "STOP before preparing shadow export" }
        val style = drumAuditStyle ?: error("Load a style first")
        return withContext(Dispatchers.IO) {
            val p = com.yourapp.audio.DrumShadowPlanner
            val demand = p.requests(style)
            val fonts = p.inventory(contentResolver.sf2MetadataSources())
            val evidence = p.evidence(evidenceText)
            val registry = if(useAuditedRegistry) com.yourapp.audio.DrumSemanticEvidenceRegistry.bundled() else com.yourapp.audio.DrumSemanticEvidenceRegistry.empty()
            check(!uiState.value.isPlaying && drumAuditStyle === style) { "Style/playback changed during preparation; STOP and retry" }
            val snapshot = p.snapshot(audioEngine.shadowDrumSnapshot(), fonts)
            val plan = drumShadowCache.prepare(demand,fonts,evidence,com.yourapp.audio.DrumShadowPlanner.Policy(allowApproximation),snapshot,p.styleDigest(style),registry)
            check(!uiState.value.isPlaying && drumAuditStyle === style) { "Style/playback changed during preparation; retry" }
            val proof = com.yourapp.audio.DrumEngineeringProof
            val engineering = proof.audit(plan,fonts,snapshot,snapshot,style)
            // Second observational getter catches changes across the whole worker audit; no resource preparation.
            val after = p.snapshot(audioEngine.shadowDrumSnapshot(), fonts)
            check(!uiState.value.isPlaying && drumAuditStyle === style) { "Style/playback changed during engineering audit; retry" }
            p.export(plan,fonts,snapshot,registry,proof.seal(engineering,snapshot,after))
        }
    }

    suspend fun compactDrumCompatibilityReport(comparison: String = ""): String {
        if (uiState.value.isPlaying) return "DRUM COMPATIBILITY unavailable: STOP before export\n"
        val style = drumAuditStyle ?: return "DRUM COMPATIBILITY unavailable: load a style first\n"
        return withContext(Dispatchers.Default) {
            val profile = com.yourapp.yamahaarranger.arranger.DrumCompatibilityProfile.from(style)
            // Capture after STOP; no resets, audition, preset activation or controller writes.
            val kits = com.yourapp.yamahaarranger.arranger.DrumCompatibilityProfile.comparisonKits(comparison)
                ?: return@withContext "DRUM COMPARE unavailable: enter 1..4 bank:PC pairs separated by commas\n"
            val provenance = if (kits.isEmpty()) profile.header else profile.header.replace("(compact v1)", "(compact compare v2)")
            provenance + if (kits.isEmpty()) audioEngine.drumCompatibilityReport(profile.histogram)
                else audioEngine.drumCompatibilityComparison(profile.histogram, kits)
        }
    }

    suspend fun compactPartPresenceReport(): String = arrangerBrain.compactPartPresenceReport()

    private var pcmSessionUiMark = "PCM_SESSION_UI status=UNMARKED"
    fun setR22ShadowEnabled(value:Boolean) { if(!uiState.value.isPlaying) com.yourapp.yamahaarranger.arranger.DrumKitShadowRuntime.setEnabled(value) }
    fun r22ShadowReport():String = com.yourapp.yamahaarranger.arranger.DrumKitShadowRuntime.report()
    // CPV Style Voice Inspector: read-only style requests and native channel bindings.
    fun styleVoiceRequests(): List<com.yourapp.yamahaarranger.style.StyleVoiceRequest> =
        drumAuditStyle?.let { com.yourapp.yamahaarranger.style.StyleVoiceRequests.extract(it) } ?: emptyList()
    fun channelBindings(): Map<Int, com.yourapp.yamahaarranger.audio.ChannelBinding> =
        (4..15).mapNotNull { ch -> audioEngine.channelBinding(ch)?.let { ch to it } }.toMap()
    fun styleVoiceReportText(): String = buildString {
        appendLine("style='${_styleName.value}'")
        append(com.yourapp.yamahaarranger.style.StyleVoiceRequests.report(styleVoiceRequests()))
        channelBindings().values.sortedBy { it.channel }.forEach { b ->
            appendLine("STYLE_VOICE_ACTUAL ch=${b.channel} status=${b.status} source=${b.source} sf2='${b.soundFontName}' " +
                "bank=${b.bank} pc=${b.program} preset='${b.presetName}' reason=${b.reason}")
        }
    }
    /** Loaded presets of every SoundFont with their content fingerprint (identity is never the name alone). */
    suspend fun loadEditorCatalog(): List<com.yourapp.yamahaarranger.style.CatalogPreset> = withContext(Dispatchers.Default) {
        val pdta = HashMap<Long, String>()
        audioEngine.loadedSoundFontPresets().map {
            com.yourapp.yamahaarranger.style.CatalogPreset(it.soundFontName, pdta.getOrPut(it.soundFontId) { audioEngine.soundFontPdta(it.soundFontId) },
                it.bank, it.program, it.name, it.isDrum)
        }
    }

    /**
     * Style Voice Inspector snapshot. Reads the loaded-preset snapshot and the native channel bindings,
     * so it must run off the main thread. Read-only: nothing here sends MIDI or changes a binding.
     */
    suspend fun loadStyleVoiceInventory(knownCatalog: List<com.yourapp.yamahaarranger.style.CatalogPreset>? = null): com.yourapp.yamahaarranger.style.StyleVoiceInventory? = withContext(Dispatchers.Default) {
        val style = drumAuditStyle ?: return@withContext null
        val catalog = knownCatalog ?: loadEditorCatalog()
        val observed = channelBindings().mapValues { (ch, b) ->
            com.yourapp.yamahaarranger.style.ObservedBinding(ch, b.status, b.source, b.soundFontName, b.pdta, b.bank, b.program, b.presetName, b.reason)
        }
        val activeKey = SECTION_BUTTON_MAP[uiState.value.activeSection]?.styleName
        val overrides = com.yourapp.yamahaarranger.style.StyleVoiceEditorOps.rowOverrides(
            currentOverrides, style.sections.keys, _midiOutEnabled.value,
            { overrideStates[stateKey(false, it.scope, it.section, it.channel)] ?: "UNVERIFIED" },
            { overrideStates[stateKey(true, it.scope, it.section, it.channel)] ?: "UNVERIFIED" })
        com.yourapp.yamahaarranger.style.StyleVoiceInventoryBuilder.build(style, catalog, observed, activeKey, overrides,
            session = com.yourapp.yamahaarranger.style.InspectorSession(playing = uiState.value.isPlaying))
    }

    /** External Voices the user has saved in the Registration EXT list (the only PSR-E343 numbers this app can offer). */
    fun editorExternalChoices(): List<com.yourapp.yamahaarranger.style.ExternalVoice> =
        liveLibrary.value.manifest.externalVoices.map { com.yourapp.yamahaarranger.style.ExternalVoice(it.voice.msb, it.voice.lsb, it.voice.program, it.voice.label) }

    private fun extraKey(drum: Boolean, channel: Int, scope: com.yourapp.yamahaarranger.style.OverrideScope, section: String?, output: com.yourapp.yamahaarranger.style.DrumOutput?) =
        "${if (drum) "D" else "O"}|${output ?: "-"}|$scope|${section ?: "*"}|$channel"

    private fun executeOverrideChanges(old: com.yourapp.yamahaarranger.style.StyleOverrideRecord?, new: com.yourapp.yamahaarranger.style.StyleOverrideRecord?) {
        for (channel in 10..15) {
            val before = old?.midiOutOctave(channel) ?: 0; val after = new?.midiOutOctave(channel) ?: 0
            if (before != after) midiInputManager.setStyleOctaveCorrection(channel, after)
        }
        for (c in com.yourapp.yamahaarranger.style.StyleVoiceEditorOps.diffExtras(old, new)) {
            val section = if (c.scope == com.yourapp.yamahaarranger.style.OverrideScope.ALL) null else c.section
            val key = extraKey(c.drum, c.channel, c.scope, c.section, c.output)
            val ok = if (c.drum) arrangerBrain.setStyleDrumMap(section, c.channel, c.output!!.ordinal, c.notes)
                     else arrangerBrain.setStyleOctaveShift(section, c.channel, c.octaves)
            val present = if (c.drum) c.notes != null else c.octaves != null
            if (present) overrideStates[key] = if (ok) "ACTIVE" else "UNVERIFIED" else overrideStates.remove(key)
        }
        for (c in com.yourapp.yamahaarranger.style.StyleVoiceEditorOps.diff(old, new)) {
            val all = c.scope == com.yourapp.yamahaarranger.style.OverrideScope.ALL
            val key = stateKey(c.external, c.scope, c.section, c.channel)
            if (!c.external) {
                val pin = c.sf2?.pin
                val ok = if (all) arrangerBrain.setStyleVoicePin(c.channel, pin) else arrangerBrain.setStyleSectionVoicePin(c.section!!, c.channel, pin)
                if (pin != null) overrideStates[key] = if (ok) "ACTIVE" else "UNVERIFIED" else overrideStates.remove(key)
            } else {
                val voice = c.externalEntry?.voice
                val ok = arrangerBrain.setStyleExternalVoice(c.section, c.channel, voice)
                if (voice != null) overrideStates[key] = if (ok) "ACTIVE" else "UNVERIFIED" else overrideStates.remove(key)
            }
        }
    }

    private fun emptyProfile() = com.yourapp.yamahaarranger.style.StyleOverrideRecord(currentStyleSha ?: "0".repeat(64), currentStyleFileName, emptyList())

    /** APPLY: plays at once and marks the profile unsaved. [onResult] gets an error text or null. */
    fun editorApply(section: String, channel: Int, original: com.yourapp.yamahaarranger.style.OriginalRef?,
        scope: com.yourapp.yamahaarranger.style.EditScope, replacement: com.yourapp.yamahaarranger.style.Replacement, onResult: (String?) -> Unit) {
        if (currentStyleSha == null) return onResult("No Style is loaded.")
        if (!overridesWritable) return onResult("This Style's stored profile is newer or damaged; it is kept read-only.")
        viewModelScope.launch(Dispatchers.Default) {
            val old = currentOverrides ?: emptyProfile()
            val next = try {
                com.yourapp.yamahaarranger.style.StyleVoiceEditorOps.apply(old, com.yourapp.yamahaarranger.style.EditTarget(section, channel, original), scope, replacement)
            } catch (e: IllegalArgumentException) { return@launch onResult(e.message ?: "Not allowed.") }
            executeOverrideChanges(old, next)
            currentOverrides = next
            refreshAssignmentsFromRecord()
            val problem = com.yourapp.yamahaarranger.style.StyleVoiceEditorOps.diff(old, next).firstOrNull { c ->
                overrideStates[stateKey(c.external, c.scope, c.section, c.channel)] == "UNVERIFIED" }
            onResult(if (problem != null) "Applied, but the engine could not verify it (preset not loaded?). It is kept and marked UNVERIFIED." else null)
        }
    }

    /** Octave shift of a melodic part: APPLY plays at once for the next notes (held notes finish at their own pitch). */
    fun editorApplyOctave(section: String, channel: Int, scope: com.yourapp.yamahaarranger.style.EditScope, octaves: Int?, onResult: (String?) -> Unit) {
        if (currentStyleSha == null) return onResult("No Style is loaded.")
        if (!overridesWritable) return onResult("This Style's stored profile is newer or damaged; it is kept read-only.")
        viewModelScope.launch(Dispatchers.Default) {
            val old = currentOverrides ?: emptyProfile()
            val next = try {
                if (octaves == null) com.yourapp.yamahaarranger.style.StyleVoiceEditorOps.clearOctave(old, com.yourapp.yamahaarranger.style.EditTarget(section, channel, null), scope)
                else com.yourapp.yamahaarranger.style.StyleVoiceEditorOps.applyOctave(old, com.yourapp.yamahaarranger.style.EditTarget(section, channel, null), scope, octaves)
            } catch (e: IllegalArgumentException) { return@launch onResult(e.message ?: "Not allowed.") }
            executeOverrideChanges(old, next); currentOverrides = next; refreshAssignmentsFromRecord(); onResult(null)
        }
    }

    /** Drum note map of Rhythm 1/2 for one output; an empty [notes] removes the map of that scope. */
    fun editorApplyDrumMap(section: String, channel: Int, scope: com.yourapp.yamahaarranger.style.EditScope, output: com.yourapp.yamahaarranger.style.DrumOutput,
        notes: Map<Int, Int>, onResult: (String?) -> Unit) {
        if (currentStyleSha == null) return onResult("No Style is loaded.")
        if (!overridesWritable) return onResult("This Style's stored profile is newer or damaged; it is kept read-only.")
        viewModelScope.launch(Dispatchers.Default) {
            val old = currentOverrides ?: emptyProfile()
            val next = try {
                com.yourapp.yamahaarranger.style.StyleVoiceEditorOps.applyDrumMap(old, com.yourapp.yamahaarranger.style.EditTarget(section, channel, null), scope, output, notes)
            } catch (e: IllegalArgumentException) { return@launch onResult(e.message ?: "Not allowed.") }
            executeOverrideChanges(old, next); currentOverrides = next; refreshAssignmentsFromRecord(); onResult(null)
        }
    }

    // ---- PSR-E343 AUTO VOICE MAPPING + AUTO BALANCE (MIDI OUT only; the internal sound, Style data and notes are never changed) ----
    /** One part of the E343 panel: what the Style asks (all requests of the part), what AUTO sends and why, and the CC7 trims. */
    data class E343OutPartUi(val channel: Int, val role: String, val decisions: List<com.yourapp.yamahaarranger.e343out.E343VoiceDecision>,
        val live: com.yourapp.yamahaarranger.e343out.E343OutAdapter.PartState?, val balance: com.yourapp.yamahaarranger.e343out.E343BalanceRow?,
        val slider: Int, val savedTrim: Int?)
    data class E343OutUi(val mode: com.yourapp.yamahaarranger.e343out.E343OutMode = com.yourapp.yamahaarranger.e343out.E343OutMode.ORIGINAL,
        val styleName: String = "", val parts: List<E343OutPartUi> = emptyList(), val catalogOk: Boolean = false, val dirty: Boolean = false, val message: String = "",
        /** Whether the profile is applied on the MIDI OUT device now in use (DEVICE ROUTING V1). */
        val deviceNote: String = "")
    private val _e343OutUi = MutableStateFlow(E343OutUi())
    /** E343 mode chosen in the panel; it only becomes effective on a MIDI OUT device confirmed as a PSR-E343 (DEVICE ROUTING V1). */
    @Volatile private var e343UserMode = com.yourapp.yamahaarranger.e343out.E343OutMode.ORIGINAL
    @Volatile private var e343DeviceOk = false
    private fun e343ApplyEffective() = midiInputManager.e343Out.setMode(if (e343DeviceOk) e343UserMode else com.yourapp.yamahaarranger.e343out.E343OutMode.ORIGINAL)
    val e343OutUi: StateFlow<E343OutUi> = _e343OutUi
    private val e343OutStore by lazy { com.yourapp.yamahaarranger.e343out.E343OutProfileStore(contentResolver.styleOverrideDirectory()) }
    @Volatile private var e343Catalog: com.yourapp.yamahaarranger.e343out.E343Catalog? = null
    private var e343SavedTrims: Map<Int, Int> = emptyMap()
    private fun e343Catalog(): com.yourapp.yamahaarranger.e343out.E343Catalog? = e343Catalog ?: try {
        com.yourapp.yamahaarranger.e343out.E343Catalog.parse(contentResolver.e343AssetText("E343_VOICES.tsv"), contentResolver.e343AssetText("E343_DRUMKITS.tsv"))
            .also { e343Catalog = it; midiInputManager.e343Out.setCatalog(it); DebugLog.add("E343 OUT catalog voices=${it.voices.size} kits=${it.kits.size}") }
    } catch (e: Exception) { DebugLog.add("E343 OUT catalog unreadable: ${e.javaClass.simpleName}"); null }

    private fun e343ManualVoices(channel: Int): Set<Triple<Int, Int, Int>> =
        currentOverrides?.externalOverrides?.filter { it.channel == channel }?.map { Triple(it.voice.msb, it.voice.lsb, it.voice.program) }?.toSet().orEmpty()

    init {
        midiInputManager.e343Out.mixerSlider = { ch -> _voiceAssignments.value.firstOrNull { it.channel == ch }?.styleVolume ?: 127 }
        midiInputManager.e343Out.manualVoiceLookup = ::e343ManualVoices
        viewModelScope.launch(Dispatchers.IO) {
            val saved = try { java.nio.file.Files.readAllLines(contentResolver.e343OutModeFile()).firstOrNull()?.trim() } catch (_: Exception) { null }
            val mode = com.yourapp.yamahaarranger.e343out.E343OutMode.entries.firstOrNull { it.name == saved } ?: com.yourapp.yamahaarranger.e343out.E343OutMode.ORIGINAL
            if (mode != com.yourapp.yamahaarranger.e343out.E343OutMode.ORIGINAL) e343Catalog()
            e343UserMode = mode; e343ApplyEffective()
            DebugLog.add("E343 OUT mode=${mode.name} (saved)")
            e343OutRefresh()
        }
    }

    /** New Style: plan the E343 voices and balance from the Style data, restore this Style's saved manual MIDI OUT trims. */
    private suspend fun e343OutLoadStyle(parsed: com.yourapp.yamahaarranger.style.ParsedStyle, sha: String) {
        val catalog = withContext(Dispatchers.IO) { e343Catalog() }
        val plan = if (catalog == null) com.yourapp.yamahaarranger.e343out.E343StylePlan.EMPTY else withContext(Dispatchers.Default) {
            com.yourapp.yamahaarranger.e343out.E343StylePlanner.plan(parsed, com.yourapp.yamahaarranger.e343out.E343VoiceMapper(catalog)) }
        e343SavedTrims = withContext(Dispatchers.IO) { e343OutStore.read(sha) }
        midiInputManager.e343Out.setStyle(plan, emptyMap(), e343SavedTrims)
        for (d in plan.decisions) DebugLog.add("E343 OUT plan ch${d.channel + 1} ${d.requestText} -> ${d.status.label} ${d.outText}")
        for (ch in 8..15) plan.balance[ch]?.takeIf { it.autoTrim < 127 }?.let { DebugLog.add("E343 OUT balance ch${ch + 1} autoTrim=${it.autoTrim} ${it.reason}") }
        e343OutRefresh("")
    }

    fun e343OutRefresh(message: String? = null) {
        val out = midiInputManager.e343Out
        val plan = out.currentPlan()
        val live = out.state().associateBy { it.channel }
        val manual = out.manualTrims()
        val channels = (plan.decisions.map { it.channel } + _voiceAssignments.value.map { it.channel }.filter { it in 8..15 }).toSortedSet()
        _e343OutUi.value = E343OutUi(e343UserMode, plan.styleName.ifBlank { currentStyleFileName }, channels.map { ch ->
            E343OutPartUi(ch, com.yourapp.yamahaarranger.e343out.E343Roles.of(ch), plan.forChannel(ch), live[ch], plan.balance[ch],
                _voiceAssignments.value.firstOrNull { it.channel == ch }?.styleVolume ?: 127, manual[ch]) },
            e343Catalog != null, manual != e343SavedTrims, message ?: _e343OutUi.value.message,
            if (e343DeviceOk) "Applied on this MIDI OUT device (confirmed PSR-E343)."
            else "NOT applied now: the MIDI OUT device is not confirmed as a PSR-E343 (SETTINGS → MIDI & AUDIO → MIDI OUTPUT). The Style requests are sent unchanged.")
    }

    fun e343OutSetMode(mode: com.yourapp.yamahaarranger.e343out.E343OutMode) {
        viewModelScope.launch(Dispatchers.IO) {
            if (mode != com.yourapp.yamahaarranger.e343out.E343OutMode.ORIGINAL && e343Catalog() == null) { e343OutRefresh("E343 list not available: mode not changed"); return@launch }
            e343UserMode = mode; e343ApplyEffective()
            try { java.nio.file.Files.write(contentResolver.e343OutModeFile(), listOf(mode.name)) } catch (e: Exception) { DebugLog.add("E343 OUT mode not saved: ${e.javaClass.simpleName}") }
            DebugLog.add("E343 OUT mode=${mode.name}")
            e343OutRefresh("MIDI OUT mode: ${mode.label}")
        }
    }

    /** Manual MIDI OUT trim of one part (null = back to automatic). Takes effect at once; SAVE keeps it with this Style. */
    fun e343OutSetManualTrim(channel: Int, value: Int?) {
        midiInputManager.e343Out.setManualTrim(channel, value)
        e343OutRefresh("")
    }

    fun e343OutSave() {
        val sha = currentStyleSha ?: return e343OutRefresh("No Style is loaded.")
        val trims = midiInputManager.e343Out.manualTrims()
        viewModelScope.launch(Dispatchers.IO) {
            val msg = try { e343OutStore.write(sha, trims); e343SavedTrims = trims
                if (trims.isEmpty()) "Manual MIDI OUT trims removed for this Style." else "Saved with this Style: " + trims.entries.joinToString { "${com.yourapp.yamahaarranger.e343out.E343Roles.of(it.key)} ${it.value}" }
            } catch (e: Exception) { "Not saved: ${e.javaClass.simpleName}" }
            DebugLog.add("E343 OUT $msg")
            e343OutRefresh(msg)
        }
    }

    /** Style Voice Editor detail line: the AUTO E343 decision for this exact request (mode-independent preview). */
    fun e343AutoTextFor(channel: Int, msb: Int?, lsb: Int?, program: Int?): String? {
        if (program == null) return null
        val d = midiInputManager.e343Out.currentPlan().decision(channel, msb ?: 0, lsb ?: 0, program) ?: return null
        return "${d.status.label}: ${d.outText} — ${d.reason}" + d.warnings.joinToString("") { "\n⚠ $it" } +
            "\nMode now: ${midiInputManager.e343Out.mode.label}"
    }

    /** Plain-text report of the E343 panel (also written to the debug log on request). */
    fun e343OutReport(): String = buildString {
        val ui = _e343OutUi.value
        append("E343 OUT mode=${ui.mode.label} style='${ui.styleName}'\n")
        for (p in ui.parts) {
            for (d in p.decisions) append("${p.role} ch${p.channel + 1}: ${d.requestText} -> ${d.status.label} ${d.outText} | ${d.reason}${d.warnings.joinToString("") { " | WARN $it" }}\n")
            append("${p.role} ch${p.channel + 1}: autoTrim=${p.balance?.autoTrim ?: 127} manual=${p.savedTrim ?: "-"} slider=${p.slider} effective=${p.live?.trim ?: 127} (${p.live?.trimSource ?: "-"}) styleCC7=${p.live?.rawCc7 ?: -1} sentCC7=${p.live?.sentCc7 ?: -1}\n")
        }
    }

    /** PSR-E343 voice names from the user's own Yamaha Data List file (/storage/emulated/0/YamahaArranger/E343_VOICES.tsv); empty when absent. */
    fun editorDeviceCatalog(): List<com.yourapp.yamahaarranger.style.ExternalVoice> = try {
        val file = java.io.File(android.os.Environment.getExternalStorageDirectory(), "YamahaArranger/E343_VOICES.tsv")
        if (file.isFile && file.length() <= 1_000_000) com.yourapp.yamahaarranger.style.StyleVoiceEditorOps.parseDeviceCatalog(file.readText()) else emptyList()
    } catch (e: Exception) { DebugLog.add("E343 catalog unreadable: ${e.javaClass.simpleName}"); emptyList() }

    private val keyCoverageCache = HashMap<String, Set<Int>?>()
    /** Keys with a sample in the kit of this Rhythm part: the pinned kit if any, else the Style's resolved kit. Read from the SF2 file's zone tables; null = not provable. */
    suspend fun editorKeyCoverage(row: com.yourapp.yamahaarranger.style.StyleVoiceRow): Set<Int>? = withContext(Dispatchers.IO) {
        val pin = com.yourapp.yamahaarranger.style.StyleOverrideResolver.sf2(currentOverrides, row.section, row.destinationChannel)?.pin
        val file = pin?.soundFontName ?: row.actualSoundFont.takeIf { it.isNotBlank() }
        val bank = pin?.bank ?: row.actualBank
        val program = pin?.program ?: row.actualProgram
        if (file == null || bank == null || program == null) return@withContext null
        val key = "$file|$bank|$program"
        synchronized(keyCoverageCache) { if (keyCoverageCache.containsKey(key)) return@withContext keyCoverageCache[key] }
        val uri = contentResolver.listSoundFonts().firstOrNull { it.second == file }?.first
        val keys = try { uri?.let { contentResolver.openInputStream(it)?.buffered()?.use { s -> com.yourapp.yamahaarranger.style.Sf2KeyCoverage.keys(s, bank, program) } } }
            catch (e: Exception) { DebugLog.add("Key coverage unreadable: ${e.javaClass.simpleName}"); null }
        synchronized(keyCoverageCache) { keyCoverageCache[key] = keys }
        keys
    }

    fun editorHasExtras(): Boolean = currentOverrides?.let { it.octaveShifts.isNotEmpty() || it.drumMaps.isNotEmpty() || it.midiOutOctaves.isNotEmpty() } ?: false

    /** MIDI OUT octave correction of a melodic part in the working profile (0 = none). */
    fun editorMidiOutOctave(channel: Int): Int = currentOverrides?.midiOutOctave(channel) ?: 0
    /** Sets the MIDI OUT octave correction (-2..+2) of Bass/Chord 1/Chord 2/Pad/Phrase 1/Phrase 2 for this Style: heard at once on MIDI OUT, saved with SAVE PROFILE. */
    fun editorSetMidiOutOctave(channel: Int, octaves: Int, onResult: (String?) -> Unit) {
        if (currentStyleSha == null) return onResult("No Style is loaded.")
        if (!overridesWritable) return onResult("This Style's stored profile is newer or damaged; it is kept read-only.")
        viewModelScope.launch(Dispatchers.Default) {
            val old = currentOverrides ?: emptyProfile()
            val next = try { old.withMidiOutOctave(channel, octaves) } catch (e: IllegalArgumentException) { return@launch onResult(e.message ?: "Not allowed.") }
            executeOverrideChanges(old, next)
            currentOverrides = next
            refreshAssignmentsFromRecord()
            onResult(null)
        }
    }
    /** RESET ALL TO 0 for the MIDI OUT octave corrections only (voices and other edits stay). */
    fun editorResetMidiOutOctaves(onResult: (String?) -> Unit) {
        if (currentStyleSha == null) return onResult("No Style is loaded.")
        if (!overridesWritable) return onResult("This Style's stored profile is newer or damaged; it is kept read-only.")
        viewModelScope.launch(Dispatchers.Default) {
            val old = currentOverrides ?: emptyProfile()
            val next = old.copy(midiOutOctaves = emptyList(), revision = old.revision + 1)
            executeOverrideChanges(old, next)
            currentOverrides = next
            refreshAssignmentsFromRecord()
            onResult(null)
        }
    }

    /** Effective octave shown in the editor (section-specific, then part-wide). */
    fun editorOctave(section: String, channel: Int): Int = com.yourapp.yamahaarranger.style.StyleOverrideResolver.octave(currentOverrides, section, channel)
    /** The stored map of exactly this level (what the dialog edits). */
    fun editorDrumMap(section: String, channel: Int, scope: com.yourapp.yamahaarranger.style.EditScope, output: com.yourapp.yamahaarranger.style.DrumOutput): Map<Int, Int> {
        val level = if (scope == com.yourapp.yamahaarranger.style.EditScope.ALL_SECTIONS) com.yourapp.yamahaarranger.style.OverrideScope.ALL else com.yourapp.yamahaarranger.style.OverrideScope.SECTION
        return currentOverrides?.drumMaps?.firstOrNull { it.channel == channel && it.output == output && it.scope == level && (level == com.yourapp.yamahaarranger.style.OverrideScope.ALL || it.section == section) }?.notes ?: emptyMap()
    }
    /** Drum notes the Style plays on this Rhythm part with their counts (section null = whole Style). */
    fun editorDrumUsage(section: String?, channel: Int): Map<Int, Int> =
        drumAuditStyle?.let { com.yourapp.yamahaarranger.style.StyleVoiceEditorOps.drumNoteUsage(it.sections, section, channel) } ?: emptyMap()

    private fun editorReset(change: (com.yourapp.yamahaarranger.style.StyleOverrideRecord) -> com.yourapp.yamahaarranger.style.StyleOverrideRecord) {
        if (currentStyleSha == null) return
        viewModelScope.launch(Dispatchers.Default) {
            val old = currentOverrides ?: emptyProfile()
            val next = change(old)
            executeOverrideChanges(old, next)
            currentOverrides = next
            refreshAssignmentsFromRecord()
        }
    }
    /** RESET PART: every level of one part; the Style's own request plays again. */
    fun editorResetPart(channel: Int) = editorReset { it.withoutPart(channel) }
    /** RESET SECTION: section-specific entries of one section; part-wide entries stay. */
    fun editorResetSection(section: String) = editorReset { it.withoutSection(section) }
    /** RESET ALL: the Style plays exactly as authored. Saving afterwards deletes the stored profile. */
    fun editorResetAll() = editorReset { it.cleared() }

    /** DISCARD: drops the unsaved edits. The saved profile (or none) becomes the working profile again and its settings are applied through the same diff as every other edit. */
    fun editorDiscard(onResult: (String) -> Unit) {
        if (currentStyleSha == null) return onResult("")
        viewModelScope.launch(Dispatchers.Default) {
            val old = currentOverrides ?: emptyProfile()
            val saved = savedOverrides
            executeOverrideChanges(old, saved ?: emptyProfile())
            currentOverrides = saved
            refreshAssignmentsFromRecord()
            onResult("Unsaved changes discarded.")
        }
    }

    /** SAVE PROFILE: writes the working profile next to (not into) the Style file, keyed by its content hash. */
    fun editorSave(onResult: (String) -> Unit) {
        val sha = currentStyleSha ?: return onResult("No Style is loaded.")
        if (!overridesWritable) return onResult("Not saved: the stored profile is newer or damaged and is kept read-only.")
        viewModelScope.launch {
            val record = (currentOverrides ?: emptyProfile()).copy(styleFileName = currentStyleFileName, savedAt = System.currentTimeMillis())
            val message = try {
                withContext(Dispatchers.IO) { if (record.isEmpty) overrideStore.delete(sha) else overrideStore.write(record) }
                currentOverrides = record; savedOverrides = record
                if (record.isEmpty) "Profile removed: the Style plays as authored." else "Profile saved (revision ${record.revision})."
            } catch (error: Exception) { "Not saved: ${error.javaClass.simpleName}" }
            _styleEditorUi.value = editorSnapshot(message)
            onResult(message)
        }
    }

    private var auditionJob: kotlinx.coroutines.Job? = null
    /**
     * AUDITION: four short test notes on the part's own Style channel, only while the Style is stopped.
     * [replacement] null with [useOriginal] plays the Style's own request. Nothing is saved; the effective voice comes back at the end.
     */
    fun editorAudition(row: com.yourapp.yamahaarranger.style.StyleVoiceRow, replacement: com.yourapp.yamahaarranger.style.Replacement?,
        useOriginal: Boolean, onResult: (String?) -> Unit, notes: List<Int>? = null) {
        if (uiState.value.isPlaying) return onResult("Stop the Style first: audition uses this part's own channel.")
        if (row.program == null && useOriginal) return onResult("The Style sends no Program Change for this part.")
        val channel = row.destinationChannel
        auditionJob?.cancel()
        auditionJob = viewModelScope.launch(Dispatchers.Default) {
            val pin = when (replacement) {
                is com.yourapp.yamahaarranger.style.Replacement.Sf2 -> replacement.preset.let {
                    com.yourapp.yamahaarranger.style.StyleVoicePin(it.soundFontName, it.bank, it.program, it.name, false) }
                is com.yourapp.yamahaarranger.style.Replacement.DrumKit -> replacement.preset.let {
                    com.yourapp.yamahaarranger.style.StyleVoicePin(it.soundFontName, it.bank, it.program, it.name, true) }
                else -> null
            }
            val original = if (useOriginal) Triple(row.program!!, com.yourapp.yamahaarranger.style.StyleVoiceInventoryBuilder.requestedBank(row.msb, row.lsb), row.casmVoiceName.ifBlank { null }) else null
            val external = when {
                replacement is com.yourapp.yamahaarranger.style.Replacement.External -> replacement.voice
                useOriginal -> com.yourapp.yamahaarranger.style.ExternalVoice(row.msb ?: 0, row.lsb ?: 0, row.program!!, "Style request")
                else -> null
            }
            val refusal = arrangerBrain.auditionBegin(channel, pin, original, external)
            if (refusal != null) return@launch onResult(refusal)
            _styleEditorUi.value = _styleEditorUi.value.copy(auditioning = true)
            var sounding = -1
            try {
                for (note in notes ?: com.yourapp.yamahaarranger.style.StyleVoiceEditorOps.auditionNotes(channel)) {
                    if (uiState.value.isPlaying) break
                    arrangerBrain.auditionNote(channel, note, true); sounding = note
                    kotlinx.coroutines.delay(380)
                    arrangerBrain.auditionNote(channel, note, false); sounding = -1
                    kotlinx.coroutines.delay(60)
                }
            } finally {
                withContext(kotlinx.coroutines.NonCancellable) {
                    if (sounding >= 0) arrangerBrain.auditionNote(channel, sounding, false)
                    arrangerBrain.auditionEnd(channel)
                    _styleEditorUi.value = _styleEditorUi.value.copy(auditioning = false)
                }
            }
            onResult(null)
        }
    }
    fun editorAuditionStop() { auditionJob?.cancel() }

    // LATENCY_PROBE: statistics only; both calls are safe during playback but belong off the realtime path.
    fun latencyReport(): String = audioEngine.latencyReport()
    fun latencyReset() = audioEngine.latencyReset()
    // P-A EXPERIMENT: Inspector-only toggle; refused while the Style plays (switch only when stopped).
    fun paDiagnosticModeLabel(): String = audioEngine.paDiagnosticModeLabel()
    /** Inspector RESET LATENCY: the existing probe reset plus the P-A counters and the xrun baseline. */
    fun latencyResetAll() { audioEngine.latencyReset(); audioEngine.paReset() }
    // P-B0.1 TARGETED PROBES: Inspector-only on/off (observer only; safe at any time, switched only while stopped for clean runs).
    fun pbProbesLabel(): String = if (audioEngine.pbProbesEnabled()) "ON" else "OFF"
    // P-B1a EXPERIMENT: Inspector-only, switched only while the Style is stopped.
    fun pb1aLabel(): String = if (audioEngine.pb1aDrumBindCache()) "ON" else "OFF"
    fun togglePb1a(): Boolean {
        if (arrangerBrain.state.value.isPlaying) return false
        audioEngine.setPb1aDrumBindCache(!audioEngine.pb1aDrumBindCache())
        return true
    }
    // P-B0.2 EXPERIMENT: Inspector-only, switched only while the Style is stopped.
    fun pb02Label(): String = if (audioEngine.pb02Enabled()) "ON" else "OFF"
    fun togglePb02(): Boolean {
        if (arrangerBrain.state.value.isPlaying) return false
        audioEngine.setPb02Enabled(!audioEngine.pb02Enabled())
        return true
    }
    fun togglePbProbes(): Boolean {
        if (arrangerBrain.state.value.isPlaying) return false
        if (com.yourapp.yamahaarranger.audio.DiagMinimal.on) return false // DIAG_MINIMAL owns this toggle while ON
        audioEngine.setPbProbesEnabled(!audioEngine.pbProbesEnabled())
        return true
    }
    fun togglePaDiagnosticMode(): Boolean {
        if (arrangerBrain.state.value.isPlaying) return false
        if (com.yourapp.yamahaarranger.audio.DiagMinimal.on) return false // DIAG_MINIMAL owns this toggle while ON
        audioEngine.setPaDiagnosticMode(if (audioEngine.paDiagnosticMode() == 1) 0 else 1)
        return true
    }
    // DIAGNOSTICS_MINIMAL EXPERIMENT (Stage 1): one switch, refused while the Style plays; OFF restores the saved toggles.
    // Temporary Inspector button: DiagMinimalToggle (Eksperimen row). Observer-only (see DiagMinimal in PcmSessionControls.kt).
    private val diagMinimalPort = object : com.yourapp.yamahaarranger.audio.DiagMinimal.Port {
        override fun playing() = arrangerBrain.state.value.isPlaying || uiState.value.isPlaying
        override fun paMode() = audioEngine.paDiagnosticMode()
        override fun setPaMode(mode: Int) = audioEngine.setPaDiagnosticMode(mode)
        override fun pbProbes() = audioEngine.pbProbesEnabled()
        override fun setPbProbes(enabled: Boolean) = audioEngine.setPbProbesEnabled(enabled)
        override fun shadow() = com.yourapp.yamahaarranger.arranger.DrumKitShadowRuntime.enabled
        override fun setShadow(enabled: Boolean) = com.yourapp.yamahaarranger.arranger.DrumKitShadowRuntime.setEnabled(enabled)
        override fun setNative(enabled: Boolean) = audioEngine.setDiagMinimalNative(enabled)
        override fun nativeOn() = audioEngine.diagMinimalNative()
    }
    fun setDiagMinimal(on: Boolean): Boolean = com.yourapp.yamahaarranger.audio.DiagMinimal.set(on, diagMinimalPort)
    fun diagMinimalLabel(): String = com.yourapp.yamahaarranger.audio.DiagMinimal.status(diagMinimalPort)
    fun toggleDiagMinimal(): Boolean = setDiagMinimal(!com.yourapp.yamahaarranger.audio.DiagMinimal.on)
    fun r22ShadowEnabled(): Boolean = com.yourapp.yamahaarranger.arranger.DrumKitShadowRuntime.enabled
    // CLEAN UI: without diagnostic buttons the minimal diagnostic setup is the startup state (P-A OPTIMIZED, P-B0.1 OFF,
    // R2-2 shadow observe OFF, native observer gates ON). Observer-only: host-proven identical events, MIDI OUT and PCM.
    init { if (!DiagUi.VISIBLE) setDiagMinimal(true) }
    fun drumABResolved():Boolean = audioEngine.drumABResolved
    fun setDrumABMode(resolved:Boolean):Boolean = !uiState.value.isPlaying && arrangerBrain.setDrumABMode(resolved)
    fun markPcmSession(): Long {
        if (uiState.value.isPlaying) return 0
        val id = audioEngine.markPcmSession()
        if (id > 0) pcmSessionUiMark = "PCM_SESSION_UI id=$id markTransport=STOP markSection=${uiState.value.activeSection}"
        return id
    }

    suspend fun drumKitAuditReport(): String {
        val style = drumAuditStyle ?: return "counters=process_lifetime; use PCM_SESSION for per-test deltas\n" +
            audioEngine.pcmSessionReport() + pcmSessionUiMark + "\nDRUM KIT AUDIT unavailable: load a style first\n"
        return withContext(Dispatchers.Default) {
            buildString {
                appendLine("counters=process_lifetime; use PCM_SESSION for per-test deltas")
                appendLine(audioEngine.pcmSessionReport())
                appendLine(pcmSessionUiMark)
                appendLine(audioEngine.drumABReport())
                appendLine(com.yourapp.yamahaarranger.arranger.DrumKitShadowRuntime.report())
                appendLine(arrangerBrain.partPresenceReport(style))
                appendLine(arrangerBrain.chordDiagnosticReport())
                appendLine(audioEngine.chordDiagnosticReport())
                val nativeFidelitySnapshot = audioEngine.noteZoneReport()
                appendLine(nativeFidelitySnapshot)
                if (!uiState.value.isPlaying) appendLine(com.yourapp.yamahaarranger.arranger.StyleFidelityReport.export(
                    style, uiState.value.activeSection, nativeFidelitySnapshot))
                else appendLine("STYLE FIDELITY U0 unavailable: STOP before diagnostic export")
                appendLine("=== ALL LOADED DEDICATED DRUM KITS / STYLE SECTION COVERAGE ===")
                val profiles = style.sections.keys.sorted().map { sectionName ->
                    com.yourapp.yamahaarranger.arranger.DrumStyleAuditProfile.from(style, sectionName)
                }
                val mainD = com.yourapp.yamahaarranger.arranger.DrumStyleAuditProfile.from(style)
                appendLine("=== MAIND BASELINE (one raw section) ===")
                appendLine(mainD.header)
                if (mainD.histogram.isNotEmpty()) appendLine(audioEngine.drumKitCoverage(mainD.histogram))
                appendLine("=== ALL STYLE SECTIONS (each once; source keys/velocities, not PCM) ===")
                profiles.forEach { appendLine(it.header) }
                if (profiles.any { it.header.contains("ambiguous") }) {
                    appendLine("ALL SECTION AUDIT unavailable: ambiguous rhythm routing; no invented union")
                } else {
                    val allBins = profiles.flatMap { it.histogram.toList() }.toIntArray()
                    appendLine(audioEngine.drumKitCoverage(allBins))
                }
            }
        }
    }

    fun onStyleFilePicked(uri: Uri) {
        val request = audioEngine.readiness.beginStyle()
        viewModelScope.launch {
            var committed = false
            try {
                val bytes = withContext(Dispatchers.IO) { contentResolver.readBytes(uri) }
                if (bytes == null) { DebugLog.add("❌ Cannot read style"); return@launch }
                // Prefer the actual URI/path filename. Some Android providers expose
                // a generic name such as "style.sty", which loses the real style name.
                val uriFileName = uri.path?.let { path ->
                    path.substringAfterLast('/').takeIf { it.isNotBlank() }
                }
                val fileName = uriFileName ?: contentResolver.fileName(uri) ?: "style.sty"
                val parsed = withContext(Dispatchers.Default) { styleRepository.loadStyle(fileName, bytes) }
                if (parsed == null) { DebugLog.add("❌ Parse fail: $fileName"); return@launch }
                audioEngine.readiness.operations.withLock {
                    if (!audioEngine.readiness.current(request)) return@withLock
                    // R22 preparation: read-only metadata, completed before any playback.
                    try { com.yourapp.yamahaarranger.arranger.DrumKitShadowRuntime.prepare(parsed,bytes,contentResolver.r22CatalogInput()) }
                    catch(error:Exception) { DebugLog.add("R22 metadata unavailable: ${error.javaClass.simpleName}") }
                    drumAuditStyle = parsed
                    arrangerBrain.loadStyle(parsed)
                    liveSectionInventoryState.value = LiveSectionInventory.from(parsed) // LIVE V3: read-only metadata
                    _voiceAssignments.value = voiceSlotsFromStyle(parsed)
                    // CPV: restore this style's saved manual voices (pins were cleared by loadStyle).
                    currentStyleSha = com.yourapp.yamahaarranger.style.StyleOverrideStore.sha256(bytes)
                    currentStyleFileName = fileName
                    val saved = withContext(Dispatchers.IO) { overrideStore.read(currentStyleSha!!) }
                    currentOverrides = saved.record
                    savedOverrides = saved.record
                    overridesWritable = saved.writable
                    DebugLog.add("CPV overrides style=$fileName status=${saved.status} entries=${saved.record?.overrides?.size ?: 0}")
                    // PSR-E343 AUTO (MIDI OUT only): plan before the first Program Change of this Style reaches MIDI OUT.
                    try { e343OutLoadStyle(parsed, currentStyleSha!!) } catch (e: Exception) { DebugLog.add("E343 OUT plan failed: ${e.javaClass.simpleName}") }
                    // Off the main thread: pinning presets is native work, and this block holds the engine operation lock.
                    val restoreStarted = System.nanoTime()
                    DebugLog.add("STYLE LOAD stage=restoreOverrides begin thread=${Thread.currentThread().name}")
                    withContext(Dispatchers.Default) { restoreStyleOverrides() }
                    DebugLog.add("STYLE LOAD stage=restoreOverrides end ms=${(System.nanoTime() - restoreStarted) / 1_000_000}")
                    // Register destinations before publishing READY; the first note must not race a UI collector.
                    midiInputManager.setMixerStyleChannels(_voiceAssignments.value.map { it.channel }.toSet())
                    syncMixerMidiMute()
                    _styleName.value = fileName
                    DebugLog.add("🎼 Mixer channels from style: ${_voiceAssignments.value.map { "${it.channel}:${it.sf2Name}@${it.bank}/${it.program}" }.joinToString()}")
                    DebugLog.add("✅ Loaded: $fileName")
                    audioEngine.readiness.finishStyle(request, parsed.sections.keys, parsed)
                    committed = true
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) { DebugLog.add("❌ Style load failed: ${error.javaClass.simpleName}")
            } finally { if (!committed) audioEngine.readiness.finishStyle(request, null) }
        }
    }

    /**
     * CPV font stack: Colombo GM/GS2 primary, Tyros 4 fallback, no Prime and no
     * dedicated drum SF2. Returns false when neither Colombo nor Tyros exists.
     */
    private suspend fun loadCpvStack(files: List<Pair<Uri, String>>, request: ReadyToPlayGate.Request): Boolean {
        val plan = com.yourapp.yamahaarranger.audio.SoundFontRolePlanner.plan(files) { it.second }
        val primary = plan.primary ?: return false
        DebugLog.add("🎯 CPV SF2 plan: PRIMARY='${primary.second}' FALLBACK='${plan.fallback?.second ?: "-"}' " +
            "notAutoLoaded=${plan.excluded.joinToString { it.second }}")
        val primaryCache = withContext(Dispatchers.IO) {
            contentResolver.copySoundFontToCache(primary.first, primary.second, "ready-${request.generation}")
        }
        val fallbackCache = plan.fallback?.let { f -> withContext(Dispatchers.IO) {
            contentResolver.copySoundFontToCache(f.first, f.second, "ready-${request.generation}")
        } }
        if (primaryCache == null) { DebugLog.add("❌ CPV SF2 cache failed"); _soundFontName.value = "Load failed"; return true }
        // Every other .sf2 in the folder (SX Prime Melody/Drum, custom) may join as manual-only within a count and size budget.
        val managed = com.yourapp.yamahaarranger.audio.ManagedSf2Policy.plan(files.map { f ->
            com.yourapp.yamahaarranger.audio.ManagedSf2Policy.Candidate(f, f.second, f.first.path?.let { java.io.File(Uri.decode(it)).length() } ?: 0L)
        })
        managed.skipped.forEach { DebugLog.add("⚠️ SF2 not attached: ${it.candidate.name} (${it.reason})") }
        _sf2Attachments.value = managed.manual.map { it.name to "ATTACHED (manual-only)" } + managed.skipped.map { it.candidate.name to "NOT ATTACHED: ${it.reason}" }
        val manualCaches = managed.manual.mapNotNull { c -> withContext(Dispatchers.IO) { contentResolver.copySoundFontToCache(c.item.first, c.item.second, "ready-${request.generation}") } }
        val ok = withContext(Dispatchers.Default) {
            audioEngine.loadColomboPrimaryStack(primaryCache.absolutePath, fallbackCache?.absolutePath, request, manualCaches.map { it.absolutePath })
        }
        // Stale copies of earlier loads (each holds the SF2 plus its normalised twin) are deleted once this stack is live.
        if (ok) withContext(Dispatchers.IO) { contentResolver.deleteOldSoundFontCaches("ready-${request.generation}") }
        fontRequestSucceeded = ok
        _soundFontName.value = if (ok) primary.second + (plan.fallback?.let { " + " + it.second } ?: "") + managed.manual.joinToString("") { " + " + it.name + " (manual)" } else "Load failed"
        if (ok) withContext(Dispatchers.Default) { reapplyStyleVoicePins() }
        return true
    }

    private suspend fun autoLoadSoundFont(request: ReadyToPlayGate.Request) {
        val files = withContext(Dispatchers.IO) { contentResolver.listSoundFonts() }
        if (files.isEmpty()) {
            DebugLog.add("📂 SF2 folder ready: /storage/emulated/0/YamahaArranger/SF2")
            return
        }
        if (loadCpvStack(files, request)) return
        // No Colombo/Tyros: Prime Melodi/Drum and other SF2 files are never auto-loaded.
        DebugLog.add("❌ CPV: Colombo/Tyros SF2 not found; Prime Melodi/Drum are not loaded automatically")
        _soundFontName.value = "Colombo/Tyros SF2 not found"
    }

    private suspend fun loadSoundFontUri(uri: Uri, displayName: String, role: String? = null, replaceAll: Boolean = false, request: ReadyToPlayGate.Request) {
        val cached = withContext(Dispatchers.IO) {
            contentResolver.copySoundFontToCache(uri, displayName, "ready-${request.generation}")
        }
        if (cached == null) {
            DebugLog.add("❌ SF2 cache failed: $displayName")
            return
        }
        val ok = withContext(Dispatchers.Default) {
            if (!audioEngine.readiness.current(request)) return@withContext false
            if (replaceAll) audioEngine.unloadSoundFont()
            when (role) {
                "DRUM" -> audioEngine.loadDrumSoundFont(cached.absolutePath, request)
                "MELODY" -> audioEngine.loadMelodySoundFont(cached.absolutePath, request)
                else -> audioEngine.loadSingleSoundFont(cached.absolutePath, request)
            }
        }
        fontRequestSucceeded = ok
        _soundFontName.value = if (ok) displayName else "Load failed"
        // Do not enumerate every preset immediately after loading a large SF2.
        // Native preset iteration can be expensive and, on some Android builds,
        // can kill the process before the UI can record a log. Presets will be
        // loaded lazily by the explicit refresh/preset UI path.
        DebugLog.add(if (ok) "✅ SF2 loaded: $displayName (preset scan deferred)" else "❌ SF2 load failed: $displayName")
    }

    fun refreshStyleList() {
        viewModelScope.launch(Dispatchers.IO) {
            _styleFolders.value = contentResolver.listStyleFolders()
            // Style Select is folder-first. Keep the file list empty until a
            // folder is explicitly selected, avoiding a refresh race that can
            // overwrite the selected folder's files with the root file list.
            _styleFiles.value = contentResolver.listAllStylesInFolders()
            DebugLog.add("🎼 Style folders found: " + _styleFolders.value.size + " all styles=" + _styleFiles.value.size)
        }
    }

    fun refreshStylesInFolder(folderUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _styleFiles.value = contentResolver.listStylesInFolder(folderUri)
            DebugLog.add("🎼 Styles in folder: " + _styleFiles.value.size)
        }
    }

    fun refreshSoundFontList() {
        viewModelScope.launch(Dispatchers.IO) {
            val files = contentResolver.listSoundFonts()
            _availableSoundFonts.value = files
            _sf2ScanInProgress.value = true
            try {
                val reports = buildList {
                    files.forEachIndexed { index, (uri, name) ->
                        try {
                            val size = uri.path?.let { File(it).length() } ?: -1L
                            val report = contentResolver.openInputStream(uri)?.use { input ->
                                SoundFontInspector.inspect(input, name, size)
                            }
                            if (report != null) {
                                add(report)
                                DebugLog.add(
                                    "🔎 SF2 INSPECT ${index + 1}/${files.size}: $name " +
                                        "valid=${report.validSf2} presets=${report.presets.size}"
                                )
                            } else {
                                DebugLog.add("❌ SF2 INSPECT: cannot open $name")
                            }
                        } catch (t: Throwable) {
                            DebugLog.add("❌ SF2 INSPECT failed: $name ${t.javaClass.simpleName}: ${t.message}")
                        }
                    }
                }
                _sf2Reports.value = reports
            } finally {
                _sf2ScanInProgress.value = false
            }
            _sf2Presets.value = audioEngine.loadedSoundFontPresets()
            DebugLog.add(
                "📂 SF2 found=${files.size} inspected=${_sf2Reports.value.size} " +
                    "loadedPresets=${_sf2Presets.value.size}"
            )
        }
    }

    fun selectSoundFont(uri: Uri, name: String) {
        launchFontRequest { request ->
            fontRequestSucceeded = false
            DebugLog.add("🔄 Selecting SF2: $name")

            // The SF2 Manager lists individual files, but when the managed
            // folder contains a MELODY + DRUM pair they must remain loaded
            // simultaneously. The old code called loadSoundFontUri() with
            // role=null here, which invokes loadSingleSoundFont() and replaces
            // both roles with the selected file. That made selecting the drum
            // font remove the melody font, and vice versa.
            val files = withContext(Dispatchers.IO) { contentResolver.listSoundFonts() }
            // CPV: the managed folder always loads as Colombo primary + Tyros fallback.
            if (loadCpvStack(files, request)) return@launchFontRequest
            DebugLog.add("❌ CPV: Colombo/Tyros SF2 not found; Prime Melodi/Drum are not loaded automatically")
            _soundFontName.value = "Colombo/Tyros SF2 not found"
        }
    }

    fun onSoundFontFilePicked(uri: Uri) {
        launchFontRequest { request ->
            fontRequestSucceeded = false
            DebugLog.add("📂 SF2 picker…")
            val sourceName = contentResolver.fileName(uri) ?: "font.sf2"
            val safeName = sourceName.substringAfterLast('/').ifBlank { "font.sf2" }
                .let { if (it.lowercase().endsWith(".sf2")) it else "$it.sf2" }

            // If the picker already returned a file from our managed SF2 folder,
            // do NOT copy it again. Re-importing such a URI used to create
            // MELODY (1), (2), … duplicates and could even delete the source
            // before copying because saveSoundFont replaces an existing name.
            val alreadyStored = withContext(Dispatchers.IO) {
                contentResolver.isSoundFontInManagedFolder(uri)
            }
            val storedUri = if (alreadyStored) {
                DebugLog.add("📂 SF2 already in managed folder; no copy needed")
                uri
            } else {
                withContext(Dispatchers.IO) {
                    contentResolver.saveSoundFont(uri, safeName)
                }
            }
            if (storedUri == null) {
                DebugLog.add("❌ Could not store SF2 in /storage/emulated/0/YamahaArranger/SF2")
                return@launchFontRequest
            }
            DebugLog.add(if (alreadyStored) {
                "📂 Using existing SF2: /storage/emulated/0/YamahaArranger/SF2/$safeName"
            } else {
                "📂 SF2 stored: /storage/emulated/0/YamahaArranger/SF2/$safeName"
            })
            DebugLog.add("🔄 Loading SF2 directly…")
            loadSoundFontUri(storedUri, safeName, request = request)
        }
    }

    companion object {
        private val SECTION_BUTTON_MAP = mapOf(
            "Intro 1" to ArrangerSection.IntroA, "Intro 2" to ArrangerSection.IntroB, "Intro 3" to ArrangerSection.IntroC,
            "Main A" to ArrangerSection.MainA, "Main B" to ArrangerSection.MainB, "Main C" to ArrangerSection.MainC, "Main D" to ArrangerSection.MainD,
            "Fill A" to ArrangerSection.FillAA, "Fill B" to ArrangerSection.FillBB, "Fill C" to ArrangerSection.FillCC, "Fill D" to ArrangerSection.FillDD,
            "Ending 1" to ArrangerSection.EndingA, "Ending 2" to ArrangerSection.EndingB, "Ending 3" to ArrangerSection.EndingC)
        private val MAIN_VARIATIONS = setOf(ArrangerSection.MainA, ArrangerSection.MainB, ArrangerSection.MainC, ArrangerSection.MainD)
        private fun displayLabelFor(section: ArrangerSection): String = SECTION_BUTTON_MAP.entries.firstOrNull { it.value == section }?.key ?: section.name
    }
}
