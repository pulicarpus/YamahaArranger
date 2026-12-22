#pragma once
// Test-only android/log.h: reports every log line to a hook, so a test can check whether the synth mutex is held at that moment.
#include <cstdarg>
#include <cstdio>
#include <functional>
#include <string>
constexpr int ANDROID_LOG_INFO=1;
namespace lock_probe { inline std::function<void(const std::string&)> onLog; }
inline int __android_log_print(int, const char*, const char* fmt, ...) {
    char buf[2048]; va_list args; va_start(args,fmt); vsnprintf(buf,sizeof(buf),fmt,args); va_end(args);
    if (lock_probe::onLog) lock_probe::onLog(buf);
    return 0;
}
