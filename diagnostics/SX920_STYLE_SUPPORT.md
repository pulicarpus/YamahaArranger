# PSR-SX920 Style support (branch experiment/transition-tail)

Source: 575 Styles of the user's PSR-SX920 set (520 `.prs`, 49 `.sst`, 6 `.fps`). The files are the user's and are not in Git.
Host results only. Nothing here was judged by ear on the Redmi Pad or the PSR-E343 yet.

## Audit

| Check | Result |
|---|---|
| Container | all SMF format 0, PPQ 1920, `MThd MTrk CASM OTSc`, all SFF2 (`Ctb2`) |
| Production C++ parser | 575 of 575 parsed, 15 sections each, 2,512,809 of 2,512,809 notes read, no note without a CASM rule |
| Meter | 4/4 528 (+1 with a later 2/4), 3/4 32 (+1 with a later 6/4), 6/4 6, 2/4 3, 6/8 3, 5/4 1; the app's meter detection finds the first one in every file |
| `.fps` files | were hidden by the Style browser (6 Styles) |
| Bank MSB 8 (Mega Voice, S.Art!) | 1,164,551 notes in 542 Styles (the PSR-910 set: 2 Styles) |
| Tablet voice not found (Colombo SF2, real resolver) | 973 of 4,080 voice requests in 365 Styles; the engine then suppresses the notes, so these parts were silent |
| PSR-E343 voice not found (AUTO E343) | 391 decisions |

## What was wrong

1. **Bank 8 programs are not GM programs.** 8/x/4 is a clean guitar, GM 4 is a honky-tonk piano. Parts named "Strat", "Tele" or "Martin" found no voice;
   "E.Guitar" played a nylon guitar and every "Bass" an acoustic bass.
2. **Mega Voice velocity is a playing technique, not loudness.** Yamaha's Data Lists (PSR-S970, Tyros4: "Mega Voice Map") give guitar: 1-20 open soft, 21-40 open
   medium, 41-60 open hard, 61-75 dead, 76-90 mute, 91-105 hammer, 106-120 slide, 121-127 harmonics. In this set about 80 % of the guitar notes are at 1-60, so an ordinary
   voice played the guitar very softly and the dead notes loudly.
3. **Keys from C6 (note 96) up are noises** on the Mega guitars and basses, trumpet and saxophone (strum, fret, valve, breath). An ordinary voice played them as very high notes.
4. Bank 104 parts whose name names no instrument for the resolver ("Harp", "Banjo", "Heaven") were silent on the tablet.

## Change

`yamahaarranger/megavoice/MegaVoicePreparation.kt` prepares the parsed Style once, at load, before it reaches the arranger. It rewrites bank 8 (and unnamed bank 104)
voices to bank 0 with the GM program, turns technique velocities into loudness and removes the noise keys with their NOTE OFFs. Timing, CASM rules, drums and the Style file
are not touched, and there is no work while playing. The Style browser accepts `.fps`.

| After (same tools) | Before | After |
|---|---|---|
| Tablet voice not found | 973 | 3 (steel drums) |
| E343 decision without a safe voice | 391 | 75, almost all percussion kits the E343 does not have |
| Noise notes played as pitches | 204,151 | 0 |
| PSR-910 sample (92 Styles) | - | 75 identical objects, 17 changed only where a bank 104 voice was missing |

## Limits

- Yamaha publishes the velocity zones, not a conversion. The loudness numbers are this app's choice and need the user's ears.
- Mandolin and ukulele Mega Voices are not in the lists available here; they use the guitar zones because their notes are distributed the same way. Vocal Mega Voices and Mega slap bass
  keep their own velocities.
- Hammer, slide, harmonics, strum and fret noise cannot be reproduced by an ordinary voice.
- An external keyboard that does have Mega Voices also receives the ordinary version.

## Open: chord rules of SFF2 (`CasmNoteTransformer.kt`, FROZEN; measured with a prototype outside the repository, not applied)

Measured on all 575 Styles with 7 chords (Cm, Am, Dm7, G7, F, C, Bdim):

- **Guitar rule (NTR 2), 337 Styles.** The source keys C F G A B are the bass and four strings, not pitches (almost every strum is `F G A B`). The present code treats them as pitches:
  71 % of the four-string strums (166,920 of 233,688) lose strings to a doubled note. Prototype: 80. Its Am is A E A C E, its F is F F A C F, as on a real guitar.
- **Melody rule (NTT 1) with root transposition, 497 Styles on the Bass.** The third does not follow the chord: 35,192 of 497,952 bass notes play a major third on a minor chord or a similar clash. Prototype: 66.
- **NTT 3 to 10 (melodic, harmonic, natural minor, Dorian, each with a "5th" form).** SFF2 numbers them differently from SFF1 (3 is melodic minor in SFF2, bass in SFF1); 6 to 10 do nothing now.
  The use in the files confirms the numbering: 3, 5, 7, 9 are in Intros and Endings, 4, 6, 8, 10 in Mains and Fills, as Yamaha's manual describes.
- **Bass On.** A slash chord (C/E) moves the bass only for NTT 3 today, so the bass of these Styles stays on the chord root.

Sources: [PSR-SX900/SX700 Reference Manual](https://data.yamaha.com/files/download/other_assets/7/1279207/psrsx900_en_rm_b0.pdf) (NTR/NTT pages 26 to 28), Yamaha Data Lists PSR-S970/S770 and Tyros4 (Mega Voice Map).

## Tests

`tests/cpv/MegaVoicePreparationTest.kt` (7 tests).

Playback on the production chain (mock synth, tempo 280, each Style in its own meter, prepared as in the app): all 575 Styles, every section reached through
Main and Fill changes, 359,158 notes compared, 0 errors. With four runs in parallel 75 Styles showed differences; every one of them, run again alone, had none (one Style
differed once by two notes at the very end of the observation window while a compiler was running, and not in two other runs alone).
