#include "pa_diag_mode.h" // P-A experiment
#include "pb01_probe.h" // P-B0.1 targeted probes
#include "diag_minimal.h" // DIAGNOSTICS_MINIMAL
#include "pb1a_drum_bind_cache.h" // P-B1a experiment
#include <jni.h>
#include <memory>
#include <vector>
#include <android/log.h>
#include <cstdio>
#include <cstring>
#include <cctype>
#include <algorithm>
#include "audio_engine.h"
#include "style_parser.h"
namespace { std::unique_ptr<AudioEngine> g_engine; std::unique_ptr<StyleParser> g_lastParsedStyle; }
JavaVM* g_jvm=nullptr; jclass g_debugLogClass=nullptr; jmethodID g_debugLogAddMethod=nullptr;
static std::string sanitizeUtf8ForJni(const char* input) {
    if (!input) return {};
    const unsigned char* s = reinterpret_cast<const unsigned char*>(input);
    const size_t len = std::strlen(input);
    std::string out;
    out.reserve(len);
    for (size_t i = 0; i < len;) {
        const unsigned char c = s[i];
        if (c < 0x80) {
            out.push_back(static_cast<char>(c));
            ++i;
            continue;
        }
        size_t n = 0;
        if (c >= 0xC2 && c <= 0xDF) n = 2;
        else if (c >= 0xE0 && c <= 0xEF) n = 3;
        else if (c >= 0xF0 && c <= 0xF4) n = 4;
        bool valid = n > 0;
        if (valid && i + n <= len) {
            for (size_t j = 1; j < n; ++j) {
                if (s[i + j] < 0x80 || s[i + j] > 0xBF) { valid = false; break; }
            }
            if (valid && n == 3 && c == 0xE0 && s[i + 1] < 0xA0) valid = false;
            if (valid && n == 3 && c == 0xED && s[i + 1] >= 0xA0) valid = false;
            if (valid && n == 4 && c == 0xF0 && s[i + 1] < 0x90) valid = false;
            if (valid && n == 4 && c == 0xF4 && s[i + 1] > 0x8F) valid = false;
        }
        if (valid) {
            out.append(reinterpret_cast<const char*>(s + i), n);
            i += n;
        } else {
            // Yamaha SF2 metadata is sometimes Latin-1/Windows-1252 rather
            // than UTF-8 (for example a raw 0xDC byte). Convert that byte to
            // its UTF-8 U+00xx representation instead of feeding invalid
            // bytes into JNI NewStringUTF/CheckJNI.
            const unsigned int cp = c;
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
            ++i;
        }
    }
    return out;
}

extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeInitLogger(JNIEnv* env,jobject){env->GetJavaVM(&g_jvm);jclass localClass=env->FindClass("com/yourapp/yamahaarranger/ui/DebugLog");if(localClass==nullptr)return;g_debugLogClass=static_cast<jclass>(env->NewGlobalRef(localClass));g_debugLogAddMethod=env->GetStaticMethodID(g_debugLogClass,"add","(Ljava/lang/String;)V");}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeStart(JNIEnv*,jobject){if(!g_engine)g_engine=std::make_unique<AudioEngine>();return g_engine->start();}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeStop(JNIEnv*,jobject){if(g_engine)g_engine->stop();}
// DEVICE ROUTING V1
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetPreferredOutputDevice(JNIEnv*,jobject,jint id){if(!g_engine)g_engine=std::make_unique<AudioEngine>();g_engine->setPreferredDeviceId(id);}
extern "C" JNIEXPORT jint JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeActualOutputDevice(JNIEnv*,jobject){return g_engine?g_engine->actualDeviceId():0;}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeOutputDisconnected(JNIEnv*,jobject){return g_engine&&g_engine->outputDisconnected()?JNI_TRUE:JNI_FALSE;}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetInternalMuted(JNIEnv*,jobject,jboolean m){if(!g_engine)g_engine=std::make_unique<AudioEngine>();g_engine->setInternalMuted(m==JNI_TRUE);}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeNoteOn(JNIEnv* env,jobject,jint midiNote,jint rootNote,jfloat velocity,jobject sampleByteBuffer,jint sampleFrames,jint sampleRateHz){if(!g_engine)return;auto*data=static_cast<float*>(env->GetDirectBufferAddress(sampleByteBuffer));if(!data)return;g_engine->noteOn(midiNote,rootNote,velocity,data,static_cast<size_t>(sampleFrames),sampleRateHz);}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeNoteOff(JNIEnv*,jobject,jint midiNote){if(g_engine)g_engine->noteOff(midiNote);}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeAllNotesOff(JNIEnv*,jobject){if(g_engine)g_engine->allNotesOff();}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeLoadSoundFont(JNIEnv* env,jobject,jstring path){if(!g_engine)g_engine=std::make_unique<AudioEngine>();const char*cpath=env->GetStringUTFChars(path,nullptr);bool ok=g_engine->loadSoundFont(std::string(cpath));env->ReleaseStringUTFChars(path,cpath);return ok?JNI_TRUE:JNI_FALSE;}

extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeLoadMelodySoundFont(JNIEnv* env,jobject,jstring path){if(!g_engine)g_engine=std::make_unique<AudioEngine>();const char*cpath=env->GetStringUTFChars(path,nullptr);bool ok=g_engine->loadMelodySoundFont(std::string(cpath));env->ReleaseStringUTFChars(path,cpath);return ok?JNI_TRUE:JNI_FALSE;}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeLoadMelodyManualSoundFont(JNIEnv* env,jobject,jstring path){if(!g_engine)g_engine=std::make_unique<AudioEngine>();const char*cpath=env->GetStringUTFChars(path,nullptr);bool ok=g_engine->loadMelodyManualSoundFont(std::string(cpath));env->ReleaseStringUTFChars(path,cpath);return ok?JNI_TRUE:JNI_FALSE;}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeLoadMelodyFallbackSoundFont(JNIEnv* env,jobject,jstring path){if(!g_engine)g_engine=std::make_unique<AudioEngine>();const char*cpath=env->GetStringUTFChars(path,nullptr);bool ok=g_engine->loadMelodyFallbackSoundFont(std::string(cpath));env->ReleaseStringUTFChars(path,cpath);return ok?JNI_TRUE:JNI_FALSE;}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeLoadDrumSoundFont(JNIEnv* env,jobject,jstring path){if(!g_engine)g_engine=std::make_unique<AudioEngine>();const char*cpath=env->GetStringUTFChars(path,nullptr);bool ok=g_engine->loadDrumSoundFont(std::string(cpath));env->ReleaseStringUTFChars(path,cpath);return ok?JNI_TRUE:JNI_FALSE;}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeIsSoundFontLoaded(JNIEnv*,jobject){return(g_engine&&g_engine->isSoundFontLoaded())?JNI_TRUE:JNI_FALSE;}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeUnloadSoundFont(JNIEnv*,jobject){if(g_engine)g_engine->unloadSoundFont();}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSfNoteOn(JNIEnv*,jobject,jint midiNote,jfloat velocity){if(g_engine)g_engine->sfNoteOnChannel(0,midiNote,velocity);}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSfNoteOff(JNIEnv*,jobject,jint midiNote){if(g_engine)g_engine->sfNoteOffChannel(0,midiNote);}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSfNoteOnChannel(JNIEnv*,jobject,jint channel,jint midiNote,jfloat velocity){if(g_engine)g_engine->sfNoteOnChannel(channel,midiNote,velocity);}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSfNoteOffChannel(JNIEnv*,jobject,jint channel,jint midiNote){if(g_engine)g_engine->sfNoteOffChannel(channel,midiNote);}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetChannelPreset(JNIEnv*,jobject,jint channel,jint bank,jint program){if(g_engine)g_engine->sfSetChannelPreset(channel,bank,program);}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetChannelPresetWithName(JNIEnv* env,jobject,jint channel,jint bank,jint program,jstring voiceName){
    if(!g_engine) return;
    const char* name = voiceName ? env->GetStringUTFChars(voiceName, nullptr) : nullptr;
    g_engine->sfSetChannelPresetWithName(channel, bank, program, name ? std::string(name) : std::string());
    if(name) env->ReleaseStringUTFChars(voiceName, name);
}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetChannelMixer(JNIEnv*,jobject,jint channel,jint volume,jint pan,jint expression,jint reverbSend,jint chorusSend){if(g_engine)g_engine->sfSetChannelMixer(channel,volume,pan,expression,reverbSend,chorusSend);}

extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetChannelExpression(JNIEnv*,jobject,jint channel,jint expression){if(g_engine)g_engine->sfSetChannelExpression(channel,expression);}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetKeyboardSustain(JNIEnv*,jobject,jboolean enabled){if(g_engine)g_engine->sfSetKeyboardSustain(enabled==JNI_TRUE);}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetKeyboardReleaseTime(JNIEnv*,jobject,jint releaseTime){
    if(!g_engine) g_engine=std::make_unique<AudioEngine>();
    return g_engine->sfSetKeyboardReleaseTime(releaseTime) ? JNI_TRUE : JNI_FALSE;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeStopKeyboardPart(JNIEnv*,jobject,jint channel){return g_engine&&g_engine->sfStopKeyboardPart(channel)?JNI_TRUE:JNI_FALSE;}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetKeyboardPreset(JNIEnv*,jobject,jint channel,jlong fontId,jint bank,jint program){
    return g_engine && fontId > 0 && g_engine->sfSetKeyboardPreset(channel,static_cast<uint64_t>(fontId),bank,program) ? JNI_TRUE : JNI_FALSE;
}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetMasterGain(JNIEnv*,jobject,jfloat gain){if(g_engine)g_engine->sfSetMasterGain(gain);}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetInternalGainDb(JNIEnv*,jobject,jfloat db){if(g_engine)g_engine->sfSetInternalGainDb(db);}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeInternalGainReport(JNIEnv* env,jobject){return env->NewStringUTF(g_engine?g_engine->internalGainReport().c_str():"IGAIN engine_absent\n");}
extern "C" JNIEXPORT jfloat JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeMasterLevel(JNIEnv*,jobject){return g_engine?g_engine->masterLevel():0.0f;}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeInternalGainReset(JNIEnv*,jobject){if(g_engine)g_engine->internalGainResetStats();}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeGetSoundFontPresets(JNIEnv* env,jobject){
    if(!g_engine) return env->NewStringUTF("");
    const std::string presets = g_engine->sfPresetList();
    const std::string safePresets = sanitizeUtf8ForJni(presets.c_str());
    return env->NewStringUTF(safePresets.c_str());
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeKeyboardVoiceSnapshot(JNIEnv* env,jobject){
    return env->NewStringUTF(g_engine?sanitizeUtf8ForJni(g_engine->sfKeyboardVoiceSnapshot().c_str()).c_str():"KEYBOARD VOICE unavailable\n");
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeRightVoiceDiagnostic(JNIEnv* env,jobject){
    return env->NewStringUTF(g_engine?sanitizeUtf8ForJni(g_engine->sfRightVoiceDiagnostic().c_str()).c_str():"");
}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeResetRightVelocityStats(JNIEnv*,jobject){if(g_engine)g_engine->sfResetRightVelocityStats();}
extern "C" JNIEXPORT jbyteArray JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeDiagnosticKeyboardReleaseWav(JNIEnv* env,jobject,jint ch,jint key,jint velocity){
    const auto wav=g_engine?g_engine->sfDiagnosticKeyboardReleaseWav(ch,key,velocity):std::vector<unsigned char>{};
    auto result=env->NewByteArray(static_cast<jsize>(wav.size()));
    if(result&&!wav.empty())env->SetByteArrayRegion(result,0,wav.size(),reinterpret_cast<const jbyte*>(wav.data()));
    return result;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeKeyboardReleaseProbeReport(JNIEnv* env,jobject){
    return env->NewStringUTF(g_engine?sanitizeUtf8ForJni(g_engine->sfKeyboardReleaseProbeReport().c_str()).c_str():"RELEASE PCM unavailable\n");
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeDiagnosticDrumWav(JNIEnv* env,jobject,jint bank,jint pc,jint key,jint velocity){
    if(!g_engine) return env->NewByteArray(0);
    const auto wav=g_engine->sfDiagnosticDrumWav(bank,pc,key,velocity);
    auto result=env->NewByteArray(static_cast<jsize>(wav.size()));
    if(result && !wav.empty()) env->SetByteArrayRegion(result,0,wav.size(),reinterpret_cast<const jbyte*>(wav.data()));
    return result;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeGetNoteZoneReport(JNIEnv* env,jobject){
    if(!g_engine) return env->NewStringUTF("NOTE ZONES unavailable: audio engine absent\n");
    const auto report=g_engine->sfNoteZoneReport();
    return env->NewStringUTF(sanitizeUtf8ForJni(report.c_str()).c_str());
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeGetDrumCompatibilityReport(JNIEnv* env,jobject,jintArray histogram){
    if(!g_engine || !histogram) return env->NewStringUTF("DRUM COMPATIBILITY unavailable: engine or demand absent\n");
    const jsize n=env->GetArrayLength(histogram);
    if(n%5 || n>327680) return env->NewStringUTF("DRUM COMPATIBILITY unavailable: invalid demand length\n");
    std::vector<jint> values(n);
    env->GetIntArrayRegion(histogram,0,n,values.data());
    if(env->ExceptionCheck()) return nullptr;
    std::vector<drum_compat::Demand> demand;
    for(jsize i=0;i<n;i+=5) demand.push_back({values[i],values[i+1],values[i+2],values[i+3],values[i+4]});
    const auto report=g_engine->sfDrumCompatibilityReport(demand);
    return env->NewStringUTF(sanitizeUtf8ForJni(report.c_str()).c_str());
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeGetDrumCompatibilityComparison(JNIEnv* env,jobject,jintArray histogram,jintArray kits){
    if(!g_engine || !histogram || !kits) return env->NewStringUTF("DRUM COMPARE unavailable: engine/demand/candidates absent\n");
    const jsize n=env->GetArrayLength(histogram),k=env->GetArrayLength(kits);
    if(n%5 || n>327680 || k<2 || k>8 || k%2) return env->NewStringUTF("DRUM COMPARE unavailable: invalid input length\n");
    std::vector<jint> values(n),selected(k);
    if(n) env->GetIntArrayRegion(histogram,0,n,values.data());
    if(env->ExceptionCheck()) return nullptr;
    env->GetIntArrayRegion(kits,0,k,selected.data());
    if(env->ExceptionCheck()) return nullptr;
    std::vector<drum_compat::Demand> demand;
    for(jsize i=0;i<n;i+=5) demand.push_back({values[i],values[i+1],values[i+2],values[i+3],values[i+4]});
    std::vector<std::pair<int,int>> candidates;
    for(jsize i=0;i<k;i+=2) candidates.emplace_back(selected[i],selected[i+1]);
    const auto report=g_engine->sfDrumCompatibilityReport(demand,candidates);
    return env->NewStringUTF(sanitizeUtf8ForJni(report.c_str()).c_str());
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeGetDrumKitCoverage(JNIEnv* env,jobject,jintArray histogram){
    if(!g_engine) return env->NewStringUTF("DRUM KIT AUDIT unavailable: audio engine absent\n");
    if(!histogram) return env->NewStringUTF("DRUM KIT AUDIT unavailable: histogram absent\n");
    const jsize n=env->GetArrayLength(histogram);
    if(n%4 || n>131072) return env->NewStringUTF("DRUM KIT AUDIT unavailable: invalid histogram length\n");
    std::vector<jint> values(n);
    env->GetIntArrayRegion(histogram,0,n,values.data());
    if(env->ExceptionCheck()) return nullptr;
    std::vector<drum_audit::Hit> hits;
    for(jsize i=0;i<n;i+=4) hits.push_back({values[i],values[i+1],values[i+2],values[i+3]});
    const auto report=g_engine->sfDrumKitCoverage(hits);
    const auto safe=sanitizeUtf8ForJni(report.c_str());
    return env->NewStringUTF(safe.c_str());
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeParseStyle(JNIEnv* env,jobject,jbyteArray styBytes){/* SFF_DIALECT_METADATA_BEGIN */if(g_lastParsedStyle)g_lastParsedStyle->clearDialectMetadata();/* SFF_DIALECT_METADATA_END *//* SFF_CASM_METADATA_BEGIN */if(g_lastParsedStyle)g_lastParsedStyle->clearCasmSemanticMetadata();/* SFF_CASM_METADATA_END */if(styBytes==nullptr)return JNI_FALSE;jsize len=env->GetArrayLength(styBytes);std::vector<uint8_t>buf(len);env->GetByteArrayRegion(styBytes,0,len,reinterpret_cast<jbyte*>(buf.data()));g_lastParsedStyle=std::make_unique<StyleParser>();return g_lastParsedStyle->parse(buf.data(),buf.size())?JNI_TRUE:JNI_FALSE;}
/* SFF_DIALECT_METADATA_BEGIN */
extern "C" JNIEXPORT jint JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeGetDialectCode(JNIEnv*,jobject){return g_lastParsedStyle?static_cast<jint>(g_lastParsedStyle->dialect()):0;}
/* SFF_DIALECT_METADATA_END *//* SFF_CASM_METADATA_BEGIN */
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeGetCasmSemanticMetadata(JNIEnv* env,jobject){
    const std::string snapshot=g_lastParsedStyle?g_lastParsedStyle->casmSemanticProtocol():"S3\t1\t0\n";
    return env->NewStringUTF(snapshot.c_str());
}
/* SFF_CASM_METADATA_END */extern "C" JNIEXPORT jint JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeGetSectionCount(JNIEnv*,jobject){return g_lastParsedStyle?static_cast<jint>(g_lastParsedStyle->sections().size()):0;}
extern "C" JNIEXPORT jint JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeGetPpq(JNIEnv*,jobject){return g_lastParsedStyle?g_lastParsedStyle->ppq():480;}
extern "C" JNIEXPORT jdouble JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeGetDefaultTempoBpm(JNIEnv*,jobject){return g_lastParsedStyle?g_lastParsedStyle->defaultTempoBpm():120.0;}
extern "C" JNIEXPORT jobjectArray JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeGetSectionNames(JNIEnv* env,jobject){jclass stringClass=env->FindClass("java/lang/String");if(!g_lastParsedStyle)return env->NewObjectArray(0,stringClass,nullptr);const auto&sections=g_lastParsedStyle->sections();jobjectArray result=env->NewObjectArray(static_cast<jsize>(sections.size()),stringClass,nullptr);int i=0;for(const auto&[sec,data]:sections)env->SetObjectArrayElement(result,i++,env->NewStringUTF(styleSectionToString(sec).c_str()));return result;}
extern "C" JNIEXPORT jint JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeGetSectionLengthTicks(JNIEnv* env,jobject,jstring sectionName){if(!g_lastParsedStyle)return 0;const char*cstr=env->GetStringUTFChars(sectionName,nullptr);StyleSection sec=styleSectionFromString(cstr);env->ReleaseStringUTFChars(sectionName,cstr);auto it=g_lastParsedStyle->sections().find(sec);return it!=g_lastParsedStyle->sections().end()?static_cast<jint>(it->second.lengthTicks):0;}
extern "C" JNIEXPORT jint JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeGetPartCount(JNIEnv* env,jobject,jstring sectionName){if(!g_lastParsedStyle)return 0;const char*cstr=env->GetStringUTFChars(sectionName,nullptr);StyleSection sec=styleSectionFromString(cstr);env->ReleaseStringUTFChars(sectionName,cstr);auto it=g_lastParsedStyle->sections().find(sec);return it!=g_lastParsedStyle->sections().end()?static_cast<jint>(it->second.parts.size()):0;}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeGetPartName(JNIEnv* env,jobject,jstring sectionName,jint partIndex){if(!g_lastParsedStyle)return env->NewStringUTF("");const char*cstr=env->GetStringUTFChars(sectionName,nullptr);StyleSection sec=styleSectionFromString(cstr);env->ReleaseStringUTFChars(sectionName,cstr);auto it=g_lastParsedStyle->sections().find(sec);if(it==g_lastParsedStyle->sections().end()||partIndex<0||static_cast<size_t>(partIndex)>=it->second.parts.size())return env->NewStringUTF("");return env->NewStringUTF(it->second.parts[partIndex].name.c_str());}
// Packed event format: [tick,status,data1,data2,metaType,payloadLength,payloadByte...] repeated.
// Unlike the old implementation, this preserves CC, Program Change, Pitch Bend,
// Channel/Poly Pressure and SysEx instead of dropping everything except notes.
extern "C" JNIEXPORT jintArray JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeGetPartEvents(JNIEnv* env,jobject,jstring sectionName,jint partIndex){
    if(!g_lastParsedStyle)return env->NewIntArray(0);
    const char*cstr=env->GetStringUTFChars(sectionName,nullptr);StyleSection sec=styleSectionFromString(cstr);env->ReleaseStringUTFChars(sectionName,cstr);
    auto it=g_lastParsedStyle->sections().find(sec);
    if(it==g_lastParsedStyle->sections().end()||partIndex<0||static_cast<size_t>(partIndex)>=it->second.parts.size())return env->NewIntArray(0);
    const auto&events=it->second.parts[partIndex].events;
    std::vector<jint>flat;
    for(const auto&ev:events){
        flat.push_back(static_cast<jint>(ev.tick));
        flat.push_back(static_cast<jint>(ev.status));
        flat.push_back(static_cast<jint>(ev.data1));
        flat.push_back(static_cast<jint>(ev.data2));
        flat.push_back(static_cast<jint>(ev.metaType));
        flat.push_back(static_cast<jint>(ev.metaOrSysexData.size()));
        for(uint8_t b:ev.metaOrSysexData)flat.push_back(static_cast<jint>(b));
    }
    jintArray result=env->NewIntArray(static_cast<jsize>(flat.size()));
    if(!flat.empty())env->SetIntArrayRegion(result,0,static_cast<jsize>(flat.size()),flat.data());
    return result;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeGetPartCasm(JNIEnv* env,jobject,jstring sectionName,jint partIndex){if(!g_lastParsedStyle)return env->NewStringUTF("");const char*cstr=env->GetStringUTFChars(sectionName,nullptr);StyleSection sec=styleSectionFromString(cstr);env->ReleaseStringUTFChars(sectionName,cstr);auto it=g_lastParsedStyle->sections().find(sec);if(it==g_lastParsedStyle->sections().end()||partIndex<0||static_cast<size_t>(partIndex)>=it->second.parts.size())return env->NewStringUTF("");const auto&part=it->second.parts[partIndex];if(part.casmPolicies.empty())return env->NewStringUTF("");std::string out;for(size_t i=0;i<part.casmPolicies.size();++i){const auto&c=part.casmPolicies[i];if(i)out+=';';out+=std::to_string(c.sourceChannel)+"|"+std::to_string(c.destinationChannel)+"|"+c.voiceName+"|"+std::to_string(c.sourceChordRoot)+"|"+std::to_string(c.sourceChordType)+"|"+std::to_string(c.ntr)+"|"+std::to_string(c.ntt)+"|"+std::to_string(c.highKey)+"|"+std::to_string(c.noteLimitLow)+"|"+std::to_string(c.noteLimitHigh)+"|"+std::to_string(c.rtr)+"|"+std::to_string(c.bassOn?1:0)+"|"+std::to_string(c.chordMuteMask)+"|"+std::to_string(c.sourceNoteLow)+"|"+std::to_string(c.sourceNoteHigh);}return env->NewStringUTF(out.c_str());}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeFindCasm(JNIEnv* env,jobject,jbyteArray styBytes){jsize len=env->GetArrayLength(styBytes);std::vector<uint8_t>buf(len);env->GetByteArrayRegion(styBytes,0,len,reinterpret_cast<jbyte*>(buf.data()));std::string result;for(size_t i=0;i+8<=buf.size();++i){if(buf[i]=='C'&&buf[i+1]=='A'&&buf[i+2]=='S'&&buf[i+3]=='M'){uint32_t casmLen=(uint32_t(buf[i+4])<<24)|(uint32_t(buf[i+5])<<16)|(uint32_t(buf[i+6])<<8)|buf[i+7];char header[128];snprintf(header,sizeof(header),"CASM@%zu len=%u",i,casmLen);result+=header;result+="\n";size_t casmEnd=std::min(buf.size(),i+8+size_t(casmLen));result+="Chunks: ";for(size_t j=i+8;j+4<=casmEnd;++j){if(buf[j]>='A'&&buf[j]<='Z'&&buf[j+1]>='A'&&buf[j+2]>='A'&&buf[j+3]>='A'&&buf[j+3]<='Z'){char chunk[24];snprintf(chunk,sizeof(chunk),"%.4s@%zu ",reinterpret_cast<const char*>(&buf[j]),j-i);result+=chunk;}}result+="\n";break;}}if(result.empty())result="CASM NOT FOUND";return env->NewStringUTF(result.c_str());}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeExtractVoiceMap(JNIEnv* env,jobject,jbyteArray styBytes){jsize len=env->GetArrayLength(styBytes);std::vector<uint8_t>buf(len);env->GetByteArrayRegion(styBytes,0,len,reinterpret_cast<jbyte*>(buf.data()));std::string result;size_t casmStart=0;uint32_t casmLen=0;for(size_t i=0;i+8<=buf.size();++i){if(buf[i]=='C'&&buf[i+1]=='A'&&buf[i+2]=='S'&&buf[i+3]=='M'){casmStart=i;casmLen=(uint32_t(buf[i+4])<<24)|(uint32_t(buf[i+5])<<16)|(uint32_t(buf[i+6])<<8)|buf[i+7];break;}}if(casmLen==0)return env->NewStringUTF("");size_t casmEnd=std::min(buf.size(),casmStart+8+size_t(casmLen));for(size_t i=casmStart;i+4<casmEnd;){if(buf[i]=='C'&&buf[i+1]=='t'&&buf[i+2]=='b'&&buf[i+3]=='2'){i+=4;int skip=0;while(i<casmEnd&&skip<8&&buf[i]!='/'){i++;skip++;}if(i>=casmEnd||buf[i]!='/')continue;i++;if(i>=casmEnd)continue;int partNum=buf[i++];while(i<casmEnd&&(buf[i]==0||buf[i]==' '))i++;size_t nameStart=i;while(i<casmEnd&&(std::isalnum(buf[i])||buf[i]=='-'||buf[i]=='_'||buf[i]=='.'||buf[i]=='+'||buf[i]=='@'))i++;if(i>nameStart&&partNum>=1&&partNum<=16){std::string voiceName(reinterpret_cast<const char*>(buf.data()+nameStart),i-nameStart);bool allDigits=true;for(char c:voiceName){if(!std::isdigit((unsigned char)c)){allDigits=false;break;}}if(!allDigits&&voiceName.length()<32)result+=std::to_string(partNum)+":"+voiceName+";";}continue;}i++;}return env->NewStringUTF(result.c_str());}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_style_NativeStyleBridge_nativeDumpMarkers(JNIEnv* env,jobject,jbyteArray styBytes){jsize len=env->GetArrayLength(styBytes);std::vector<uint8_t>buf(len);env->GetByteArrayRegion(styBytes,0,len,reinterpret_cast<jbyte*>(buf.data()));std::string result;for(size_t i=0;i+3<buf.size();++i){if(buf[i]==0xFF&&(buf[i+1]==0x06||buf[i+1]==0x01)){uint8_t vlen=buf[i+2];if(vlen>0&&i+3+vlen<=buf.size()){std::string text(reinterpret_cast<const char*>(buf.data()+i+3),vlen);bool ok=true;for(char c:text){if(c<32||c>126){ok=false;break;}}if(ok&&text.size()>2&&text.size()<60)result+="["+text+"] ";}}}return env->NewStringUTF(result.c_str());}


// Diagnostic metadata accompanies the same native NOTE_ON; no extra MIDI event.
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSfNoteOnStyleChannel(
    JNIEnv* env, jobject, jint channel, jint note, jfloat velocity, jint sourceChannel,
    jint sourceNote, jint styleBank, jlong tick, jlong id, jboolean sampled, jlong chordId, jint operation) {
    if (g_engine) g_engine->sfNoteOnStyleChannel(channel, note, velocity,
        AudioPathOrigin{sourceChannel, sourceNote, styleBank, tick, id, sampled == JNI_TRUE, chordId, operation});
    else if (sampled == JNI_TRUE && g_debugLogClass && g_debugLogAddMethod) {
        char message[160];
        snprintf(message, sizeof(message), "AUDIO PATH id=%lld ch=%d note=%d NOTE_ON_SENT=0 reason=native_engine_absent", static_cast<long long>(id), channel, note);
        jstring text = env->NewStringUTF(message);
        env->CallStaticVoidMethod(g_debugLogClass, g_debugLogAddMethod, text);
        env->DeleteLocalRef(text);
    }
}


extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSfNoteOffStyleChannel(
    JNIEnv*,jobject,jint channel,jint note,jint sourceChannel,jint sourceNote,jint bank,jlong tick,jlong id,jlong chordId,jint operation) {
    if(g_engine) g_engine->sfNoteOffStyleChannel(channel,note,AudioPathOrigin{sourceChannel,sourceNote,bank,tick,id,false,chordId,operation});
}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeArmChordDiagnostic(JNIEnv*,jobject) {
    if(g_engine) g_engine->sfArmChordDiagnostic();
}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeStopChordDiagnostic(JNIEnv*,jobject) {
    if(g_engine) g_engine->sfStopChordDiagnostic();
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeChordDiagnosticReport(JNIEnv* env,jobject) {
    const auto report=g_engine ? g_engine->sfChordDiagnosticReport() : "CHORD NATIVE unavailable: engine absent\n";
    return env->NewStringUTF(sanitizeUtf8ForJni(report.c_str()).c_str());
}

extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeMarkChordDiagnostic(JNIEnv*,jobject,jlong id) {
    if(g_engine) g_engine->sfMarkChordDiagnostic(id);
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeCompactChordDiagnosticReport(JNIEnv* env,jobject) {
    const auto report=g_engine ? g_engine->sfCompactChordDiagnosticReport() : "CHORD NATIVE unavailable: engine absent\n";
    return env->NewStringUTF(sanitizeUtf8ForJni(report.c_str()).c_str());
}

extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeShadowDrumSnapshot(JNIEnv* env,jobject) {
    const std::string report=g_engine?g_engine->sfShadowDrumSnapshot():"GEN value=0\n";
    return env->NewStringUTF(report.c_str());
}

extern "C" JNIEXPORT jlong JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeMarkPcmSession(JNIEnv*,jobject,jint mask,jint known,jlong changes,jlong last){
    return g_engine?g_engine->markPcmSession({mask,known,static_cast<uint64_t>(changes),static_cast<uint64_t>(last)}):0;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativePcmSessionReport(JNIEnv* env,jobject,jint mask,jint known,jlong changes,jlong last){
    const auto text=g_engine?g_engine->pcmSessionReport({mask,known,static_cast<uint64_t>(changes),static_cast<uint64_t>(last)}):std::string("PCM_SESSION status=UNAVAILABLE engine_not_started\n");
    return env->NewStringUTF(text.c_str());
}

extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeDrumChannelSelection(JNIEnv* env,jobject,jint channel){
    const auto text=g_engine?g_engine->drumChannelSelection(channel):std::string("UNOBSERVED");
    return env->NewStringUTF(text.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetDrumABMode(JNIEnv*,jobject,jboolean resolved){return g_engine && g_engine->setDrumABMode(resolved);}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeBindDrumManual(JNIEnv* env,jobject,jint ch,jlong fontId,jint bank,jint pc,jstring section){
    if(!g_engine)return JNI_FALSE;
    const char* b=env->GetStringUTFChars(section,nullptr);
    const bool ok=g_engine->bindDrumManual(ch,static_cast<uint64_t>(fontId),bank,pc,b);env->ReleaseStringUTFChars(section,b);return ok?JNI_TRUE:JNI_FALSE;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeBindDrumAB(JNIEnv* env,jobject,jint ch,jstring fp,jint bank,jint pc,jstring section){
    if(!g_engine || !fp || !section)return false;
    const char* a=env->GetStringUTFChars(fp,nullptr);const char* b=env->GetStringUTFChars(section,nullptr);
    const bool ok=g_engine->bindDrumAB(ch,a,bank,pc,b);env->ReleaseStringUTFChars(fp,a);env->ReleaseStringUTFChars(section,b);return ok;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeLatencyReport(JNIEnv* env,jobject){const auto s=g_engine?g_engine->latencyReport():std::string("LATENCY_NATIVE engine_absent\n");return env->NewStringUTF(sanitizeUtf8ForJni(s.c_str()).c_str());}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeLatencyReset(JNIEnv*,jobject){if(g_engine)g_engine->latencyReset();}
// P-A EXPERIMENT: per-note diagnostic mode (0 LEGACY default, 1 OPTIMIZED). Global atomic; valid with or without an engine.
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetPaDiagnosticMode(JNIEnv*,jobject,jint m){pa_mode::set(m);}
extern "C" JNIEXPORT jint JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativePaDiagnosticMode(JNIEnv*,jobject){return pa_mode::mode.load();}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativePaReset(JNIEnv*,jobject){if(g_engine)g_engine->paResetCounters();else pa_mode::resetCounters();}
// P-B0.1 TARGETED PROBES (observer only). Role: 1 scheduler, 2 main/UI, 3 other (audio is set by render itself).
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativePbSetEnabled(JNIEnv*,jobject,jboolean e){pb01::enabled.store(e==JNI_TRUE?1:0);}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativePbEnabled(JNIEnv*,jobject){return pb01::on()?JNI_TRUE:JNI_FALSE;}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetDiagMinimal(JNIEnv*,jobject,jboolean e){diag_minimal::set(e==JNI_TRUE);} // DIAG_MINIMAL
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeDiagMinimal(JNIEnv*,jobject){return diag_minimal::active()?JNI_TRUE:JNI_FALSE;} // DIAG_MINIMAL
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativePbSetThreadRole(JNIEnv*,jobject,jint r){pb01::role=(r>=1&&r<=3)?r:3;}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativePbVoiceWindow(JNIEnv*,jobject,jboolean start,jlong kotlinNs){pb01::windowEdge(pb01::voiceWin,pb01::RoleSched,start==JNI_TRUE,uint64_t(kotlinNs<0?0:kotlinNs),0);}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativePbChordWindow(JNIEnv*,jobject,jboolean start,jlong kotlinNs,jlong replacements){pb01::windowEdge(pb01::chordWin,pb01::RoleMain,start==JNI_TRUE,uint64_t(kotlinNs<0?0:kotlinNs),uint64_t(replacements<0?0:replacements));}
// P-B1a EXPERIMENT: skip identical, still-verified Drum AB rebinds (default OFF = legacy).
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativePb1aSetDrumBindCache(JNIEnv*,jobject,jboolean e){pb1a::set(e==JNI_TRUE);}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativePb1aDrumBindCache(JNIEnv*,jobject){return pb1a::on()?JNI_TRUE:JNI_FALSE;}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetSourceTiered(JNIEnv*,jobject,jboolean tiered){if(g_engine)g_engine->setSourceTiered(tiered);}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativePinChannelPreset(JNIEnv*,jobject,jint ch,jlong id,jint bank,jint pc){return g_engine && g_engine->pinChannelPreset(ch,static_cast<uint64_t>(id),bank,pc);}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeFontPdta(JNIEnv* env,jobject,jlong id){const auto s=g_engine?g_engine->fontPdta(static_cast<uint64_t>(id)):std::string();return env->NewStringUTF(s.c_str());}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeChannelBinding(JNIEnv* env,jobject,jint ch){const auto s=g_engine?g_engine->channelBinding(ch):std::string();return env->NewStringUTF(sanitizeUtf8ForJni(s.c_str()).c_str());}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeDrumABReport(JNIEnv* env,jobject){const auto s=g_engine?g_engine->drumABReport():"DRUM_AB engine_absent";return env->NewStringUTF(sanitizeUtf8ForJni(s.c_str()).c_str());}

extern "C" JNIEXPORT jint JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSetBufferMode(JNIEnv*,jobject,jint mode){return g_engine?g_engine->setBufferMode(mode):-1;}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeBufferStatus(JNIEnv* env,jobject){const auto s=g_engine?g_engine->bufferStatus():std::string("BUFFER engine_absent\n");return env->NewStringUTF(sanitizeUtf8ForJni(s.c_str()).c_str());}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeBufferTick(JNIEnv*,jobject){if(g_engine)g_engine->bufferTick();}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeRightOnsetReport(JNIEnv* env,jobject,jint channel,jint key){const auto s=g_engine?g_engine->sfRightOnsetReport(channel,key):std::string("ONSET engine_absent\n");return env->NewStringUTF(sanitizeUtf8ForJni(s.c_str()).c_str());}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeArmLiveOnset(JNIEnv*,jobject){return g_engine&&g_engine->sfArmLiveOnset()?JNI_TRUE:JNI_FALSE;}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeLiveOnsetStatus(JNIEnv* env,jobject){const auto s=g_engine?g_engine->sfLiveOnsetStatus():std::string("engine_absent");return env->NewStringUTF(sanitizeUtf8ForJni(s.c_str()).c_str());}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeLiveOnsetReport(JNIEnv* env,jobject){const auto s=g_engine?g_engine->sfLiveOnsetReport():std::string("LIVE ONSET engine_absent\n");return env->NewStringUTF(sanitizeUtf8ForJni(s.c_str()).c_str());}

// METRONOME (see metronome_engine.h). All calls are lock-free; nothing here touches BASSMIDI, the synth mutex or MIDI.
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeMetronomeConfigure(JNIEnv*,jobject,jboolean enabled,jint mode,jboolean running,jint bpmX100,jint numerator,jint denominator,jint volumePermille){
    if(!g_engine)g_engine=std::make_unique<AudioEngine>();
    g_engine->metronomeEngine().configure(enabled==JNI_TRUE,mode,running==JNI_TRUE,bpmX100,numerator,denominator,volumePermille);
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeMetronomePush(JNIEnv*,jobject,jlong targetNs,jint level,jint generation){
    return(g_engine&&g_engine->metronomeEngine().push(uint64_t(targetNs),level,uint32_t(generation)))?JNI_TRUE:JNI_FALSE;
}
extern "C" JNIEXPORT jint JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeMetronomeGeneration(JNIEnv*,jobject){return g_engine?jint(g_engine->metronomeEngine().generation()):0;}
extern "C" JNIEXPORT jint JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeMetronomeBumpGeneration(JNIEnv*,jobject){if(!g_engine)return 0;g_engine->metronomeEngine().bumpGeneration();return jint(g_engine->metronomeEngine().generation());}
/** Packed beat counter for the visual indicator: (beatSeq << 2) | lastLevel. */
extern "C" JNIEXPORT jlong JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeMetronomeBeat(JNIEnv*,jobject){if(!g_engine)return 0;auto&m=g_engine->metronomeEngine();return jlong((m.beatSeq()<<2)|uint64_t(m.lastLevel()&3));}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeMetronomeReport(JNIEnv* env,jobject){const auto s=g_engine?g_engine->metronomeReport():std::string("METRONOME engine_absent\n");return env->NewStringUTF(sanitizeUtf8ForJni(s.c_str()).c_str());}

// MIDI SONG (V1A): raw channel messages for the Song's own BASSMIDI stream (never the keyboard/Style stream).
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSongEvents(JNIEnv* env,jobject,jbyteArray data,jint length){
    if(!g_engine||!data||length<=0) return JNI_FALSE;
    const jsize n=env->GetArrayLength(data); if(length>n) return JNI_FALSE;
    std::vector<uint8_t> bytes(static_cast<size_t>(length));
    env->GetByteArrayRegion(data,0,length,reinterpret_cast<jbyte*>(bytes.data()));
    return g_engine->songEvents(bytes.data(),bytes.size())?JNI_TRUE:JNI_FALSE;
}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSongReset(JNIEnv*,jobject){if(g_engine)g_engine->songReset();}
extern "C" JNIEXPORT void JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSongSetActive(JNIEnv*,jobject,jboolean active){if(g_engine)g_engine->songSetActive(active==JNI_TRUE);}
// SONG MIXER (V1A.2): a loaded SF2 preset on one Song channel (Song stream only), and the live readback per Song channel.
extern "C" JNIEXPORT jint JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSongSetChannelVoice(JNIEnv*,jobject,jint channel,jlong fontId,jint bank,jint program){
    return g_engine?g_engine->songSetChannelVoice(channel,static_cast<uint64_t>(fontId),bank,program):-1;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSongChannelReport(JNIEnv* env,jobject){
    const auto s=g_engine?g_engine->songChannelReport():std::string("SONGCH engine_absent\n");
    return env->NewStringUTF(sanitizeUtf8ForJni(s.c_str()).c_str());
}
// V1C fix: recorded-take voice routes for the Song stream, and the live engine's resolved preset per channel.
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSongSetVoiceRoute(JNIEnv*,jobject,jint channel,jint msb,jint lsb,jint program,jlong fontId,jint bank,jint sourceProgram){
    return g_engine&&g_engine->songSetVoiceRoute(channel,msb,lsb,program,static_cast<uint64_t>(fontId),bank,sourceProgram)?JNI_TRUE:JNI_FALSE;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeChannelResolvedSource(JNIEnv* env,jobject,jint channel){
    const auto s=g_engine?g_engine->channelResolvedSource(channel):std::string();
    return env->NewStringUTF(sanitizeUtf8ForJni(s.c_str()).c_str());
}
// MIDI SONG: one complete setup SysEx (XG / GS / GM) for the Song stream only; validated again natively.
extern "C" JNIEXPORT jboolean JNICALL Java_com_yourapp_yamahaarranger_audio_NativeAudioBridge_nativeSongSysEx(JNIEnv* env,jobject,jbyteArray data,jint length){
    if(!g_engine||!data||length<=0||length>256) return JNI_FALSE;
    const jsize n=env->GetArrayLength(data); if(length>n) return JNI_FALSE;
    std::vector<uint8_t> bytes(static_cast<size_t>(length));
    env->GetByteArrayRegion(data,0,length,reinterpret_cast<jbyte*>(bytes.data()));
    return g_engine->songSysEx(bytes.data(),bytes.size())?JNI_TRUE:JNI_FALSE;
}

