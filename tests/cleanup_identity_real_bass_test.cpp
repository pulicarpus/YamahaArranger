// DIAGNOSTICS CLEANUP identity check with the REAL Linux BASS/BASSMIDI: renders a fixed Style-like tour and writes the PCM float stream
// and the routed BASSMIDI event trace. tools/test_cleanup_identity_real_bass.py builds it against this tree and against a reference
// tree (the code before the cleanup) with the same flags and requires both files to be bit-identical.
// Covered: measured balance active on ch11-14 (gain DSP writes PCM), keyboard + drums + six style parts, Main -> Fill -> Main voice
// changes, drum kit requests, CC7/CC11 changes, sampled-diagnostic notes, panic. Uses only APIs that exist before and after the cleanup.
#include "bassmidi_player.h"
#define main roleFixtureMain
#include "role_pcm_real_bass_test.cpp"
#undef main
#include <cmath>

class MeasuredBalanceTestAccess {   // same test-only injection as tests/measured_balance_real_bass_test.cpp
public:
    static void fingerprint(BassMidiPlayer& p, const std::string& path, const std::string& value) { p.percussionFingerprints_[path] = value; }
    static bool active(BassMidiPlayer& p, int ch) { return p.measuredBalance_[ch - 10].dsp && p.measuredBalance_[ch - 10].db != 0; }
};

int main(int argc, char** argv) {
    if (argc != 2) return 2;
    const std::string dir = argv[1];
    BassMidiPlayer p;
    const auto piano = font(dir, 0, 0, "Piano", -1), guitar = font(dir, 8, 1, "Guitar", 127), strings = font(dir, 0, 49, "Strings", -1);
    if (!p.loadMelody(piano) || !p.loadMelodyFallback(guitar) || !p.loadMelodyFallback(strings) ||
        !p.loadDrum(percussion_fixture::write(dir, "drums.sf2", 128, 0, true))) return 3;
    const std::string melody = "e8c7356159c200d945f13e113595ff06e7955779b0e9361709d9c7cdba164a82";
    MeasuredBalanceTestAccess::fingerprint(p, piano, melody); MeasuredBalanceTestAccess::fingerprint(p, guitar, melody);
    MeasuredBalanceTestAccess::fingerprint(p, strings, "de5b1404630840a2a897e77c6083e2231c5d1523e6571a8afd972a4f684d36ce");
    auto mainVoices = [&] {
        p.setChannelPreset(0, 0, 0, "Piano"); p.setChannelPreset(8, 128, 0, "StandardKit"); p.setChannelPreset(9, 128, 0, "StandardKit");
        p.setChannelPreset(10, 8 * 128, 1, "Guitar"); p.setChannelPreset(11, 0, 0, "Piano"); p.setChannelPreset(12, 8 * 128, 1, "Guitar");
        p.setChannelPreset(13, 0, 49, "Strings"); p.setChannelPreset(14, 0, 49, "Strings"); p.setChannelPreset(15, 0, 0, "Piano");
        for (int ch = 10; ch < 16; ++ch) p.setChannelMixer(ch, 70 + ch, 64, 100, 40, 0);
    };
    auto fillVoices = [&] {
        p.setChannelPreset(12, 0, 49, "Strings"); p.setChannelPreset(13, 0, 0, "Piano"); p.setChannelPreset(9, 128, 8, "RoomKit");
        p.setChannelMixer(12, 90, 50, 110, 30, 0); p.setChannelMixer(13, 60, 80, 90, 30, 0);
    };
    mainVoices();
    for (int ch = 11; ch <= 14; ++ch) if (!MeasuredBalanceTestAccess::active(p, ch)) return 4;
    p.setMasterGain(.4f);
    std::ofstream pcm(dir + "/pcm.bin", std::ios::binary);
    std::vector<float> block(512); double energy = 0; uint64_t frames = 0; long long id = 1;
    auto o = [&](int ch, int key, long long tick) { return AudioPathOrigin{ch, key, ch == 8 || ch == 9 ? 127 * 128 : 0, tick, id++, id % 7 == 0}; };
    const bool fill[] = {false, true, false, true, false, false};
    for (int s = 0; s < 6; ++s) {
        if (fill[s]) fillVoices(); else mainVoices();
        for (int step = 0; step < 32; ++step) {
            const long long tick = (s * 32 + step) * 240LL;
            p.noteOn(9, step % 4 == 0 ? 36 : 42, .8f, o(9, step % 4 == 0 ? 36 : 42, tick));
            if (step % 8 == 4) p.noteOn(8, 40, .9f, o(8, 40, tick));
            if (step % 4 == 0) p.noteOn(10, 36 + s % 3, .7f, o(10, 36, tick));
            p.noteOn(11, 60 + step % 3 * 4, .5f, o(11, 60, tick));
            if (step % 2 == 0) { p.noteOn(12, 55, .6f, o(12, 55, tick)); p.noteOn(12, 64, .6f, o(12, 64, tick)); }
            if (step % 8 == 0) { p.noteOn(13, 67, .5f, o(13, 67, tick)); p.noteOn(14, 72, .5f, o(14, 72, tick)); }
            if (step % 4 == 1) p.setChannelMixer(14, 70, 64, 60 + step * 2, 40, 0);
            if (step % 16 == 0) p.noteOn(0, 72, .6f, o(0, 72, tick));
            for (int r = 0; r < 3; ++r) { p.render(block.data(), 256); pcm.write(reinterpret_cast<const char*>(block.data()), block.size() * sizeof(float));
                for (float x : block) energy += double(x) * x; frames += 256; }
            p.noteOff(11, 60 + step % 3 * 4, o(11, 60, tick));
            if (step % 2 == 1) { p.noteOff(12, 55, o(12, 55, tick)); p.noteOff(12, 64, o(12, 64, tick)); }
            if (step % 4 == 3) p.noteOff(10, 36 + s % 3, o(10, 36, tick));
            if (step % 8 == 7) { p.noteOff(13, 67, o(13, 67, tick)); p.noteOff(14, 72, o(14, 72, tick)); }
            if (step % 16 == 15) p.noteOff(0, 72, o(0, 72, tick));
        }
    }
    p.allNotesOff();
    for (int r = 0; r < 40; ++r) { p.render(block.data(), 256); pcm.write(reinterpret_cast<const char*>(block.data()), block.size() * sizeof(float)); frames += 256; }
    pcm.close();
    { std::ofstream trace(dir + "/midi.bin", std::ios::binary); trace.write(reinterpret_cast<const char*>(eventTrace.data()), eventTrace.size() * sizeof(RoutedEvent)); }
    if (energy <= 0) return 5;
    std::cout << "CLEANUP_IDENTITY_REAL frames=" << frames << " rms=" << std::sqrt(energy / double(frames * 2)) << " midiEvents=" << eventTrace.size() << '\n';
    p.unload();
    return 0;
}
