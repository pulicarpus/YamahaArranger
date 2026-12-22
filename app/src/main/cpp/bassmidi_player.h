#pragma once
#include <string>
#include <mutex>
#include <array>
#include <vector>
#include <memory>
#include <atomic>
#include "right_voice_diag.h"
#include "onset_probe.h"
#include "audio_path_diagnostic.h"
#include "sf2_pdta_fingerprint.h"
#include "role_pcm_meter.h"
// MEASURED_BALANCE_BEGIN
#include "measured_balance_profiles.h"
// HEADROOM_OBSERVER_BEGIN
#include "pcm_headroom.h"
#include "pcm_session.h"
// HEADROOM_OBSERVER_END

// MEASURED_BALANCE_END

// PCM_PATH_OBSERVER_BEGIN
#if YAMAHA_ROLE_PCM_METERS
#include "pcm_path_evidence.h"
#endif
// PCM_PATH_OBSERVER_END

#include "chord_change_diagnostic.h"
#include "sf2_zone_diagnostic.h"
#include "drum_kit_audit.h"
#include "percussion_fidelity_policy.h"
#include "drum_compatibility_report.h"
#include "drum_compatibility_comparison.h"
#include <bass.h>
#include <bassmidi.h>

class BassMidiPlayer {
public:
    BassMidiPlayer();
    ~BassMidiPlayer();
    bool load(const std::string& path);
    bool loadMelody(const std::string& path);
    bool loadMelodyFallback(const std::string& path, bool manualOnly = false);
    bool loadDrum(const std::string& path);
    void unload();
    bool isLoaded() const { return stream_ != 0 && (melodyFont_ != 0 || drumFont_ != 0); }
    bool isMelodyLoaded() const { return stream_ != 0 && melodyFont_ != 0; }
    bool isDrumLoaded() const { return stream_ != 0 && drumFont_ != 0; }
    void render(float* out, int numFrames);
    // MIDI SONG (V1A): a separate 16-channel BASSMIDI stream owned by the Song player, fed raw MIDI bytes (channel messages only;
    // SysEx is filtered by the caller). It never touches stream_ (keyboard + Style). Created lazily on the first Song event.
    bool songEvents(const uint8_t* data, size_t length);
    void songReset();                 // NOTESOFF + sustain 0 on the Song stream's 16 channels only
    void songSetActive(bool active);  // decode the Song stream while active, then a release tail
    bool songSysEx(const uint8_t* data, size_t length); // ONE complete XG/GS/GM setup SysEx (F0..F7) for the Song stream only
    // SONG MIXER (V1A.2): a loaded SF2 preset on one Song channel (Song stream only). fontId 0 = clear.
    // Returns -1 preset not found (nothing changed), 0 mapped (not yet confirmed by readback), 1 verified, 2 cleared.
    int songSetChannelVoice(int channel, uint64_t fontId, int bank, int program);
    std::string songChannelReport() const;  // live preset per Song channel (readback), for the mixer diagnostics
    // V1C fix: a recorded take's voice routes (file Bank MSB/LSB/Program on one Song channel -> the loaded SF2 preset the live engine used).
    // channel < 0 clears all. Returns false if the preset is not loaded now.
    bool songSetVoiceRoute(int channel, int msb, int lsb, int program, uint64_t fontId, int bank, int sourceProgram);
    // The loaded SF2 preset the keyboard/Style stream really plays on [channel] (readback): "fontId\x1fsf2\x1fbank\x1fprogram\x1fname" or "".
    std::string channelResolvedSource(int channel) const;
    void noteOn(int channel, int key, float velocity, const AudioPathOrigin& origin = {});
    void noteOff(int channel, int key, const AudioPathOrigin& origin = {});
    void armChordDiagnostic();
    void stopChordDiagnostic();
    void markChordDiagnostic(int64_t id);
    std::string compactChordDiagnosticReport() const;
    std::string chordDiagnosticReport() const;
    void allNotesOff();
    bool stopKeyboardPart(int channel);
    void setChannelPreset(int channel, int bank, int program, const std::string& voiceName = {});
    bool setKeyboardPreset(int channel, uint64_t fontId, int bank, int program);
    void setChannelMixer(int channel, int volume, int pan, int expression, int reverbSend, int chorusSend);
    void setChannelExpression(int channel, int expression);
    void setKeyboardSustain(bool enabled);
    bool setKeyboardReleaseTime(int releaseTime);
    void setMasterGain(float gain);
    std::string presetList() const;
    std::string keyboardVoiceSnapshot() const;
    // RIGHT A/B diagnostic: read-only backend readback + forwarded-velocity histogram.
    std::string rightVoiceDiagnostic() const;
    // Offline onset of the selected RIGHT preset (isolated decoder; call only while the style is stopped).
    std::string onsetReport(int channel,int key);
    // Path A vs B: capture the first 500 ms the LIVE stream renders for the next RIGHT NOTE_ON and compare it with an
    // isolated decode of the same preset/key/velocity/controllers. Diagnostic; idle unless armed.
    bool armLiveOnset();
    std::string liveOnsetStatus() const;   // idle | armed | capturing | ready (lock-free)
    std::string liveOnsetReport();         // builds the comparison once the capture is ready
    void resetRightVelocityStats();
    std::vector<unsigned char> diagnosticKeyboardReleaseWav(int channel,int key,int velocity);
    std::string keyboardReleaseProbeReport() const;
    std::string shadowDrumSnapshot() const;
    std::vector<unsigned char> diagnosticDrumWav(int bank,int pc,int key,int velocity);
    std::string noteZoneReport() const;
    uint64_t markPcmSession(pcm_session::Controls controls);
    std::string drumChannelSelection(int channel) const; // R22 cached metadata only
    bool setDrumABMode(bool resolved);
    bool bindDrumAB(int channel,const std::string& pdta,int bank,int pc,const std::string& section);
    bool bindDrumManual(int channel,uint64_t fontId,int bank,int pc,const std::string& section);
    std::string drumABReport() const;
    // CPV read-only per-channel binding snapshot for the Style Voice Inspector.
    std::string channelBinding(int channel) const;
    void setSourceTiered(bool tiered);
    // CPV manual override: exact font/bank/program on one melodic style channel (4..15, not 8/9).
    // fontId 0 removes the pin. Returns the native readback result.
    bool pinChannelPreset(int channel, uint64_t fontId, int bank, int program);
    std::string fontPdta(uint64_t fontId) const;
    std::string pcmSessionReport(pcm_session::Controls controls) const;
    std::string drumKitCoverage(const std::vector<drum_audit::Hit>& hits) const;
    std::string drumCompatibilityReport(const std::vector<drum_compat::Demand>& demand, const std::vector<std::pair<int,int>>& comparisonKits = {}) const;
private:
    struct BrowserPreset {
        uint64_t fontId;
        HSOUNDFONT font;
        std::string role, file, name;
        int bank, nativeBank, program;
    };
    struct KeyboardPreset {
        uint64_t fontId = 0;
        int bank = 0, program = 0;
        bool verified = false;
    };
    std::vector<BrowserPreset> browserPresets_;
    std::array<KeyboardPreset, 4> keyboardPresets_{};
    uint64_t nextFontId_ = 1, melodyFontId_ = 0, drumFontId_ = 0;
    int keyboardReleaseTime_ = 64;
    bool applyKeyboardRelease(int onlyChannel = -1);
    void refreshBrowserPresets();
    const BrowserPreset* keyboardPreset(const KeyboardPreset& selection) const;
    bool restoreKeyboardPresets(int onlyChannel = -1);
    friend class VoiceReleaseTestAccess;
    struct KeyboardEvidence {
        uint64_t ons=0, sent=0, offs=0;
        int key=-1, velocity=0, release=64;
        BASS_MIDI_FONT actual{};
        bool needsReadback=true, notePresetVerified=false;
    };
    std::array<KeyboardEvidence,4> keyboardEvidence_{};
    std::array<right_voice_diag::VelocityHist,3> rightForwardedHist_{};
    // Live onset capture (0 idle, 1 armed, 2 capturing, 3 ready). Written under mutex_; the audio callback only
    // does a relaxed load per block and a bounded memcpy while capturing.
    std::atomic<int> liveCapture_{0};
    std::vector<float> liveBuf_;
    size_t liveFrames_=0;
    int liveChannel_=-1, liveKey_=-1, liveVelocity_=0;
    onset_probe::Controllers liveCtl_{};
    std::string liveReport_;
    void beginLiveCapture(int channel,int key,int velocity);
    void appendLiveCapture(const float* out,int numFrames);
    std::string keyboardReleaseProbeReport_;
    struct ChannelState {
        int bankMsb = 0;
        int bankLsb = 0;
        int melodySource = 0;
        int melodySourceBank = -1;
        int melodySourceProgram = -1;
        std::string melodySourceName;
        std::string requestedVoiceName;
        std::string resolverReason; // U0 observation only; never used by selection.
        int program = 0;
        bool drum = false;
        bool initialized = false;
    };
    struct DrumPresetEntry {
        int bank = 0;
        int program = 0;
    };
    struct NormalizedBankMap {
        int rawBank = 0;
        int virtualBank = 0;
        int midiMsb = 0;
        int midiLsb = 0;
    };
    struct MelodicPresetEntry {
        int bank = 0;
        int program = 0;
        std::string name;
    };
    struct SecondaryMelody {
        HSOUNDFONT font = 0;
        uint64_t fontId = 0;
        bool manualOnly = false;
        std::string path;
        std::string bassPath;
        std::vector<MelodicPresetEntry> presets;
        std::vector<NormalizedBankMap> banks;
    };
    std::vector<SecondaryMelody> secondaryMelodies_;
    std::map<std::string,sf2_pdta::Result> pdtaFingerprints_;
    bool ensureEngine();
    bool loadRole(const std::string& path, bool drum);
    bool applyFonts();
    bool publishedFontTableIntact() const;
    std::vector<BASS_MIDI_FONTEX2> publishedFontMaps_;
    // TRANSITION: previous channel-specific mappings kept so that sounding notes survive a voice change (see appendVoiceTails)
    static constexpr int kVoiceTailsPerChannel = 6;
    bool keepVoiceTails_ = false;
    void appendVoiceTails(std::vector<BASS_MIDI_FONTEX2>& cfg) const;
    struct PartPresence {
        uint64_t attempts=0, sent=0, familyOrMapRejected=0, engineUnavailable=0, sendFailed=0, zeroController=0, presetMapFailures=0;
        int lastKey=-1, lastVelocity=-1;
    };
    std::array<PartPresence,16> partPresence_{};
    pcm_session::Counters pcmSessionNotes_;
    // Passive measurements: no voice isolation, no calibration or gain writes.
    struct VelocityEvidence {uint64_t count=0,sum=0,squares=0;int minimum=128,maximum=0;};
    std::array<VelocityEvidence,16> styleVelocityEvidence_{};
    uint64_t pcmSamples_=0,pcmClipped_=0,pcmNonfinite_=0;
// PCM_PATH_OBSERVER_BEGIN
#if YAMAHA_ROLE_PCM_METERS
    pcm_path::Decode pcmDecode_;
#endif
// PCM_PATH_OBSERVER_END


// HEADROOM_OBSERVER_BEGIN
#if YAMAHA_PCM_HEADROOM
    pcm_headroom::Meter headroom_;
    pcm_session::Meter pcmSession_;
#endif
// HEADROOM_OBSERVER_END
    double pcmEnergy_=0;float pcmPeak_=0;

    struct RolePcmWindow {
// PCM_PATH_OBSERVER_BEGIN
#if YAMAHA_ROLE_PCM_METERS
        uint64_t decodeCallsAtStart=0,decodeCallsAtLastNote=0;
#endif
// PCM_PATH_OBSERVER_END

        HSOUNDFONT font=0;int rawBank=-1,nativeBank=-1,pc=-1;
        std::string path,fingerprint,preset,request;
        uint64_t start=0,end=0,generation=0;
        bool closed=false,readbackAttempted=false,verified=false,priorTailsPossible=false;
        BASS_MIDI_FONT actual{};
        role_pcm::Level level;role_pcm::Input input;
    };
    struct RolePcmMeter {
// HEADROOM_OBSERVER_BEGIN
#if YAMAHA_PCM_HEADROOM
        pcm_headroom::Level blockPost;
#endif
// HEADROOM_OBSERVER_END

        HSTREAM stream=0;HDSP dsp=0;int current=-1,count=0,error=0;
        uint64_t omittedWindows=0;
        std::array<RolePcmWindow,8> windows{};
    };

// MEASURED_BALANCE_BEGIN
    struct MeasuredBalance {
// HEADROOM_OBSERVER_BEGIN
#if YAMAHA_PCM_HEADROOM
        pcm_headroom::Level blockPre;float blockGainMin=1,blockGainMax=1;
#endif
// HEADROOM_OBSERVER_END

        HSTREAM stream=0;HDSP dsp=0;int error=0;
        measured_balance::Ramp ramp;
        float db=0;std::string fingerprint,evidence="NONE";
    };
    std::array<MeasuredBalance,6> measuredBalance_{};
    static void CALLBACK measuredBalanceTap(HDSP,DWORD,void*,DWORD,void*);
    void updateMeasuredBalance(int channel);
    void clearMeasuredBalance();
    friend class MeasuredBalanceTestAccess; // native fixture injection; no runtime API
// MEASURED_BALANCE_END
    std::array<RolePcmMeter,6> rolePcmMeters_{}; // melodic destinations 10..15 only
    static void CALLBACK rolePcmTap(HDSP,DWORD,void*,DWORD,void*);
    void updateRolePcmMeter(int channel); // configuration only, never NOTE_ON/render
    void closeRolePcmWindows();
    void clearRolePcmMeters();
    void observeRolePcmNote(int channel,int key,int velocity,bool sent,const AudioPathOrigin&,int cc7,int cc11);
    void observeRolePcmController(int channel,DWORD event,DWORD param);
    static std::string rolePcmReport(const std::array<RolePcmMeter,6>& meters,
        const std::map<std::string,std::shared_ptr<const sf2_zones::Inventory>>& inventories,uint64_t samples);

    void refreshMelodicChannels();
    void invalidateMelodicChannels();
    bool normalizeMelodySf2(const std::string& sourcePath, const std::string& outputPath);
    bool send(int channel, DWORD event, DWORD param);
    void logAudioPath(int channel, int key, int velocity, bool sent, int error,
                      const AudioPathOrigin& origin, const char* reason, uint64_t now);
    std::array<audio_path::Channel, 16> audioDiagnostics_{};
    uint64_t fontMappingGeneration_ = 0;
    chord_diagnostic::Capture chordCapture_;
    uint64_t chordMidiOrder_=0;
    void captureChordState(const char* stage,int channel,int key,int velocity,int sent,int error,
                           const AudioPathOrigin& origin={},DWORD event=0,DWORD param=0);
    std::map<std::string, sf2_zones::Inventory> drumZoneInventories_;
    std::array<std::array<std::string, 128>, 2> drumZoneSignatures_{};
    void auditNoteZone(int channel,int key,int velocity,bool sent,const AudioPathOrigin& origin);
    struct NoteZoneObservation {
        std::string header;
        std::shared_ptr<const sf2_zones::Inventory> inventory;
        int bank=0,pc=0,key=0,velocity=0;
    };
    std::map<std::string, std::shared_ptr<const sf2_zones::Inventory>> melodicZoneInventories_;
    std::map<std::string,NoteZoneObservation> noteZoneRows_;
    bool noteZoneLimit_=false;
    void preloadCurrentPreset(int channel);
    void rebuildDrumPresetCache(const std::string& path,
                                std::vector<DrumPresetEntry>& cache);
    void rebuildMelodyPresetCache(const std::string& path);
    bool findMelodicPreset(int requestedBank, int requestedProgram,
                           const std::string& voiceName, int& sourceBank, int& sourceProgram,
                           std::string& matchedName, int& sourceFont, std::string* diagnosticReason=nullptr) const;
    bool findDrumPreset(const std::string& path, int requestedProgram,
                        int& sourceBank, int& sourceProgram) const;
    // New bounded, drum-only compatible substitutions. Old Stage 3 remains absent.
    struct PercussionLane {
        HSTREAM stream=0; uint64_t generation=0; int requestedPc=-1;
        std::array<percussion_fidelity::Candidate,128> routes{};
        std::array<int,128> groups{};
        std::array<bool,128> actualVerified{};
        std::array<uint64_t,128> legacyLifetimeFrames{};
        std::array<percussion_fidelity::Owners,128> owners{};
        uint64_t mappedOns=0,legacyOns=0,failedOns=0,overflowOns=0,chokes=0;
    };
    std::array<PercussionLane,2> percussionLanes_{};
    std::vector<percussion_fidelity::Candidate> percussionCandidates_;
    std::vector<percussion_fidelity::Candidate> percussionAllCandidates_;
    std::map<std::string,std::string> percussionFingerprints_;
    uint64_t percussionGeneration_=0,percussionRenderedFrames_=0;
    void retirePercussionStreams();
    void rebuildPercussionCatalog(); // only on paused SF2 load/import
    void preparePercussionLane(int channel,int requestedPc);
    void mirrorPercussionController(int channel,DWORD event,DWORD param);
    bool percussionOn(int channel,int key,int velocity,const AudioPathOrigin& origin,bool& accepted);
    bool percussionOff(int channel,int key,const AudioPathOrigin& origin);
    void renderPercussion(float* out,int frames);
    HSTREAM stream_ = 0;
    HSTREAM songStream_ = 0;                       // MIDI SONG stream (see songEvents)
    HSOUNDFONT songFontsMelody_ = 0, songFontsDrum_ = 0;
    std::atomic<bool> songActive_{false};
    std::atomic<int> songTailFrames_{0};
    std::vector<float> songScratch_;
    struct SongPin { uint64_t fontId = 0; int bank = 0, program = 0; };
    SongPin songPins_[16];
    struct SongRoute { int channel, msb, lsb, program; uint64_t fontId; int bank, sourceProgram; };
    std::vector<SongRoute> songRoutes_;
    bool songMapDirty_ = false;
    bool ensureSongStreamLocked();
    void renderSong(float* out, int numFrames);
    HSOUNDFONT melodyFont_ = 0;
    HSOUNDFONT drumFont_ = 0;
    bool bassInitialized_ = false;
    mutable std::mutex mutex_;
    int sampleRate_ = 48000;
    int interpolation_ = 2;
    int voices_ = 1000;
    float soundFontVolume_ = 0.90f;
    // R22 observations are never read by selection or rendering.
    struct DrumABBinding { HSOUNDFONT font=0; int rawBank=-1,nativeBank=-1,pc=-1; std::string pdta,section; bool verified=false; };
    bool drumABResolved_=false;
    bool sourceTiered_=false; // CPV: primary SF2 outranks secondaries
    struct ChannelPin { uint64_t fontId=0; int bank=-1, program=-1; std::string name, path; bool active=false, verified=false; };
    std::array<ChannelPin,16> channelPins_{};
    uint64_t drumABGeneration_=0;
    std::array<DrumABBinding,2> drumABBindings_{};
    struct DrumSelectionObservation { uint64_t generation=0; int bank=-1,pc=-1; std::string path,pdta,name,reason; };
    uint64_t drumSelectionGeneration_=0;
    std::array<DrumSelectionObservation,16> drumSelections_{};
    std::array<ChannelState, 16> channels_{};
    std::vector<DrumPresetEntry> melodyDrumPresetCache_;
    std::vector<DrumPresetEntry> drumDrumPresetCache_;
    std::vector<MelodicPresetEntry> melodyPresetCache_;
    std::vector<NormalizedBankMap> normalizedBanks_;
    std::string melodyPath_;
    std::string melodyBassPath_;
    std::string drumPath_;
};
