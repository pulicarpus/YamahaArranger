# AUDIT JEDA TRANSISI (Main A → Fill → Main B) DAN PERBAIKANNYA

- **Branch:** `experiment/transition-tail` (dari `experiment/diag-cleanup` @ `0a27b21`). Tidak di-merge.
- **P1 / FROZEN:** tidak disentuh (`StyleSequencer.kt` SHA-256 `240c4145…`).
- **Label:** DEVICE = report Redmi Pad 2026-12-22; HOST = tes di komputer; BELUM DIUJI = belum ada bukti.

## 1. Penyebab yang terbukti

### A. Ganti voice memotong not yang masih berbunyi (HOST, BASSMIDI asli 2.4.16.0)

Style meminta bank Yamaha seperti `0:112`. Bank itu tidak ada di SF2, sehingga voice dicapai lewat entri khusus channel di tabel font. Saat section berganti, entri lama diganti, dan `BASS_MIDI_StreamSetFonts` menghentikan semua not yang sampelnya tidak lagi ada di tabel (perilaku resmi, §4).

| Keadaan (RMS setelah ganti voice) | Tanpa ganti voice | Kode lama | Setelah perbaikan |
|---|---|---|---|
| Not ditahan (Fill → Main) | 0,0400 | **0** | 0,0400 |
| Ekor release (Main → Fill) | 0,0124 | **0** | 0,0124 (bit-identik) |

Voice section berikutnya dipasang setelah *event terakhir* Fill, bukan di garis birama. Di ROSITA itu 170 ms (Fill CC) dan 233 ms (Fill DD) sebelum Fill selesai (dihitung pada 110 BPM), sementara pad dan akor masih ditahan.

### B. Log ditulis sambil memegang lock synth (DEVICE + HOST)

- HOST: satu `setChannelPreset` = 17 baris log, semuanya saat lock dipegang (tes: 20 dari 20 baris untuk satu voice + satu kit).
- DEVICE: satu `applyFonts` 3,75 ms, tetapi `StreamSetFonts` sendiri hanya 0,53 ms.
- HOST, biaya log 0,29 ms per baris (**diturunkan** dari angka DEVICE di atas, bukan diukur langsung):

| Voice berganti | Callback audio terlambat paling lama, lama | Setelah perbaikan |
|---|---|---|
| 1 | rata-rata 5,2 ms, maks 6,6 | ≤ 0,1 ms |
| 3 | rata-rata 17,4 ms, maks 20,3 | ≤ 0,2 ms |
| 5 | rata-rata 31,1 ms, maks 36,3 | ≤ 0,1 ms |

Batas callback 5,33 ms; buffer output di tablet 10,7 ms.

### Kenapa hanya beberapa Style

Panggilan ganti preset setelah start, Main A → Fill → Main B → Fill → Main A (rantai produksi): ROSITA 6; HardRock2 dan EnglishWaltz2 hampir hanya pemasangan awal.

## 2. Perbaikan (native, penambahan baris saja)

1. `appendVoiceTails`: entri voice sebelumnya pada channel yang sama tetap di tabel (maks. 6 per channel), tidak pernah untuk tujuan yang sedang aktif. Dibuang sebelum setiap `FontFree` dan saat mode Drum AB berubah.
2. `DeferredLog`: baris log ganti voice / kit ditulis setelah lock dilepas.
3. `HotLogFilter`: baris per voice yang ramai tidak masuk DebugLog (tetap di logcat). `VOICE FINAL SELECT` / `VOICE RESOLVE` tetap ada.

## 3. Bukti

| Uji | Hasil |
|---|---|
| `tests/transition_tail_real_bass_test.cpp` | kode lama: 4 gagal; kode baru: lulus. Juga: voice baru bit-identik dengan player tanpa voice lama; tabel terbatas setelah 400 pergantian; reload SF2 membuang entri lama |
| ASan + UBSan tes yang sama | PASS |
| PCM skenario identitas (tanpa pemetaan khusus) | hash sama dengan sebelumnya (`5660989e…`) |
| Rantai produksi ROSITA / HardRock2 / EnglishWaltz2 | urutan not, MIDI OUT, voice identik (1443 / 1116 / 920 baris) |
| rtdiag 52/52, JVM 371/371, R22, R23, percussion, balance, drum map, song, routing | PASS |
| Kegagalan lama (`voice_resolver`, `realtime_guard`, `r20_jvm`) | sama, tidak bertambah |

## 4. Referensi

- BASSMIDI, `BASS_MIDI_StreamSetFonts`: not yang memakai sampel yang sama tetap berbunyi, "while other notes will be stopped during the configuration change". https://www.un4seen.com/doc/bassmidi/BASS_MIDI_StreamSetFonts.html
- Android (AOSP), *Avoid priority inversion*: menahan mutex yang dipakai thread audio menimbulkan glitch; memperbesar buffer hanya menyembunyikannya. https://source.android.com/docs/core/audio/avoiding_pi
- Wierzba & Bedesem, *Style Files – Introduction and Details* v2.1: SFF / SInt dijalankan ulang setiap pindah section. Hanya kutipan hasil pencarian; PDF-nya tidak bisa dibuka dari sini. https://wierzba.hier-im-netz.de/StyleFileDescription_v21.pdf

## 5. Yang masih tersisa

1. **Belum diuji di perangkat.** Semua bukti perbaikan dari HOST.
2. **Main → Fill: voice dipasang setelah garis birama lewat** (DEVICE: not pertama terlambat rata-rata 40 ms, maks 81 ms, pada setelan diagnostik lama). Perbaikan ini mengurangi biayanya, tetapi urutannya ada di `StyleSequencer.kt` (P1), jadi butuh izin.
3. **BELUM DIUJI, dari membaca kode P1:** program change di tengah section tidak memperbarui cache voice, sehingga section berikutnya bisa memakai voice yang salah. Ketiga Style yang tersedia tidak punya program change di tengah section.
4. Voice keyboard (RIGHT / LEFT) tidak memakai mekanisme ini; not yang ditahan saat voice keyboard diganti tetap terpotong.
