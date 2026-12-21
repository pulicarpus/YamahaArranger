# RANGKUMAN DIAGNOSTIK + BUILD TANPA TOMBOL DIAGNOSTIK

- **Branch:** `experiment/clean-ui` (dari `experiment/diag-minimal`).
- **Tanggal:** 2026-12-22.
- **Label:**
  - **DEVICE**: angka dari report Redmi Pad;
  - **HOST**: tes di komputer build;
  - **INFERRED**: tafsiran.

## 1. Masalah awal

Style FunkPopRock S542 (dan transisi Fill/Main) tersendat dan kadang terdengar "kresek" di Redmi Pad.

## 2. Rangkuman semua eksperimen diagnostik

| # | Eksperimen | Yang diuji | Hasil utama | Status |
|---|---|---|---|---|
| 1 | **P-A** (mode log di bawah lock synth) | log diagnostik ditulis saat BASSMIDI dikunci | **DEVICE:** LEGACY → xrun; **OPTIMIZED menghilangkan xrun** FunkPopRock | terbukti |
| 2 | **P-B0.1** (probe terarah) | siapa memegang lock, biaya transisi / akor | **DEVICE:** R2-2 Shadow ON menambah ±16 ms per transisi; LEAN (log not dimatikan) hemat ±5 ms per akor | selesai |
| 3 | **P-B1a** (cache bind drum kit) | pergantian kit drum di transisi | **DEVICE:** voice apply 21,7 → 12,3 ms, overBudget 35 → 0; **tidak terasa di telinga** | tetap eksperimen |
| 4 | **P-B0.2** (pemecahan keterlambatan scheduler) | dari mana lateness > 32 ms | **DEVICE:** 0 % bangun terlambat, ±48 % JNI / BASSMIDI, ±52 % kerja Kotlin; probe tanpa overhead terukur (8,04 vs 8,28 ms) | selesai |
| 5 | **Audit overhead diagnostik** | semua log / probe / tombol | banyak diagnostik tetap jalan walau toggle OFF; terberat: log di bawah lock (P-A LEGACY), Shadow R2-2, role meters, log per not | selesai |
| 6 | **DIAG MINIMAL** (satu saklar) | matikan semua diagnostik non-esensial | **HOST:** event, MIDI OUT, kit drum, voice identik; **PCM BASSMIDI asli bit-identik** OFF vs ON; G1–G9 lulus | terbukti di host |

## 3. Report terakhir dari perangkat (2026-12-22 06:22)

**Konteks:**
- **Satu run, ±58 detik.** Bukan A/B/A.
- **Mode:** MINIMAL **OFF** (setelan pabrik).
  - Report: `DIAG_MINIMAL on=false`, `PA_MODE mode=LEGACY`, `PB01 enabled=1`, `R2-2 enabled=true`.
  - Counter native menunjukkan MINIMAL sempat ON ±1 detik setelah RESET LATENCY (193 callback), lalu OFF. Jadi praktis ini run OFF.
- **SF2 termuat: 4 file** (Colombo + Tyros 4 + MELODI PRIME + DRUMKIT PRIME manual). Ini lebih berat daripada tes-tes sebelumnya.

| Metrik (DEVICE) | Nilai | Pembanding sebelumnya |
|---|---|---|
| xrun sejak RESET | **12** | 0 (P-B0.2, P-A OPTIMIZED) |
| callback overBudget | **192** dari 10 801 | 0–3 |
| lateness bangun scheduler: mean / p95 / max | **22,3 / 162 / 162 ms** | mean 8,0–8,3 ms |
| event > 64 ms | **378** | 0 (P-B0.2 run bersih) |
| log saat lock not dipegang | **1931** | 0 dengan OPTIMIZED |
| voice apply transisi: mean / max | 23,3 / 34,7 ms | 12,3–21,7 ms |
| retarget akor: mean / p95 | 33,2 / 77,1 ms | — |

**Tafsiran:**
- **INFERRED:** run ini memperlihatkan pola yang sama dengan P-A LEGACY: banyak log di bawah lock synth (1931) dan xrun.
- Beban 4 SF2 kemungkinan memperberat render: rata-rata hold lock render 1,65 ms per callback.
- **Tanpa run MINIMAL ON pembanding, report ini tidak bisa mengukur besar perbaikan MINIMAL di perangkat.**

## 4. Keputusan untuk APK ini (permintaan pengguna)

| Keputusan | Isi |
|---|---|
| Tombol disembunyikan | **LATENCY**, **RIGHT DIAG**, tab **UTILITY** (log engine / probe / WAV), ikon **🔍 Inspector** (termasuk semua tombol eksperimen dan SAVE REPORT di dalamnya) |
| Setelan saat start | **diagnostik minimal** = DIAG MINIMAL ON: P-A OPTIMIZED, P-B0.1 OFF, R2-2 Shadow observe OFF, gate observasi native ON |
| Dasar | **DEVICE:** P-A OPTIMIZED menghilangkan xrun; Shadow +16 ms per transisi. **HOST:** semua ini tidak mengubah event, MIDI OUT, kit, voice, atau PCM. |
| Tidak dihapus | semua kode diagnostik tetap ada. Satu saklar `DiagUi.VISIBLE` (`ui/DiagMinimalToggle.kt`) mengembalikan semuanya. |
| Tidak diubah | StyleSequencer / file FROZEN (hash P1 tetap), mesin musik, routing, SF2 |

**Konsekuensi:**
- Di APK ini tidak ada lagi SAVE REPORT, log engine, atau report latensi dari aplikasi.
- Kalau masalah muncul lagi, perlu build dengan `DiagUi.VISIBLE = true`.

## 5. Yang masih tersisa (bukan bagian APK ini)

- **INFERRED:** keterlambatan besar adalah antrean di thread scheduler, separuh BASSMIDI / JNI dan separuh kerja Kotlin (P-B0.2). DIAG MINIMAL mengurangi sebagian beban Kotlin dan log, tetapi:
  - kerja Kotlin per event di file FROZEN (StyleSequencer) masih ada;
  - menurunkan antrean JNI butuh queue (P-B1c).

  Keduanya butuh izin terpisah.
- Jumlah SF2 yang dimuat memengaruhi beban render. Bila masih tersendat, coba tanpa SF2 PRIME manual.
