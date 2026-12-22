# AI Fingered: what Yamaha describes and what the app does

Status: research and a tested prototype. **The app is not changed**: `chord/` is a frozen folder and needs the owner's permission.

## Sources
- PSR-2000/1000 manual p. 62: "basically the same as FINGERED, with the exception that less than three notes can be played to indicate the chords (based on the previously played chord, etc.)" (https://data.yamaha.com/files/download/other_assets/7/319477/psr1000.pdf)
- Yamaha document with worked examples for a Tyros 4, in Spanish (https://data.yamaha.com/files/tcm:39-955417): root + third = major/minor; root + 7th = seventh chord; root + octave or fifth = root only / root + fifth; third, fifth or seventh below the root = that inversion.
- Yamaha FAQ for PSR1000/PSR2000/Tyros, read only as a search summary because the site is not reachable from the build machine: one note = root and octave; two notes depend on the previous chord; three or more notes work as Fingered.

Yamaha does not publish the complete rule set. Cases not listed above are design decisions, not facts about Yamaha.

## Result (pressed low to high, released between chords)
| Keys | Yamaha | App now | Prototype |
|---|---|---|---|
| C-E | C | C | C |
| B-C | C/B | **B** | C/B |
| Bb-C | C7/Bb | **Bb** | C7/Bb |
| A-F | F/A | F/A | F/A |
| Ab-F | Fm/Ab | Fm/Ab | Fm/Ab |
| G-C | C/G | **C5/G** (no third) | C/G |
| C-Bb | C7 | **C** | C7 |
| F alone after Cm | F root + octave | **Fm** | F5 (no third) |
| hold C-Eb, add B | CmM7/B | **B** | Cm/B |
| hold C-Eb, add Bb | Cm7/Bb | **Eb5/Bb** | Cm7/Bb |

## Limits of the prototype
- The app has no chord types "1+8" and "minor major 7th". One note uses the existing root + fifth type (no third); CmM7/B plays as Cm over B.
- E-A-D stays Asus4/E. The document also reads it as C6/9 without root; both are the same three notes.
- While the fingers land one after the other, the first note alone is a root + fifth chord for a moment. Now it is a major (or the previous) chord on that note.
- Single Finger, Multi Finger and Fingered are not changed.
