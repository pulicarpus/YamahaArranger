# Mode MIDI OUT: SF2 yang bisu menunda not ke PSR-E343

## Laporan perangkat (FunkPopRock, OUTPUT MODE = MIDI OUT, 299 detik)
- Keterlambatan kirim not Style: rata-rata 19,8 ms; 1.947 dari 26.662 di atas 64 ms; maksimum 243 ms.
- Render BASSMIDI: 1.667 dari 87.585 putaran melewati 5,33 ms; suara aktif sampai 230. Saat diam, satu putaran sekitar 0,2 ms.
- Antrean kunci synth per not Style: rata-rata 2,1 ms, p95 di bawah 16 ms, maksimum 36 ms.
- Laporan tidak memisahkan angka per section, jadi kaitan dengan Main D berasal dari simulasi di bawah.

## Penyebab
Setiap not Style dikirim ke synth internal dulu, baru ke MIDI OUT, di thread yang sama. Mode MIDI OUT hanya membisukan hasil render; synth tetap menghitung semua suara.
Saat render hampir memenuhi 5,33 ms, setiap not menunggu satu putaran dan keterlambatan menumpuk.

## Perubahan
`AudioEngineManager`: selama suara internal dibisukan, NOTE ON Style tidak dikirim ke synth. Perekam tetap menerimanya. NOTE OFF, controller, voice dan not keyboard tidak berubah.
Mode INTERNAL dan BOTH tidak berubah. `StyleSequencer.kt` tidak diubah.

## Simulasi HOST (rantai produksi, FunkPopRock 94 BPM, kunci synth ditahan tiap 5,33 ms)
| Bagian | Beban synth | Sebelum: rata-rata / p95 / maks | Sesudah: rata-rata / p95 / maks |
|---|---|---|---|
| Main B | 5,0 ms | 24,0 / 64,2 / 102,7 ms | 1,9 / 7,4 / 17,2 ms |
| Main D | 5,0 ms | 32,2 / 70,8 / 106,9 ms | 3,5 / 17,0 / 30,3 ms |
| Main D | 0,3 ms (synth tanpa not Style) | – | 1,0 / 1,4 / 6,4 ms |

Angka 5,0 ms dan 0,3 ms adalah parameter model. `MidiOutOnlyRtTest`: not MIDI OUT dan rekaman sama persis dengan mode BOTH, dan nol NOTE ON Style di synth.

## Batas 32 not PSR-E343
Sumber: spesifikasi dan Owner's Manual Yamaha. Not paling lama dipotong kalau batas terlewati. Perkiraan Main D (tanpa tangan kanan; ekor bunyi drum/melodi 0,2/0,1 s dan 0,5/0,3 s, panjang asli tidak diketahui):

| Cara | Puncak | Waktu di atas 32 |
|---|---|---|
| Apa adanya | 35 / 51 | 1 % / 82 % |
| Buang unison Chord 1 / Phrase 1 | 32 / 45 | 0 % / 63 % |
| Buang velocity < 30 | 35 / 50 | 1 % / 79 % |
| Chord 1 + Phrase 1 tidak ke E343 | 25 / 33 | 0 % / 0 % |

Tidak ada pengurangan not yang diterapkan.

## Belum terbukti
Hasil di Redmi Pad dan PSR-E343. Pemasangan voice saat pindah section masih terjadi di synth (perangkat: rata-rata 15 ms, maksimum 27 ms) dan tidak diubah di sini.

## Tes yang goyah (bukan akibat perubahan ini)
`FullArrangerRecorderRtTest` menuntut selisih waktu < 2 ms. 30 pasang, kode lama dan baru dijalankan bersamaan: median 2,13 / 2,07 ms, lewat batas 16 / 17 kali.
Bergantian satu per satu (12 kali): lewat batas 1 kali (lama) dan 4 kali (baru). Batas tes tidak diubah.
