// SECTION TRANSITION (Main -> Fill -> Main) with the REAL Linux BASS/BASSMIDI and the production BassMidiPlayer.
// 1) A voice change on a style channel must not cut that channel's still sounding / releasing notes (Yamaha banks such as 0:112 are
//    reached through channel-specific font mappings; BASS_MIDI_StreamSetFonts stops notes whose samples leave the table).
// 2) The new voice really sounds, and is the same PCM as on a player that never had the old voice (no stale mapping wins).
// 3) No log line is written while the synth mutex is held during a voice change (the audio callback needs that mutex).
// 4) Reloading the SoundFont drops the kept mappings (their font handles are freed).
#include <atomic>
#include <cmath>
#include <functional>
#include <mutex>
#include <thread>
#include <array>
#include <map>
#include <set>
#include <vector>
#include <string>
#include <fstream>
#include <iostream>
#include <memory>
#include <sstream>
#include <android/log.h>
#define private public
#include "bassmidi_player.h"
#undef private
#define main roleFixtureMain
#include "role_pcm_real_bass_test.cpp"
#undef main

using Act = std::function<void(BassMidiPlayer&)>;
static int fails = 0;
static void check(bool ok, const std::string& what) { std::cout << (ok ? "ok   " : "FAIL ") << what << '\n'; if (!ok) ++fails; }
static std::string dir, piano, guitar, strings, drums;
static void load(BassMidiPlayer& p) { p.loadMelody(piano); p.loadMelodyFallback(guitar); p.loadMelodyFallback(strings); p.loadDrum(drums); }
static void on(BassMidiPlayer& p, int ch, int k) { p.noteOn(ch, k, .8f, AudioPathOrigin{ch, k, 0, 1, 1}); }
static void off(BassMidiPlayer& p, int ch, int k) { p.noteOff(ch, k, AudioPathOrigin{ch, k, 0, 2, 2}); }
static std::vector<std::vector<float>> render(BassMidiPlayer& p, int n) {
    std::vector<std::vector<float>> r(n, std::vector<float>(512)); for (auto& b : r) p.render(b.data(), 256); return r;
}
static double rms(const std::vector<std::vector<float>>& v, size_t a, size_t b) { double s = 0; for (size_t i = a; i < b; ++i) for (float x : v[i]) s += double(x) * x; return std::sqrt(s / ((b - a) * 512)); }
/** note on ch12, three blocks, `change`, then eight blocks (returned) */
static std::vector<std::vector<float>> scene(const Act& change, bool dry = true) {
    BassMidiPlayer p; load(p);
    p.setChannelPreset(9, 128, 0, "StandardKit"); p.setChannelPreset(11, 0, 0, "Piano"); p.setChannelPreset(12, 112, 27, "Guitar");
    for (int ch = 9; ch < 13; ++ch) p.setChannelMixer(ch, 100, 64, 127, dry ? 0 : 40, 0);
    render(p, 50); on(p, 12, 60); render(p, 3); change(p); auto r = render(p, 8); p.unload(); return r;
}
int main(int argc, char** argv) {
    if (argc != 2) return 2;
    dir = argv[1]; piano = font(dir, 0, 0, "Piano", -1); guitar = font(dir, 8, 1, "Guitar", 127); strings = font(dir, 0, 49, "Strings", -1);
    drums = percussion_fixture::write(dir, "drums.sf2", 128, 0, true);
    const Act toStrings = [](BassMidiPlayer& p) { p.setChannelPreset(12, 112, 49, "Strings"); };
    // 1a) held note (Fill -> Main: the next section's voices are applied before the Fill ends)
    { const double ref = rms(scene([](BassMidiPlayer&) {}), 0, 3), got = rms(scene(toStrings), 0, 3);
      std::cout << "HELD   no-change=" << ref << " voice-change=" << got << '\n'; check(ref > 0 && got > ref * .98 && got < ref * 1.02, "a held note keeps sounding when its channel changes voice"); }
    // 1b) release tail (Main -> Fill: outgoing notes are released, then the voices change)
    { const Act rel = [](BassMidiPlayer& p) { off(p, 12, 60); };
      const auto a = scene(rel), b = scene([&](BassMidiPlayer& p) { rel(p); toStrings(p); });
      std::cout << "TAIL   no-change=" << rms(a, 0, 3) << " voice-change=" << rms(b, 0, 3) << '\n'; check(rms(a, 0, 3) > 0 && a == b, "the release tail is bit-identical with and without the voice change"); }
    // 1c) several changes in a row (Main -> Fill -> Main -> Fill): old notes still survive
    { const double ref = rms(scene([](BassMidiPlayer&) {}), 0, 3), got = rms(scene([](BassMidiPlayer& p) { p.setChannelPreset(12, 112, 49, "Strings"); p.setChannelPreset(12, 112, 0, "Piano"); p.setChannelPreset(11, 0, 49, "Strings"); }), 0, 3);
      check(ref > 0 && got > ref * .98, "a held note survives several voice changes"); }
    // 2) the new voice = fresh player
    { auto fresh = [&](bool history) { BassMidiPlayer p; load(p);
          if (history) { p.setChannelPreset(12, 112, 27, "Guitar"); p.setChannelMixer(12, 100, 64, 127, 0, 0); p.setChannelPreset(12, 112, 0, "Piano"); }
          p.setChannelPreset(12, 112, 49, "Strings"); p.setChannelMixer(12, 100, 64, 127, 0, 0); render(p, 50); on(p, 12, 60); auto r = render(p, 8); p.unload(); return r; };
      const auto a = fresh(false), b = fresh(true); check(rms(a, 0, 8) > 0 && a == b, "the new voice is bit-identical to a player without the old voices"); }
    // 2b) going back to the first voice after others
    { auto back = [&](bool history) { BassMidiPlayer p; load(p); p.setChannelPreset(12, 112, 27, "Guitar"); if (history) { p.setChannelPreset(12, 112, 49, "Strings"); p.setChannelPreset(12, 112, 27, "Guitar"); }
          p.setChannelMixer(12, 100, 64, 127, 0, 0); render(p, 50); on(p, 12, 60); auto r = render(p, 8); p.unload(); return r; };
      check(back(false) == back(true), "returning to an earlier voice sounds exactly like it did first"); }
    // table size stays bounded over a long session
    { BassMidiPlayer p; load(p); p.setChannelPreset(12, 112, 27, "Guitar"); const size_t n0 = p.publishedFontMaps_.size();
      for (int i = 0; i < 400; ++i) p.setChannelPreset(12, 100 + i % 28, i % 3 == 0 ? 27 : i % 3 == 1 ? 49 : 0, i % 3 == 0 ? "Guitar" : i % 3 == 1 ? "Strings" : "Piano");
      std::cout << "TABLE  start=" << n0 << " after 400 changes=" << p.publishedFontMaps_.size() << '\n'; check(p.publishedFontMaps_.size() <= n0 + 8, "font table stays bounded");
      // 4) reload: the kept entries are gone at once (their font handles are freed); later entries only name loaded fonts
      auto ch12 = [&] { size_t n = 0; for (auto& m : p.publishedFontMaps_) n += m.minchan == 12 && m.numchan == 1; return n; };
      const size_t before = ch12(); load(p); const size_t after = ch12();
      std::set<HSOUNDFONT> alive{p.melodyFont_, p.drumFont_}; for (auto& s : p.secondaryMelodies_) alive.insert(s.font);
      p.setChannelPreset(12, 112, 49, "Strings"); bool ok = true; for (auto& m : p.publishedFontMaps_) ok &= alive.count(m.font) > 0;
      std::cout << "RELOAD ch12Entries before=" << before << " after=" << after << " allFontsLoaded=" << ok << '\n';
      check(before > 2 && after <= 1 && ok, "a SoundFont reload drops the kept mappings"); p.unload(); }
#ifdef LOCK_PROBE
    // 3) every log line: is the synth mutex held? (try_lock from another thread; the logging thread may own it)
    { BassMidiPlayer p; load(p); p.setChannelPreset(12, 112, 27, "Guitar"); int lines = 0, held = 0;
      lock_probe::onLog = [&](const std::string&) { ++lines; bool free = false; std::thread([&] { free = p.mutex_.try_lock(); if (free) p.mutex_.unlock(); }).join(); held += !free; };
      p.setChannelPreset(12, 112, 49, "Strings"); p.setChannelPreset(9, 128, 8, "Room"); lock_probe::onLog = nullptr;
      std::cout << "LOG    lines=" << lines << " whileSynthMutexHeld=" << held << '\n'; check(lines > 0 && held == 0, "no log line while the synth mutex is held during a voice change"); p.unload(); }
#endif
    std::cout << (fails ? "TRANSITION TAIL FAIL " : "TRANSITION TAIL PASS ") << fails << '\n'; return fails ? 1 : 0;
}
