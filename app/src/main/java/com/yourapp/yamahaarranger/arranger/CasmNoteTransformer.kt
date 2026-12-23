package com.yourapp.yamahaarranger.arranger

import com.yourapp.yamahaarranger.chord.ChordMode
import com.yourapp.yamahaarranger.chord.ChordModeController
import com.yourapp.yamahaarranger.chord.ChordQuality
import com.yourapp.yamahaarranger.chord.DetectedChord
import com.yourapp.yamahaarranger.style.CasmPolicyModel

/** Yamaha SFF2 CASM note conversion. */
object CasmNoteTransformer {

    fun transform(note: Int, chord: DetectedChord, policy: CasmPolicyModel): Int? {
        if (note !in 0..127) return null
        if (policy.noteLimitLow > policy.noteLimitHigh) return null

        val sourceRoot = policy.sourceChordRoot.coerceIn(0, 11)
        val targetRoot = chord.rootNote.coerceIn(0, 11)
        val rootDelta = targetRoot - sourceRoot
        val ntr = policy.ntr and 0x7f
        val ntt = policy.ntt and 0x7f
        if (ntt and SFF2 != 0) return sff2(note, chord, policy, sourceRoot, targetRoot, ntr, ntt and 0x3f)
        if (ntt != 3 && policy.destinationChannel == 10 && slashBass(chord, policy, targetRoot)) return transform(note, chord, policy.copy(ntt = 3))

        // Root Trans is a direct source-root -> play-root transposition.
        // Do not force the interval into +/-6 semitones: Yamaha applies the
        // octave decision afterwards through HIGH KEY.
        val base = when (ntr) {
            0 -> note + rootDelta
            1 -> note
            2 -> guitarFallback(note, chord, sourceRoot)
            3 -> note
            else -> note + rootDelta
        }

        val converted = when (ntt) {
            0 -> base
            1 -> melody(base, note, chord, sourceRoot, ntr)
            2 -> chordal(base, note, chord, sourceRoot, ntr)
            3 -> bass(base, note, chord, policy.bassOn, ntr)
            4 -> melodicMinor(base, chord, sourceRoot)
            5 -> harmonicMinor(base, chord, sourceRoot)
            else -> base
        }

        // Yamaha HIGH KEY changes the octave of the entire converted note when
        // the chord root crosses the configured upper root limit. It must not
        // be applied independently to each note's pitch class.
        val highKeyAdjusted = applyHighKey(converted, targetRoot, policy.highKey, ntr)

        // Yamaha NOTE LIMIT does not mute notes outside the range. It moves
        // them by octaves to the nearest octave that fits the configured range.
        return applyNoteLimit(highKeyAdjusted, policy.noteLimitLow, policy.noteLimitHigh)
    }

    // SFF2 RULES BEGIN (diagnostics/SX920_STYLE_SUPPORT.md). Used only for policies that carry the SFF2 mark set at load; SFF1 Styles use slashBass only.
    /** Internal mark in CasmPolicyModel.ntt: this policy came from an SFF2 (Ctb2) table, where the NTT numbers differ from SFF1. */
    const val SFF2 = 0x40
    private val MINOR_SOURCE = 8..18   // Yamaha source chord types: minor, min6, min7 ... dim7

    private fun sff2(note: Int, chord: DetectedChord, policy: CasmPolicyModel, sourceRoot: Int, targetRoot: Int, ntr: Int, table: Int): Int? {
        val onBass = slashBass(chord, policy, targetRoot)
        val base = if (ntr == 1) note else note + targetRoot - sourceRoot
        val converted = when {
            ntr == 2 -> guitar(note, chord, sourceRoot, onBass)
            onBass && policy.destinationChannel == 10 -> nearestPitch(base, chord.bassNote.coerceIn(0, 11))   // other parts also play chords here: one note for all would be wrong
            table == 0 -> base
            table == 2 -> chordal(base, note, chord, sourceRoot, ntr)
            else -> {
                val degree = floorMod(note - sourceRoot, 12)
                val shift = if (table == 1) melodyShift(degree, chord, policy.sourceChordType) else minorShift(degree, chord, policy.sourceChordType, table)
                if (ntr == 1) nearestPitch(note, floorMod(targetRoot + degree + shift, 12)) else base + shift
            }
        }
        return applyNoteLimit(applyHighKey(converted, targetRoot, policy.highKey, ntr), policy.noteLimitLow, policy.noteLimitHigh)
    }

    /** Bass On follows a slash chord in AI Fingered only (SFF1 and SFF2): the other modes also report the lowest key of an ordinary inversion. */
    private fun slashBass(chord: DetectedChord, policy: CasmPolicyModel, targetRoot: Int) =
        policy.bassOn && chord.bassNote.coerceIn(0, 11) != targetRoot && ChordModeController.mode.value == ChordMode.AiFingered

    /** Melody: third, fifth and seventh of the source chord become those of the played chord; every other degree keeps its interval. */
    private fun melodyShift(degree: Int, chord: DetectedChord, sourceType: Int): Int {
        val tones = chord.quality.intervalsFromRoot
        val third = if (sourceType in MINOR_SOURCE) 3 else 4
        val target = when (degree) {
            third -> tones.firstOrNull { it == 3 || it == 4 } ?: tones.firstOrNull { it == 5 || it == 2 } ?: 0
            7 -> tones.firstOrNull { it in 6..8 } ?: 7
            10, 11 -> tones.firstOrNull { it == 10 || it == 11 } ?: tones.firstOrNull { it == 9 } ?: degree
            else -> degree
        }
        return target - degree
    }

    /** 3 melodic minor, 5 harmonic minor, 7 natural minor, 9 Dorian: major to minor lowers these degrees, minor to major raises them. Even numbers also move the fifth. */
    private fun minorShift(degree: Int, chord: DetectedChord, sourceType: Int, table: Int): Int {
        val tones = chord.quality.intervalsFromRoot
        if (table % 2 == 0 && degree == 7) return (tones.firstOrNull { it in 6..8 } ?: 7) - 7
        val targetMinor = 3 in tones
        if ((sourceType in MINOR_SOURCE) == targetMinor) return 0
        val moving = when (table) { 3, 4 -> THIRD; 5, 6 -> THIRD_SIXTH; 7, 8 -> THIRD_SIXTH_SEVENTH; 9, 10 -> THIRD_SEVENTH; else -> return 0 }
        return if (targetMinor) (if (degree in moving) -1 else 0) else if (degree + 1 in moving) 1 else 0
    }
    private val THIRD = setOf(4); private val THIRD_SIXTH = setOf(4, 9); private val THIRD_SIXTH_SEVENTH = setOf(4, 9, 11); private val THIRD_SEVENTH = setOf(4, 11)

    /** Guitar: source keys are strings, not pitches. C = bass string, F G A B = four strings that get four different, ascending chord notes. */
    private fun guitar(note: Int, chord: DetectedChord, sourceRoot: Int, onBass: Boolean): Int {
        val key = floorMod(note - sourceRoot, 12); val octave = note - key
        val string = when (key) { 0 -> -1; 5 -> 0; 7 -> 1; 9 -> 2; 11 -> 3; else -> return guitarFallback(note, chord, sourceRoot) }
        val chordTones = chord.quality.intervalsFromRoot.map { floorMod(chord.rootNote + it, 12) }
        val pitches = (octave - 12..octave + 31).filter { it in 0..127 && it % 12 in chordTones }
        var first = -1; var bestDistance = Int.MAX_VALUE
        for (i in 0..pitches.size - 4) {
            val distance = kotlin.math.abs(pitches[i] + pitches[i + 1] + pitches[i + 2] + pitches[i + 3] - 4 * (octave + 9))
            if (distance < bestDistance) { first = i; bestDistance = distance }
        }
        if (first < 0) return guitarFallback(note, chord, sourceRoot)
        if (string >= 0) return pitches[first + string]
        val bass = nearestPitch(octave - 4, (if (onBass) chord.bassNote else chord.rootNote).coerceIn(0, 11))
        return if (bass >= pitches[first]) bass - 12 else bass
    }
    // SFF2 RULES END

    private fun chordal(
        base: Int,
        original: Int,
        chord: DetectedChord,
        sourceRoot: Int,
        ntr: Int
    ): Int {
        val intervals = chord.quality.intervalsFromRoot
        if (intervals.isEmpty()) return base

        /*
         * Yamaha documents ROOT FIXED as keeping each chord note as close as
         * possible to its previous range. The canonical example is:
         *
         *   C3-E3-G3  ->  C3-F3-A3
         *
         * when C major changes to F major. That is not a fixed "root/third/
         * fifth" role table: it is a nearest-voicing operation.
         *
         * The old implementation hard-coded 3rd/5th/7th roles. That breaks
         * real source chords such as LoveSong's C-min7(11): source intervals
         * 5/10/3 could collapse onto the same target chord tone. For CHORD
         * NTT we therefore select the nearest target chord pitch-class for the
         * actual source pitch, preserving its octave whenever possible.
         *
         * For ROOT TRANS, base already contains the root transposition; using
         * the original pitch here would undo the root movement. For ROOT FIXED,
         * original is the correct reference because Yamaha keeps the previous
         * voicing range.
         */
        val reference = if (ntr == 1) original else base
        val targetPitches = intervals.map { floorMod(chord.rootNote + it, 12) }
        val targetPc = nearestPitchClass(reference, targetPitches)
        return nearestPitch(reference, targetPc)
    }

    private fun nearestPitchClass(reference: Int, pitchClasses: List<Int>): Int {
        var bestPc = pitchClasses.firstOrNull()?.coerceIn(0, 11) ?: 0
        var bestDistance = Int.MAX_VALUE

        for (pc in pitchClasses.distinct()) {
            val d = circularDistance(reference % 12, pc)
            if (d < bestDistance) {
                bestDistance = d
                bestPc = pc
            } else if (d == bestDistance) {
                // Stable tie-break: prefer the target pitch above the source
                // when both directions are equally close.
                val up = floorMod(pc - (reference % 12), 12)
                val bestUp = floorMod(bestPc - (reference % 12), 12)
                if (up < bestUp) bestPc = pc
            }
        }
        return bestPc
    }

    /**
     * Yamaha MELODY NTT is not BYPASS. In particular, LoveSong's real
     * strg48 table is NTR=ROOT FIXED + NTT=MELODY, so leaving NTT=1 as
     * "base" makes its C5/C6 source notes stay on C forever.
     *
     * MELODY preserves the source note's scale-degree relationship to the
     * source root, then ROOT FIXED chooses the nearest octave around the
     * previous pitch. For ROOT TRANS the root movement is already represented
     * by base, so we simply keep that result.
     */
    private fun melody(
        base: Int,
        original: Int,
        chord: DetectedChord,
        sourceRoot: Int,
        ntr: Int
    ): Int {
        if (ntr != 1) return base

        // Preserve the source note's interval from the source root, but move
        // that interval onto the played chord root. ROOT FIXED then keeps the
        // resulting melody note in the octave closest to its previous pitch.
        val sourceInterval = floorMod(original - sourceRoot, 12)
        val targetPc = floorMod(chord.rootNote + sourceInterval, 12)
        return nearestPitch(original, targetPc)
    }

    private fun bass(
        base: Int,
        original: Int,
        chord: DetectedChord,
        bassOn: Boolean,
        ntr: Int
    ): Int {
        if (!bassOn) return base
        val targetPc = chord.bassNote.coerceIn(0, 11)
        return nearestPitch(if (ntr == 1) original else base, targetPc)
    }

    private fun melodicMinor(note: Int, chord: DetectedChord, sourceRoot: Int): Int {
        val targetMinor = chord.quality == ChordQuality.MINOR ||
            chord.quality == ChordQuality.MIN6 || chord.quality == ChordQuality.MIN7
        if (!targetMinor) return note
        val sourceRelative = floorMod(note - sourceRoot, 12)
        return if (sourceRelative == 4) note - 1 else note
    }

    private fun harmonicMinor(note: Int, chord: DetectedChord, sourceRoot: Int): Int {
        val targetMinor = chord.quality == ChordQuality.MINOR ||
            chord.quality == ChordQuality.MIN6 || chord.quality == ChordQuality.MIN7
        if (!targetMinor) return note
        val sourceRelative = floorMod(note - sourceRoot, 12)
        return when (sourceRelative) {
            4, 9 -> note - 1
            else -> note
        }
    }

    private fun guitarFallback(note: Int, chord: DetectedChord, sourceRoot: Int): Int {
        val sourceInterval = floorMod(note - sourceRoot, 12)
        val intervals = chord.quality.intervalsFromRoot
        val targetInterval = intervals.minByOrNull {
            circularDistance(sourceInterval, it % 12)
        } ?: 0
        return nearestPitch(note, floorMod(chord.rootNote + targetInterval, 12))
    }

    private fun applyHighKey(note: Int, targetRoot: Int, highKey: Int, ntr: Int): Int {
        if (ntr != 0 || highKey !in 0..11) return note
        return if (targetRoot > highKey) note - 12 else note
    }

    private fun applyNoteLimit(note: Int, low: Int, high: Int): Int? {
        if (low > high || low !in 0..127 || high !in 0..127) return null
        var result = note
        var guard = 0
        while (result < low && result + 12 <= 127 && guard++ < 16) result += 12
        while (result > high && result - 12 >= 0 && guard++ < 32) result -= 12
        if (result < low || result > high) return null
        return result.coerceIn(0, 127)
    }

    private fun nearestPitch(reference: Int, pitchClass: Int): Int {
        var best = pitchClass
        var bestDistance = Int.MAX_VALUE
        for (octave in -1..10) {
            val candidate = pitchClass + octave * 12
            if (candidate !in 0..127) continue
            val distance = kotlin.math.abs(candidate - reference)
            if (distance < bestDistance) {
                best = candidate
                bestDistance = distance
            }
        }
        return best
    }

    private fun circularDistance(a: Int, b: Int): Int {
        val d = kotlin.math.abs(a - b) % 12
        return minOf(d, 12 - d)
    }

    private fun floorMod(value: Int, mod: Int): Int = ((value % mod) + mod) % mod
}
