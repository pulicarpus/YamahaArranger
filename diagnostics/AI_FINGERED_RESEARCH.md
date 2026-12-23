# AI Fingered: Yamaha's rules and the app

Status: implemented in `chord/ChordDetector.kt` (`detectAiFingered` only; allowed by the owner 2026-12-22). Single Finger, Multi Finger and Fingered are unchanged, and the guard pins that.

## Sources
- Yamaha PSR-9000 / 9000Pro update manual, "New Fingerings", pp. 10-13 (https://data.yamaha.com/en/download/files/2092194/): the complete table of chords, omitted notes and **two-note fingerings**. "Two-note fingerings will produce a chord based on the previously played chord", e.g. fifth + root after Cm is Cm/G, after C it is C/G.
- PSR-2000/1000 manual p. 62 (https://data.yamaha.com/files/download/other_assets/7/319477/psr1000.pdf): AI Fingered is "basically the same as FINGERED, with the exception that less than three notes can be played to indicate the chords (based on the previously played chord, etc.)".
- Yamaha document with worked examples for a Tyros 4, in Spanish (https://data.yamaha.com/files/tcm:39-955417).

The two-note table was published for the Fingered modes of the PSR-9000 series; it agrees with the Tyros 4 examples for AI Fingered. Whether every later model uses exactly this table is not documented. "Previous chord" is read as: the previous chord of two or more notes, on the same root.

## Rules (C chords; the lowest key is the bass)
| Keys, low to high | Result |
|---|---|
| C alone, or C-C | C with no third (Yamaha 1+8; the app uses its 1+5 type) |
| C-E / C-Eb | C / Cm (Cdim after a Cdim, Caug after a Caug) |
| C-G | C 1+5 |
| C-Bb / Bb-C | C7, or Cm7 / Cm7b5 / C7b5 after such a C chord |
| C-B / B-C | CM7, or Cm after a Cm (Yamaha CmM7: the app has no such type) |
| E-C / Eb-C / G-C | C/E, Cm/Eb, C/G (Cm/G after a Cm) |
| C-Gb | Cdim |
| three or more keys | as Fingered; the fifth may be left out (G-B-F = G7, C-Eb-Bb = Cm7) |
| same keys, two names | the root in the bass wins: C-E-G-A = C6, A-C-E-G = Am7, C-Eb-Gb-Bb = Cm7b5 |
| not a chord | the previous chord stays |

## Before / after
| Keys | Before | Now |
|---|---|---|
| B-C | B | CM7/B |
| Bb-C | Bb | C7/Bb |
| C-Bb | C | C7 |
| G-C | C5/G | C/G |
| F alone after Cm | Fm | F5 |
| hold C-Eb, add Bb | Eb5/Bb | Cm7/Bb |
| G-B-F | G | G7 |

## Known differences from Yamaha
- No chord types 1+8, (b5), mM7 and most tensions in the app; the nearest existing type is used.
- C-F-Bb and E-A-D stay sus4 inversions, as in the app's Fingered mode. Yamaha's documents read this shape as C7sus4 in one mode and as C6(9) without root in another.
- C/B and other chords over another bass: the Style bass plays the lowest key only in Styles whose bass part has the CASM "bass on" flag; other Styles play the chord root. Until 2026-12-23 the app read that flag for NTT 3 only, so in practice almost no bass followed (SX920_STYLE_SUPPORT.md).
- Chord Cancel (three adjacent keys) is not implemented: the previous chord stays.

## Tests
`tests/cpv/AiFingeredTest.kt` (all 12 roots for the two-note table, every complete chord in every press order) and `tests/rtdiag/AiFingeredRtTest.kt` (real Style, no hanging notes). Not a device test.
