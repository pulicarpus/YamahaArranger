package com.yourapp.yamahaarranger.megavoice

import com.yourapp.yamahaarranger.style.ParsedStyle
import com.yourapp.yamahaarranger.style.StyleNoteEvent
import com.yourapp.yamahaarranger.style.StylePartModel

/**
 * Makes the Yamaha "Mega Voice" and panel voices of newer Styles (PSR-S900 and later, PSR-SX, Genos) playable on ordinary voices: a GM SoundFont or a
 * PSR-E343. Runs ONCE when a Style is loaded, on the parsed copy; the Style file, timing, CASM rules and drums (destinations 8/9) are not touched.
 *
 * What it changes, and the evidence (diagnostics/SX920_STYLE_SUPPORT.md):
 *  1. Bank MSB 8: the program number is not a GM number (8/x/4 is a clean guitar, GM 4 a honky-tonk piano). Rewritten to bank 0 with the GM program (LSB 112, the standard panel bank).
 *  2. Mega Voice (MSB 8, LSB below 32): velocity selects a playing technique, not loudness (Yamaha Data List "Mega Voice Map"). Rewritten to an ordinary loudness.
 *  3. Mega Voice guitars and basses, trumpet, saxophone: keys from C6 (note 96) up are strum, fret, valve and breath noises, not pitches. Removed.
 *  4. Bank MSB 104 with a CASM name that names no instrument ("Harp", "Banjo"): the program is the GM category; rewritten to 0/112/<same program>.
 * The loudness numbers in [loudness] are this app's own choice; Yamaha publishes the zones, not a conversion.
 */
object MegaVoicePreparation {
    private const val PANEL_LSB = 112
    const val FIRST_NOISE_NOTE = 96
    private const val MEGA_MSB = 8
    private const val PANEL_MSB = 104

    /** How a Mega Voice reads velocity. PLAIN = ordinary loudness, or zones Yamaha has not published for it. */
    enum class Zones { GUITAR, DRIVE_GUITAR, BASS, PICK_BASS, FRETLESS, STRINGS, BRASS, TRUMPET, SAX, PLAIN }

    data class Report(val voices: Int, val velocities: Int, val noiseNotes: Int) { val changed: Boolean get() = voices + velocities + noiseNotes > 0 }

    fun prepare(style: ParsedStyle): Pair<ParsedStyle, Report> {
        var voices = 0; var velocities = 0; var noise = 0
        val sections = style.sections.mapValues { (_, section) ->
            val parts = section.parts.map { part ->
                val r = preparePart(part) ?: return@map part
                voices += r.second.voices; velocities += r.second.velocities; noise += r.second.noiseNotes
                r.first
            }
            if (parts.indices.all { parts[it] === section.parts[it] }) section else section.copy(parts = parts)
        }
        val report = Report(voices, velocities, noise)
        return (if (report.changed) style.copy(sections = sections) else style) to report
    }

    private fun preparePart(part: StylePartModel): Pair<StylePartModel, Report>? {
        val policy = part.casmPolicies.firstOrNull() ?: part.casm ?: return null
        if (policy.destinationChannel !in 10..15) return null
        val source = policy.sourceChannel; val name = policy.voiceName
        if (!rewrites(part.bankMsb, name) && part.events.none { it.channel == source && it.isControlChange && it.note == 0 && rewrites(it.velocity, name) }) return null

        val out = ArrayList<StyleNoteEvent?>(part.events)
        var msb = part.bankMsb; var lsb = part.bankLsb; var program = part.program
        var bankAt = -1; var lsbAt = -1; var voices = 0; var velocities = 0; var noise = 0
        val removed = BooleanArray(128)
        for ((i, e) in part.events.withIndex()) {
            if (e.channel != source) continue
            when (e.status and 0xF0) {
                0xB0 -> if (e.note == 0) { msb = e.velocity; bankAt = i } else if (e.note == 32) { lsb = e.velocity; lsbAt = i }
                0xC0 -> {
                    program = e.note
                    if (rewrites(msb, name)) {
                        if (bankAt >= 0) out[bankAt] = part.events[bankAt].copy(velocity = 0)
                        if (lsbAt >= 0) out[lsbAt] = part.events[lsbAt].copy(velocity = panelLsb(msb, program))
                        out[i] = e.copy(note = gmProgram(msb, lsb, program, name)); voices++
                    }
                    bankAt = -1; lsbAt = -1
                }
                0x90, 0x80 -> {
                    if (msb != MEGA_MSB || lsb >= 32 || program !in 0..127) { if (e.note in 0..127) removed[e.note] = false; continue }
                    val on = (e.status and 0xF0) == 0x90 && e.velocity > 0
                    if (on) {
                        removed[e.note] = e.note >= FIRST_NOISE_NOTE && hasNoiseKeys(program)
                        if (removed[e.note]) { out[i] = null; noise++ }
                        else { val v = loudness(zones(program), e.velocity); if (v != e.velocity) { out[i] = e.copy(velocity = v); velocities++ } }
                    } else if (e.note in 0..127 && removed[e.note]) out[i] = null
                }
            }
        }
        val setup = rewrites(part.bankMsb, name)
        // "Strings" alone would match any SoundFont preset with that word (Colombo: Tremolo Strings); the full GM name finds the ensemble.
        // "Harp" is no word the resolver knows, and Colombo's harp preset is called "Clavinova Harp"; without the full name the part is silent.
        val rename = when {
            part.bankMsb == MEGA_MSB && part.bankLsb < 32 && part.program in 48..49 && instrumentWord(name) in PLAIN_STRINGS -> "String Ensemble"
            part.bankMsb == PANEL_MSB && part.program == 46 && instrumentWord(name) == "harp" -> "Clavinova Harp"
            else -> null
        }
        val named = if (rename != null) part.casmPolicies.map { it.copy(voiceName = rename) } else part.casmPolicies
        val next = part.copy(events = out.filterNotNull(), casmPolicies = named,
            casm = if (rename != null) part.casm?.copy(voiceName = rename) else part.casm,
            program = if (setup && part.program in 0..127) gmProgram(part.bankMsb, part.bankLsb, part.program, name) else part.program,
            bankMsb = if (setup) 0 else part.bankMsb, bankLsb = if (setup) panelLsb(part.bankMsb, part.program) else part.bankLsb)
        return next to Report(voices, velocities, noise)
    }

    private fun rewrites(msb: Int, name: String) = msb == MEGA_MSB || (msb == PANEL_MSB && !namesAnInstrument(name))

    /** GM program (0-based) that plays the same kind of instrument as a Yamaha bank 8 voice; bank 104 programs already are GM categories. */
    fun gmProgram(msb: Int, lsb: Int, program: Int, name: String = ""): Int = if (msb != MEGA_MSB) program else when (program) {
        0 -> 24                                     // nylon guitar
        1, 2, 12 -> 25                              // steel, 12-string and hi-string guitar, mandolin
        3 -> electricGuitar(name)                   // clean / solid / single-coil electric guitar; the Style adds the character with its effects
        4 -> 29; 5 -> 30; 6 -> 26                   // overdrive, distortion, jazz guitar
        13 -> 24                                    // ukulele
        16 -> 32; 17 -> 33; 18 -> 34; 19 -> 35      // acoustic, finger, pick, fretless bass
        20 -> if (lsb < 32) 36 else if (lsb < 39) 7 else 4       // slap bass; clavi; electric piano
        29, 30, 113 -> 16                           // organ
        48 -> if (lsb < 32) 48 else 40; 49 -> 48    // string sections; solo violin
        56 -> if (lsb < 32) 61 else 60              // brass section; horns
        64, 65 -> 56; 80 -> 65; 82 -> 66            // trumpet, alto, tenor saxophone
        84 -> 73; 92 -> 71; 112 -> 6; 122 -> 80     // pipe, clarinet, harpsichord, square lead
        else -> if (program in 50..55 || program >= 100) 52 else program      // choir and vocal voices
    }

    /** 112 = the standard panel bank; 12-string guitar, mandolin and ukulele have their own numbers in the PSR-E343 voice list. */
    private fun panelLsb(msb: Int, program: Int) = if (msb != MEGA_MSB) PANEL_LSB else when (program) { 2 -> 113; 12, 13 -> 96; else -> PANEL_LSB }

    private fun electricGuitar(name: String): Int { val n = name.lowercase()
        return when { "mut" in n -> 28; "dist" in n || "pwr" in n || "power" in n -> 30; "lead" in n || "overd" in n || "drive" in n -> 29; else -> 27 }
    }

    fun hasNoiseKeys(program: Int) = program in 0..6 || program in 12..13 || program in 16..20 || program == 64 || program == 82

    fun zones(program: Int): Zones = when (program) {
        0, 1, 3, 6, 12, 13 -> Zones.GUITAR           // 12/13 (mandolin, ukulele) are not in the published map; the Styles use the same velocity zones
        4, 5 -> Zones.DRIVE_GUITAR
        16, 17 -> Zones.BASS; 18 -> Zones.PICK_BASS; 19 -> Zones.FRETLESS
        48, 49 -> Zones.STRINGS; 56 -> Zones.BRASS; 64 -> Zones.TRUMPET; 82 -> Zones.SAX
        else -> Zones.PLAIN                          // 2 = 12-string / hi-string: soft below 90, hard above, which is already ordinary loudness
    }

    /** Ordinary velocity for a Mega Voice velocity. Zone borders: Yamaha Data List (PSR-S970 / Tyros4), "Velocity Switch Points". */
    fun loudness(zones: Zones, v: Int): Int = when (zones) {
        Zones.GUITAR -> when { v <= 60 -> ramp(v, 1, 60, 48, 104); v <= 75 -> DEAD; v <= 90 -> ramp(v, 76, 90, 60, 76); v <= 120 -> 80; else -> 72 }
        Zones.DRIVE_GUITAR -> when { v <= 55 -> ramp(v, 1, 55, 60, 104); v <= 120 -> ramp(v, 56, 120, 56, 84); else -> 72 }
        Zones.BASS -> when { v <= 80 -> ramp(v, 1, 80, 52, 108); v <= 120 -> DEAD; else -> 96 }
        Zones.PICK_BASS -> when { v <= 40 -> ramp(v, 1, 40, 60, 104); v <= 80 -> ramp(v, 41, 80, 60, 88); v <= 120 -> DEAD; else -> 80 }
        Zones.FRETLESS -> when { v <= 80 -> ramp(v, 1, 80, 52, 108); v <= 120 -> DEAD; else -> 80 }
        Zones.STRINGS -> when { v <= 60 -> ramp(v, 1, 60, 48, 100); v <= 80 -> 80; v <= 95 -> 84; v <= 110 -> 100; else -> 80 }
        Zones.BRASS, Zones.TRUMPET, Zones.SAX -> when { v <= 60 -> ramp(v, 1, 60, 52, 104); v <= 80 -> 84; v <= 100 -> 92; else -> 88 }
        Zones.PLAIN -> v
    }
    /** Dead notes are damped strings without a clear pitch; an ordinary voice can only play them as quiet notes. */
    private const val DEAD = 36
    private fun ramp(v: Int, from: Int, to: Int, low: Int, high: Int) = low + ((v.coerceIn(from, to) - from) * (high - low) + (to - from) / 2) / (to - from)

    /** Same words as voice_resolver::namedFamily (checked by MegaVoicePreparationTest): the tablet sound can be found from such a name. */
    fun namesAnInstrument(name: String): Boolean {
        val n = instrumentWord(name)
        return n in WHOLE || WORDS.any { it in n }
    }
    private fun instrumentWord(name: String) = name.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.lowercase().trimEnd { it in '0'..'9' }
    private val PLAIN_STRINGS = setOf("strings", "string", "strgs", "strs", "str")
    val WHOLE = setOf("ep", "str", "orch")
    val WORDS = listOf(
        "drum", "drkit", "percussion", "standardkit", "bassoon", "sax", "flute", "piccolo", "oboe", "clarinet", "recorder", "whistle",
        "harmonica", "brass", "horn", "trumpet", "trpt", "trombone", "tuba", "contrabass", "bass", "fretless", "slapbas", "guitar", "gtr",
        "accordion", "accord", "bandoneon", "organ", "drawbar", "hammond", "piano", "grand", "rhodes", "wurly", "clav", "harpsichord",
        "choir", "choral", "vocal", "voice", "aah", "ooh", "string", "strg", "violin", "viola", "cello", "ensemble", "orchestra", "sforz",
        "pad", "synth", "lead", "celesta", "glock", "vibra", "marimba", "xylophone", "tubularbell")
}
