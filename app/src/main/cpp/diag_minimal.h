#pragma once
// DIAGNOSTICS_MINIMAL EXPERIMENT (Stage 1, observer-only; diagnostics/DIAGNOSTICS_MINIMAL_STAGE1.md).
// One runtime flag, default OFF, switched only while the Style is stopped (Kotlin DiagMinimal enforces it).
// ON skips native diagnostic work that only observes:
//   - the "AUDIO CC" log line in send() (logcat + JNI DebugLog.add while the synth mutex is held);
//   - the read-only role PCM meter tap body (level + headroom consume); the channel stream and the DSP stay attached;
//   - the PCM headroom observer blocks in render() and measuredBalanceTap(). measuredBalanceTap's ramp.process (gain) always runs.
// It never gates a BASSMIDI event, controller state, preset/bank request, stream or DSP creation, measured balance gain,
// percussion lanes, the audio_path NOTE ON/OFF ledger (deferred: M3/M4) or the latency/xrun probes.
// Hot-path cost: one relaxed load (+ one relaxed add on the skipped path). No allocation, no lock, no logging.
#include <atomic>
#include <cstdint>
#include <sstream>
#include <string>

namespace diag_minimal {
inline std::atomic<int> on{0};
inline std::atomic<uint64_t> ccLogsSkipped{0};       // send(): AUDIO CC lines not logged
inline std::atomic<uint64_t> tapBlocksSkipped{0};    // rolePcmTap(): blocks not consumed
inline std::atomic<uint64_t> headroomSkipped{0};     // render(): callbacks without the headroom observer
inline std::atomic<uint64_t> switches{0};

inline bool active() { return on.load(std::memory_order_relaxed) != 0; }
inline void set(bool value) { const int v = value ? 1 : 0; if (on.exchange(v) != v) switches.fetch_add(1); }
inline void skippedCcLog() { ccLogsSkipped.fetch_add(1, std::memory_order_relaxed); }
inline void skippedTap() { tapBlocksSkipped.fetch_add(1, std::memory_order_relaxed); }
inline void skippedHeadroom() { headroomSkipped.fetch_add(1, std::memory_order_relaxed); }
inline void resetCounters() { ccLogsSkipped = 0; tapBlocksSkipped = 0; headroomSkipped = 0; }

inline std::string report() {
    std::ostringstream out;
    out << "DIAG_MINIMAL_NATIVE on=" << on.load() << " ccLogsSkipped=" << ccLogsSkipped.load()
        << " rolePcmTapBlocksSkipped=" << tapBlocksSkipped.load() << " headroomCallbacksSkipped=" << headroomSkipped.load()
        << " switchesSinceStart=" << switches.load()
        << " ledger=KEPT(M3/M4 deferred) streamsAndDsp=UNCHANGED measuredBalanceGain=ALWAYS (counters since RESET LATENCY)\n";
    return out.str();
}
}  // namespace diag_minimal
