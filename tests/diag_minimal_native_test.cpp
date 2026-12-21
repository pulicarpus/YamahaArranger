// DIAGNOSTICS_MINIMAL Stage 1 on the host: production BassMidiPlayer + mock BASS. HOST evidence only (no Redmi Pad timing).
// G2: MINIMAL OFF vs ON send the SAME BASSMIDI events in the SAME order (notes, OFFs, CC, bank/program, drum kit changes, panic),
//     on the SAME stream roles, with the SAME DSP attachments and role-channel requests (debug flags) and identical native presence rows.
// G5: ON really skips: no "AUDIO CC" log line, no role PCM tap consume, no headroom observer; OFF keeps them.
// G3a (mock part of G3): measuredBalanceTap applies the SAME gain to the SAME buffer with MINIMAL ON (ramp.process is never gated);
//     the read-only role tap never writes the buffer. Real-BASS PCM identity: tests/diag_minimal_real_bass_test.cpp.
// Concurrency: render + notes + flag flips from three threads finish (run under TSan by the runner).
#include <algorithm>
#include <cctype>
#include <array>
#include <atomic>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <sstream>
#include <string>
#include <thread>
#include <tuple>
#include <vector>
#include <android/log.h>
#include <jni.h>
#include "pa_diag_mode.h"
#include "diag_minimal.h"
#include "sf2_rich_fixture.h"
#define private public   // test-only: reach the two static DSP callbacks and their state structs
#include "bassmidi_player.h"
#undef private

JavaVM* g_jvm = nullptr; jclass g_debugLogClass = nullptr; jmethodID g_debugLogAddMethod = nullptr;
static int checks = 0;
static void check(bool ok, const char* what) { ++checks; if (!ok) { std::cerr << "FAIL: " << what << '\n'; std::exit(1); } }

static std::string fixture(const std::string& dir) {
    using namespace rich_fixture;
    const char* names[] = {"ConcertGrand", "Acoustic Bass", "Steel Guitar", "Strings", "Warm Pad", "Flute"};
    const int pcs[] = {0, 33, 24, 49, 89, 73};
    Bytes ph(38 * 7), pdta = {'p', 'd', 't', 'a'};
    for (int i = 0; i < 6; ++i) { std::memcpy(ph.data() + 38 * i, names[i], std::strlen(names[i])); word(ph, 38 * i + 20, pcs[i]); word(ph, 38 * i + 22, 8); }
    std::memcpy(ph.data() + 38 * 6, "EOP", 3); chunk(pdta, "phdr", ph);
    Bytes out = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 's', 'f', 'b', 'k'}; chunk(out, "LIST", pdta); dword(out, 4, out.size() - 8);
    const auto path = dir + "/Diag Minimal.sf2"; std::ofstream file(path, std::ios::binary); file.write(reinterpret_cast<const char*>(out.data()), out.size()); return path;
}

static void setup(BassMidiPlayer& p, const std::string& font) {
    check(p.loadMelody(font), "production font loader succeeds");
    const char* voices[] = {"Bass", "Piano", "A.Guitar", "Strings1", "Warm Pad", "Flute"};
    const int pc[] = {33, 0, 24, 49, 89, 73};
    for (int ch = 10; ch < 16; ++ch) { p.setChannelPreset(ch, 8 * 128, pc[ch - 10], voices[ch - 10]); p.setChannelMixer(ch, 80, 64, 100, 40, 0); }
    p.setChannelPreset(8, 128, 27, "Pc"); p.setChannelPreset(9, 128, 0, "Dr");
    p.setChannelMixer(8, 40, 64, 127, 40, 0); p.setChannelMixer(9, 60, 64, 127, 40, 0);
}

/** Main/Fill-like tour: drums incl. snare, Bass/Chord/Pad/Phrase, OFFs, expression swells (CC11), Fill voice applies,
 *  drum kit changes (ch9 0 -> 8 -> 0, ch8 27 -> 16) and a panic. Renders interleave like the audio callback does. */
static void play(BassMidiPlayer& p, int renders) {
    long long id = 1; std::vector<float> buf(256 * 2);
    for (int bar = 0; bar < 32; ++bar) {
        if (bar == 8) { p.setChannelPreset(9, 128, 8, "Room"); p.setChannelMixer(12, 70, 60, 100, 30, 0); }   // Fill: kit + voice apply
        if (bar == 12) { p.setChannelPreset(9, 128, 0, "Dr"); p.setChannelPreset(12, 8 * 128, 0, "Piano"); }   // back to Main
        if (bar == 20) { p.setChannelPreset(8, 128, 16, "Pc2"); p.setChannelMixer(11, 90, 64, 80, 40, 0); }
        if (bar == 24) { p.setChannelPreset(8, 128, 27, "Pc"); p.setChannelPreset(12, 8 * 128, 89, "Warm Pad"); }
        for (int step = 0; step < 16; ++step) {
            const long long tick = bar * 7680LL + step * 480;
            auto o = [&](int ch, int key) { return AudioPathOrigin{ch, key, ch >= 8 && ch <= 9 ? 127 * 128 : 0 * 128 + 114, tick, id++, step % 5 == 0}; };
            p.noteOn(9, step % 4 == 0 ? 36 : 42, 0.8f, o(9, step % 4 == 0 ? 36 : 42));
            if (step % 8 == 4) p.noteOn(9, 40, 0.9f, o(9, 40));
            if (step % 4 == 2) p.noteOn(8, step % 8 == 2 ? 26 : 17, 0.6f, o(8, 26));
            if (step % 4 == 0) p.noteOn(10, 36 + (bar % 3), 0.7f, o(10, 36));
            p.noteOn(11, 60 + step % 3 * 4, 0.5f, o(11, 60));
            if (step % 2 == 0) { p.noteOn(12, 55, 0.6f, o(12, 55)); p.noteOn(12, 64, 0.6f, o(12, 64)); }
            if (step == 0) p.noteOn(13, 67, 0.5f, o(13, 67));
            p.noteOn(14, 59 + step % 2 * 5, 0.5f, o(14, 59));
            if (step % 4 == 1) p.setChannelMixer(14, 70, 64, 60 + step * 4, 40, 0);   // expression swell: CC11 changes (AUDIO CC log path)
            p.noteOff(11, 60 + step % 3 * 4, o(11, 60));
            p.noteOff(14, 59 + step % 2 * 5, o(14, 59));
            if (step % 2 == 0) { p.noteOff(12, 55, o(12, 55)); p.noteOff(12, 64, o(12, 64)); }
            if (step % 4 == 3) p.noteOff(10, 36 + (bar % 3), o(10, 36));
            if (step == 15) p.noteOff(13, 67, o(13, 67));
            for (int r = 0; r < renders; ++r) p.render(buf.data(), 256);
        }
    }
    p.allNotesOff();
}

using Event = std::tuple<long, DWORD, DWORD, DWORD>;
struct Result {
    std::vector<Event> events; std::vector<std::string> presence; std::vector<std::tuple<long, int, DWORD>> dsps;
    std::vector<std::pair<long, DWORD>> roleRequests; size_t ccLogs = 0; uint64_t ccSkipped = 0, tapSkipped = 0, headroomSkipped = 0;
};

static Result run(bool minimal, int paMode, const std::string& font) {
    pa_mode::set(paMode); diag_minimal::set(minimal); diag_minimal::resetCounters();
    mock_bass::history.clear(); mock_bass::logs.clear(); mock_bass::dsps.clear(); mock_bass::roleChannelRequests.clear();
    const HSTREAM base = mock_bass::nextStream;   // stream handles of this player are compared relative to its first stream
    Result r;
    {
        BassMidiPlayer p; setup(p, font);
        play(p, 2);
        const auto report = p.noteZoneReport();
        size_t pos = 0;
        for (size_t i = 0; i < mock_bass::dsps.size(); ++i) {   // snapshot while attached (the destructor detaches them)
            const auto& d = mock_bass::dsps[i];
            const int kind = d.callback == &BassMidiPlayer::rolePcmTap ? 1 : d.callback == &BassMidiPlayer::measuredBalanceTap ? 2 : 3;
            r.dsps.emplace_back(d.stream >= 10000 ? long(d.stream) : long(d.stream) - long(base), kind, d.flags);  // mock channel streams are 10000+ch (absolute)
        }
        while ((pos = report.find("NATIVE ch=", pos)) != std::string::npos) {
            const auto end = report.find('\n', pos);
            auto row = report.substr(pos, end - pos);   // mock font handles differ per player instance
            const auto f = row.find(" font="); if (f != std::string::npos) { auto e = f + 6; while (e < row.size() && std::isdigit(static_cast<unsigned char>(row[e]))) ++e; row.replace(f, e - f, " font=H"); }
            r.presence.push_back(row); pos = end;
        }
    }
    for (const auto& [s, c, e, v] : mock_bass::history) r.events.emplace_back(long(s) - long(base), c, e, v);
    for (const auto& [s, c] : mock_bass::roleChannelRequests) r.roleRequests.emplace_back(long(s) - long(base), c);
    for (const auto& l : mock_bass::logs) if (l.rfind("AUDIO CC ", 0) == 0) ++r.ccLogs;
    r.ccSkipped = diag_minimal::ccLogsSkipped.load(); r.tapSkipped = diag_minimal::tapBlocksSkipped.load(); r.headroomSkipped = diag_minimal::headroomSkipped.load();
    diag_minimal::set(false);
    return r;
}

static void sameEvents(const Result& a, const Result& b, const char* what) {
    if (a.events != b.events) {
        size_t i = 0; while (i < std::min(a.events.size(), b.events.size()) && a.events[i] == b.events[i]) ++i;
        std::cerr << what << ": sizes " << a.events.size() << "/" << b.events.size() << " firstDiff=" << i << '\n';
    }
    check(a.events == b.events, what);
}

/** G3a: call the two DSP callbacks directly (what BASS does during decode) with the flag OFF and ON. */
static void tapChecks() {
#if YAMAHA_ROLE_PCM_METERS
    auto pcm = [] { std::vector<float> v(512); for (size_t i = 0; i < v.size(); ++i) v[i] = float((int(i * 37) % 200) - 100) / 113.0f; return v; };
    // Measured balance: the gain ramp writes the buffer; it must be bit-identical with MINIMAL ON.
    std::vector<float> outOff, outOn; float endOff = 0, endOn = 0;
    for (int pass = 0; pass < 2; ++pass) {
        diag_minimal::set(pass == 1);
        auto b = std::make_unique<BassMidiPlayer::MeasuredBalance>(); b->ramp.set(0.5f);   // a 20 ms ramp from 1.0 to 0.5 (-6 dB)
        std::vector<float> all;
        for (int block = 0; block < 6; ++block) { auto v = pcm(); BassMidiPlayer::measuredBalanceTap(0, 0, v.data(), DWORD(v.size() * sizeof(float)), b.get()); all.insert(all.end(), v.begin(), v.end()); }
        (pass ? outOn : outOff) = all; (pass ? endOn : endOff) = b->ramp.current;
    }
    check(outOff == outOn && endOff == endOn, "G3a measuredBalanceTap: same gain applied, bit-identical buffer with MINIMAL ON (ramp.process not gated)");
    check(outOff != pcm(), "G3a measuredBalanceTap really changes the buffer (the gain is applied in both modes)");
    // Role meter tap: read-only in both modes; ON skips the consume.
    for (int pass = 0; pass < 2; ++pass) {
        diag_minimal::set(pass == 1); diag_minimal::resetCounters();
        auto m = std::make_unique<BassMidiPlayer::RolePcmMeter>(); m->current = 0;
        auto v = pcm(); const auto before = v;
        BassMidiPlayer::rolePcmTap(0, 0, v.data(), DWORD(v.size() * sizeof(float)), m.get());
        check(v == before, "G3a rolePcmTap never writes the buffer");
        if (pass == 0) check(m->windows[0].level.samples > 0, "G5 OFF: role tap consumes the block");
        else check(m->windows[0].level.samples == 0 && diag_minimal::tapBlocksSkipped.load() == 1, "G5 ON: role tap body skipped and counted");
    }
    diag_minimal::set(false);
    std::cout << "DIAG_MINIMAL_TAPS measuredBalanceSamples=" << outOff.size() << " rampEnd=" << endOff << '\n';
#endif
}

int main(int argc, char** argv) {
    check(argc == 2, "fixture directory provided");
    const auto font = fixture(argv[1]);
    check(!diag_minimal::active(), "default is OFF");

    // Same P-A mode on both sides isolates the native DIAG_MINIMAL gates; LEGACY->OPTIMIZED+MINIMAL is the full Stage 1 switch.
    const Result off = run(false, pa_mode::OPTIMIZED, font);
    const Result on = run(true, pa_mode::OPTIMIZED, font);
    const Result off2 = run(false, pa_mode::OPTIMIZED, font);
    const Result legacyOff = run(false, pa_mode::LEGACY, font);
    check(!off.events.empty(), "events were sent");
    sameEvents(off, off2, "control: OFF is repeatable");
    sameEvents(off, on, "G2 BASSMIDI events identical OFF vs ON (stream, channel, event, value, order)");
    sameEvents(legacyOff, on, "G2 full switch: LEGACY/NORMAL vs OPTIMIZED+MINIMAL identical events");
    size_t notes = 0, offs = 0, programs = 0, other = 0;
    for (const auto& e : off.events) {
        if (std::get<2>(e) == MIDI_EVENT_NOTE) { if (std::get<3>(e) >> 8) ++notes; else ++offs; }
        else if (std::get<2>(e) == MIDI_EVENT_PROGRAM) ++programs; else ++other;
    }
    check(notes > 1000 && offs > 500 && programs >= 8 && other > 0, "tour covers NOTE ON/OFF, program/kit changes, controllers and panic");
    for (size_t i = 0; i < std::max(off.presence.size(), on.presence.size()); ++i)
        if (i >= off.presence.size() || i >= on.presence.size() || off.presence[i] != on.presence[i])
            std::cerr << "OFF: " << (i < off.presence.size() ? off.presence[i] : "-") << "\nON:  " << (i < on.presence.size() ? on.presence[i] : "-") << '\n';
    check(off.presence == on.presence && !off.presence.empty(), "G2 native presence rows (attempts/sent/requestedBank/requestedPc per channel) identical");
    if (off.dsps != on.dsps || off.roleRequests != on.roleRequests) {
        for (auto* r : {&off, &on}) { std::cerr << "DSPS"; for (auto& [s, k, f] : r->dsps) std::cerr << " (" << s << "," << k << "," << f << ")";
            std::cerr << " ROLE"; for (auto& [s, c] : r->roleRequests) std::cerr << " (" << s << "," << c << ")"; std::cerr << '\n'; }
    }
    check(off.dsps == on.dsps && off.roleRequests == on.roleRequests, "G2 DSP attachments and role channel-stream requests identical (topology unchanged)");
    check(off.ccLogs > 0 && off.ccSkipped == 0, "G5 OFF: AUDIO CC lines are logged");
    check(on.ccLogs == 0 && on.ccSkipped == off.ccLogs, "G5 ON: no AUDIO CC line, every one counted as skipped");
#if YAMAHA_PCM_HEADROOM
    check(off.headroomSkipped == 0 && on.headroomSkipped > 0, "G5 ON: headroom observer skipped per callback");
#endif
#if YAMAHA_ROLE_PCM_METERS
    check(!off.dsps.empty() && std::all_of(on.dsps.begin(), on.dsps.end(), [](const auto& d) { return std::get<1>(d) == 1 && std::get<2>(d) == BASS_DSP_READONLY; }),
          "debug flags: the read-only role meter DSPs are attached and stay attached with MINIMAL ON");
#endif
    tapChecks();

    // Concurrency: audio thread renders, scheduler thread plays, a third thread flips the flag. Must finish (TSan in the runner).
    {
        pa_mode::set(pa_mode::OPTIMIZED); mock_bass::history.clear(); mock_bass::logs.clear();
        BassMidiPlayer p; setup(p, font);
        std::atomic<bool> stop{false}; std::atomic<long> renders{0}, flips{0};
        std::thread audio([&] { std::vector<float> buf(256 * 2); while (!stop.load()) { p.render(buf.data(), 256); ++renders; } });
        std::thread toggler([&] { bool v = false; while (!stop.load()) { v = !v; diag_minimal::set(v); ++flips; std::this_thread::sleep_for(std::chrono::microseconds(200)); } });
        const auto t0 = std::chrono::steady_clock::now();
        play(p, 0);
        stop = true; audio.join(); toggler.join();
        const auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0).count();
        check(renders.load() > 0 && flips.load() > 0 && ms < 60000, "render + notes + flag flips finished (no deadlock)");
        std::cout << "DIAG_MINIMAL_CONCURRENCY renders=" << renders.load() << " flips=" << flips.load() << " ms=" << ms << '\n';
    }
    diag_minimal::set(false); pa_mode::set(pa_mode::LEGACY);
    std::cout << "DIAG MINIMAL NATIVE PASS checks=" << checks << " events=" << off.events.size() << " noteOn=" << notes << " noteOff=" << offs
              << " programs=" << programs << " other=" << other << " dsps=" << off.dsps.size() << " ccLogsOff=" << off.ccLogs
              << " ccSkippedOn=" << on.ccSkipped << " headroomSkippedOn=" << on.headroomSkipped << '\n';
    return 0;
}
