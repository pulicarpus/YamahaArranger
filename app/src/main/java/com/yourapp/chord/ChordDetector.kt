package com.yourapp.yamahaarranger.chord

/** Chord-detection modes modeled on Yamaha arranger fingering behavior. */
enum class ChordMode { SingleFinger, MultiFinger, Fingered, AiFingered }

enum class ChordQuality(val intervalsFromRoot: List<Int>) {
    MAJOR(listOf(0, 4, 7)),
    MINOR(listOf(0, 3, 7)),
    SUS4(listOf(0, 5, 7)),
    SUS2(listOf(0, 2, 7)),
    DOM7(listOf(0, 4, 7, 10)),
    MIN7(listOf(0, 3, 7, 10)),
    MAJ7(listOf(0, 4, 7, 11)),
    SIX(listOf(0, 4, 7, 9)),
    MIN6(listOf(0, 3, 7, 9)),
    DIM(listOf(0, 3, 6)),
    DIM7(listOf(0, 3, 6, 9)),
    AUG(listOf(0, 4, 8)),
    MIN7_FLAT5(listOf(0, 3, 6, 10)),
    DOM7_FLAT5(listOf(0, 4, 6, 10)),
    SIX9(listOf(0, 2, 4, 7, 9)),
    ADD9(listOf(0, 2, 4, 7)),
    DOM7_SUS4(listOf(0, 5, 7, 10)),
    MIN7_11(listOf(0, 3, 5, 7, 10)),
    POWER5(listOf(0, 7));
}

data class DetectedChord(
    val rootNote: Int,
    val bassNote: Int,
    val quality: ChordQuality,
    val displayName: String = ""
)

/**
 * Chord detector for arranger-style input.
 *
 * Important behavior: Note-off never promotes the remaining held notes into
 * a new chord. The last recognized chord remains active until a new chord is
 * recognized by a subsequent note-on. This prevents finger-lift transitions
 * from producing accidental chords.
 */
class ChordDetector(private val initialMode: ChordMode = ChordMode.MultiFinger) {

    private val heldNotes = LinkedHashSet<Int>()
    private val historyLimit = 10
    private var lastChord: DetectedChord? = null
    private var activeMode = initialMode
    /** AI Fingered: last chord of two or more notes. The first finger of a new chord must not wipe it. */
    private var aiPrevious: DetectedChord? = null
    private val aiHands = AiHands()
    /** Milliseconds; replaced in tests only. */
    internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    init {
        ChordModeController.setMode(initialMode)
    }

    private fun syncMode() {
        val selected = ChordModeController.mode.value
        if (selected != activeMode) {
            activeMode = selected
            reset()
        }
    }

    fun noteOn(midiNote: Int): DetectedChord? {
        syncMode()
        heldNotes.add(midiNote)
        aiHands.pressed(midiNote, clock(), aiPrevious)
        if (heldNotes.size > historyLimit) heldNotes.remove(heldNotes.first())

        val detected = detectOn()
        if (detected != null) lastChord = detected
        if (detected != null && heldNotes.map { it % 12 }.distinct().size > 1) aiPrevious = detected
        return detected
    }

    fun noteOff(midiNote: Int): DetectedChord? {
        syncMode()
        heldNotes.remove(midiNote)
        val leftOver = aiHands.released(midiNote, clock())
        if (leftOver && activeMode == ChordMode.AiFingered) aiAfterRelease()
        // Deliberately return the last recognized chord. Releasing one finger
        // must not cause the remaining transition notes to become a new chord.
        return lastChord
    }

    fun reset() {
        heldNotes.clear()
        lastChord = null
        aiPrevious = null
        aiHands.clear()
    }

    /** Snapshot of notes currently inside the ACMP/chord area. */
    fun heldNotes(): Set<Int> = heldNotes.toSet()

    /** Direct ACMP analysis, useful to UI/debugging and future style logic. */
    fun analyzeAcmp(): AcmpChordAnalyzer.Analysis? = AcmpChordAnalyzer.analyze(heldNotes)

    private fun detectOn(): DetectedChord? = when (activeMode) {
        ChordMode.SingleFinger -> detectSingleFinger()
        ChordMode.MultiFinger -> detectMultiFinger()
        ChordMode.Fingered -> detectFingered()
        ChordMode.AiFingered -> detectAiFingered()
    }

    /** Yamaha-style Single Finger: root, root+black-left=minor,
     * root+white-left=7th, root+both=minor-7th. */
    private fun detectSingleFinger(): DetectedChord {
        val sorted = heldNotes.sorted()
        val root = sorted.minOrNull() ?: return DetectedChord(0, 0, ChordQuality.MAJOR, "C")
        val rootPc = root % 12
        val relative = sorted.drop(1).map { (it - root) % 12 }.toSet()
        val quality = when {
            relative.containsAll(setOf(3, 10)) -> ChordQuality.MIN7
            relative.contains(3) -> ChordQuality.MINOR
            relative.contains(10) -> ChordQuality.DOM7
            else -> ChordQuality.MAJOR
        }
        return DetectedChord(rootPc, rootPc, quality)
    }

    /** Multi Finger: full three-note voicings are required before the
     * accompaniment is retargeted. Single-finger shorthand is handled only
     * when exactly one note is held, but it must not make a two-note transition
     * (such as E+G while building C major) become Em. */
    private fun detectMultiFinger(): DetectedChord? {
        if (heldNotes.size >= 3) {
            val acmp = AcmpChordAnalyzer.analyze(heldNotes)
            if (acmp != null && acmp.confidence >= 0.99f) {
                return DetectedChord(acmp.rootNote, acmp.bassNote, acmp.quality, acmp.displayName)
            }
        }
        return null
    }

    private fun detectFingered(): DetectedChord {
        val acmp = AcmpChordAnalyzer.analyze(heldNotes)
        if (acmp != null && acmp.confidence >= 0.99f) {
            return DetectedChord(acmp.rootNote, acmp.bassNote, acmp.quality, acmp.displayName)
        }
        return detectFingeredOrNull() ?: fallbackRootChord()
    }

    /**
     * AI Fingered: like Fingered, but one or two notes are enough; two notes look at the previous chord on the same root.
     * Rules: Yamaha's fingering tables, see diagnostics/AI_FINGERED_RESEARCH.md. The lowest note is always the bass.
     * null = not a chord, the previous one stays.
     */
    private fun detectAiFingered(): DetectedChord? {
        val bass = (heldNotes.minOrNull() ?: return null) % 12
        val pcs = heldNotes.map { it % 12 }.toSet()
        if (pcs.size == 1) return DetectedChord(bass, bass, ChordQuality.POWER5) // Yamaha "1+8"; nearest type without a third
        if (pcs.size == 2) return aiTwoNotes(bass, pcs.first { it != bass })
        // Same keys, two names (C6 / Am7, Cm7b5 / Ebm6): the chord whose root is the lowest note comes first
        val onBass = pcs.map { (it - bass + 12) % 12 }.toSet()
        ChordQuality.entries.firstOrNull { it.intervalsFromRoot.toSet() == onBass }?.let { return DetectedChord(bass, bass, it) }
        val acmp = AcmpChordAnalyzer.analyze(heldNotes)
        if (acmp != null && acmp.confidence >= 0.99f) {
            // Yamaha: a minor sixth exists in root position only; its inversions are the half-diminished chord
            if (acmp.quality == ChordQuality.MIN6) return DetectedChord((acmp.rootNote + 9) % 12, bass, ChordQuality.MIN7_FLAT5)
            return DetectedChord(acmp.rootNote, acmp.bassNote, acmp.quality, acmp.displayName)
        }
        return aiOmittedTone(bass, pcs) ?: detectFingeredOrNull()
    }

    /**
     * AI Fingered, connected playing: the new chord is struck while keys of the old one are still down, so at first both are read as one chord (C to Am = Am7).
     * When such an old key is lifted, the keys that stay down are read again, as if they had been struck after the previous chord.
     * Lifting the hand from a chord changes nothing. See diagnostics/AI_FINGERED_RESEARCH.md, "Connected playing".
     */
    private fun aiAfterRelease() {
        val pcs = heldNotes.map { it % 12 }.toSet()
        if (pcs.size < 2) return
        val mixed = aiPrevious
        aiPrevious = aiHands.chordBeforeStrike
        val chord = detectAiFingered()
        val current = lastChord
        // Root and fifth of the chord that already sounds, e.g. A-E left of A-C-E: the third was only lifted first
        val keep = chord == null || (chord.quality == ChordQuality.POWER5 && current != null && chord.rootNote == current.rootNote && chord.bassNote == current.bassNote)
        if (keep) aiPrevious = mixed else { lastChord = chord; aiPrevious = chord }
    }

    /** AI Fingered: which held keys belong to the chord before the one just struck. */
    private class AiHands {
        private val pressedAt = HashMap<Int, Long>()
        private var lastPress = Long.MIN_VALUE / 2
        private var strikeStart = Long.MIN_VALUE / 2
        private var lastMove = NEVER   // newest old key lifted since that strike
        /** The chord that was active when the newest strike began. */
        var chordBeforeStrike: DetectedChord? = null
            private set

        fun pressed(note: Int, now: Long, chord: DetectedChord?) {
            if (now - lastPress > STRIKE_MS) { strikeStart = now; lastMove = NEVER; chordBeforeStrike = chord }
            lastPress = now
            pressedAt[note] = now
        }

        /** true = an older key lifted shortly after a new strike, i.e. the hand is still moving to the new chord. */
        fun released(note: Int, now: Long): Boolean {
            val at = pressedAt.remove(note) ?: return false
            if (at >= strikeStart || now - lastPress > CHANGE_MS) return false
            if (lastMove != NEVER && now - lastMove > MOVE_GAP_MS) return false   // the old keys are gone; this is the hand leaving the new chord
            lastMove = now
            return true
        }

        fun clear() { pressedAt.clear(); chordBeforeStrike = null; lastPress = Long.MIN_VALUE / 2; strikeStart = Long.MIN_VALUE / 2; lastMove = NEVER }

        private companion object {
            const val STRIKE_MS = 70L    // the fingers of one chord land within this gap of each other
            const val NEVER = Long.MIN_VALUE
            const val MOVE_GAP_MS = 90L  // the old keys are lifted within this gap of each other
            const val CHANGE_MS = 300L   // later than this, lifting a finger is not part of the chord change
        }
    }

    private fun aiTwoNotes(bass: Int, other: Int): DetectedChord {
        val interval = (other - bass + 12) % 12
        val root = if (interval in setOf(1, 2, 5, 8, 9)) other else bass          // the root is the upper note of an inversion
        val before = aiPrevious?.takeIf { it.rootNote == root }?.quality
        val tones = before?.intervalsFromRoot.orEmpty()
        val minor = 3 in tones && 4 !in tones
        val flat5 = 6 in tones && 7 !in tones
        val quality = when (interval) {
            4 -> if (before == ChordQuality.AUG) ChordQuality.AUG else ChordQuality.MAJOR
            8 -> ChordQuality.MAJOR
            3, 9 -> if (minor && flat5) ChordQuality.DIM else ChordQuality.MINOR
            5 -> if (minor) ChordQuality.MINOR else ChordQuality.MAJOR
            7 -> ChordQuality.POWER5
            2, 10 -> when {
                minor && flat5 -> ChordQuality.MIN7_FLAT5
                minor -> ChordQuality.MIN7
                flat5 -> ChordQuality.DOM7_FLAT5
                else -> ChordQuality.DOM7
            }
            1, 11 -> if (minor) ChordQuality.MINOR else ChordQuality.MAJ7        // Yamaha "mM7": this app has no such type
            else -> if (before == ChordQuality.DOM7_FLAT5) ChordQuality.DOM7_FLAT5 else ChordQuality.DIM
        }
        return DetectedChord(root, bass, quality)
    }

    /** Chords whose fifth (or third) Yamaha allows to be left out, with or without a ninth. */
    private fun aiOmittedTone(bass: Int, pcs: Set<Int>): DetectedChord? {
        for (root in listOf(bass) + (pcs - bass).sorted()) {
            val rel = pcs.map { (it - root + 12) % 12 }.toSet() - 0
            val core = rel - setOf(2, 7)
            val quality = when {
                core == setOf(4, 10) || rel == setOf(7, 10) -> ChordQuality.DOM7
                core == setOf(3, 10) && (bass - root + 12) % 12 != 3 -> ChordQuality.MIN7
                core == setOf(4, 11) || rel == setOf(7, 11) -> ChordQuality.MAJ7
                core == setOf(3, 11) -> ChordQuality.MINOR
                rel == setOf(7, 9) && root == bass -> ChordQuality.SIX
                rel == setOf(2, 4, 9) && root == bass -> ChordQuality.SIX9
                else -> null
            }
            if (quality != null) return DetectedChord(root, bass, quality)
        }
        return null
    }

    /** Legacy exact matcher kept as a fallback for ambiguous voicings. */
    private fun detectFingeredOrNull(): DetectedChord? {
        val pitchClasses = heldNotes.map { it % 12 }.toSet()
        if (pitchClasses.isEmpty()) return null

        var best: DetectedChord? = null
        var bestScore = Int.MIN_VALUE

        for (rootCandidate in pitchClasses) {
            for (quality in ChordQuality.entries) {
                val template = quality.intervalsFromRoot.map { (rootCandidate + it) % 12 }.toSet()
                val matched = template.intersect(pitchClasses).size
                val extras = pitchClasses.size - matched
                val score = matched * 10 - extras
                if (matched == template.size && score > bestScore) {
                    bestScore = score
                    best = DetectedChord(rootCandidate, heldNotes.min() % 12, quality)
                }
            }
        }
        return best
    }

    private fun fallbackRootChord(): DetectedChord {
        val root = heldNotes.minOrNull()?.rem(12) ?: lastChord?.rootNote ?: 0
        return DetectedChord(root, root, ChordQuality.MAJOR)
    }
}
