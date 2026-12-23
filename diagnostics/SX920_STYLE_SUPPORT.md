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

## Chord rules of SFF2 (`CasmNoteTransformer.kt`, FROZEN; changed with the user's permission of 2026-12-23)

`megavoice/Sff2ChordRules.kt` marks the chord parts (destinations 10 to 15) of files with `Ctb2` tables at load (`ntt or 0x40`; diagnostic lines therefore show NTT 65 for 1). Only marked
parts use the new rules. SFF1 Styles are returned as the same object, and the old code gave the same note in every compared case except that slash bass. Of the user's PSR-910 set 842 files are SFF2, 513 SFF1.

Measured on all 575 Styles with 7 chords (Cm, Am, Dm7, G7, F, C, Bdim); a clash is a major third on a minor chord or similar:

| Rule | Before | After |
|---|---|---|
| Guitar (NTR 2, 337 Styles): the source keys C F G A B are the bass and four strings, not pitches. Four-string strums with a doubled note, of 233,688 | 166,920 | 80 |
| Melody (NTT 1), Bass, 497 Styles, 497,952 notes: third, fifth, seventh follow the chord. Clashes | 35,192 | 66 |
| Melody (NTT 1), other parts, 303 Styles: clashes | 42,734 | 6 |
| NTT 3 to 10 (melodic, harmonic, natural minor, Dorian, each with a "5th" form), mainly Intros and Endings: clashes | 49,672 | 19,603 (scale passing notes remain) |
| Bass On, C/E, 163,457 notes of the Bass: notes on E | 8,354 | 80,398 in AI Fingered, 8,334 in the other modes |

- NTT numbers differ from SFF1 (3 is melodic minor in SFF2, bass in SFF1). The use in the files confirms it: 3, 5, 7, 9 are in Intros and Endings, 4, 6, 8, 10 in Mains and Fills, as Yamaha's manual describes.
- Slash bass works in AI Fingered only, because the app's other modes also report the lowest key of an ordinary inversion as the bass. It moves the Bass part and the bass string of guitars.
  Other parts with Bass On stay on the chord: 36 % of their attacks are chords, which would become one repeated note.
- SFF1 Styles carry the same Bass On flag, but the old code read it for NTT 3 only, so E-C in AI Fingered left the bass on C. Since 2026-12-23 (user's permission) the Bass part of
  SFF1 Styles follows too, in AI Fingered only. Keys E2 then C4, Styles whose Main bass plays E (at least 95 % of the notes), before / after: SX920 0 / 572 of 574,
  PSR-910 SFF2 0 / 822 of 842, PSR-910 SFF1 0 / 500 of 513. The others have a bass part without the flag.
- Yamaha describes these rules in words and does not publish the tables. The exact guitar fingerings and the seventh of plain triads (left unchanged) are this app's reading.

Sources: [PSR-SX900/SX700 Reference Manual](https://data.yamaha.com/files/download/other_assets/7/1279207/psrsx900_en_rm_b0.pdf) (NTR/NTT pages 26 to 28), Yamaha Data Lists PSR-S970/S770 and Tyros4 (Mega Voice Map).

## `.bcs` and `.pcs`

The user's PSR-910 set also has 465 `.bcs` and 44 `.pcs` files, which the Style browser did not list. They are ordinary Style files: the production parser reads all 509, each with 15 sections,
four Mains and notes. A sample of 36 played through the production chain without a lost note (four of them needed a second run alone). The browser lists both since 2026-12-23.

## Tests

`tests/cpv/MegaVoicePreparationTest.kt` (7 tests), `tests/cpv/Sff2ChordRulesTest.kt` (6 tests).

Playback on the production chain (mock synth, tempo 280, each Style in its own meter, prepared as in the app): all 575 Styles, every section reached through
Main and Fill changes, 359,158 notes compared, 0 errors. With four runs in parallel 75 Styles showed differences; every one of them, run again alone, had none (one Style
differed once by two notes at the very end of the observation window while a compiler was running, and not in two other runs alone).
