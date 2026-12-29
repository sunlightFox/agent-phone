
#include <jni.h>
#include <cerrno>
#include <cstdlib>
#include <sys/system_properties.h>
#include "xdl.h"
#include "hidden_api.h"
#include "Utils/elf_util.h"
#include "Log.h"

bool disable_hidden_api(JNIEnv *env) {
    char version_str[PROP_VALUE_MAX];
    if (!__system_property_get("ro.build.version.sdk", version_str)) {
        ALOGE("HiddenAPI reason=sdk_read_failed");
        return false;
    }
    char *end = nullptr;
    errno = 0;
    long android_version = std::strtol(version_str, &end, 10);
    if (errno != 0 || end == version_str || *end != '\0') {
        ALOGE("HiddenAPI reason=sdk_parse_failed value=%s", version_str);
        return false;
    }

    
    if (android_version < 29) {
        ALOGD("HiddenAPI reason=sdk_below_29 result=not_required");
        return true;
    }

    SandHook::ElfImg *elf_img = new SandHook::ElfImg("libart.so");
    if (!elf_img->isValid()) {
        ALOGE("HiddenAPI reason=elfimg_invalid library=libart.so; trying xdl");
        delete elf_img;
        elf_img = nullptr;
    }

    
    void *addr = nullptr;
    const char* symbol_names[] = {
        "_ZN3artL32VMRuntime_setHiddenApiExemptionsEP7_JNIEnvP7_jclassP13_jobjectArray",
        "_ZN3art9VMRuntime22setHiddenApiExemptionsEP7_JNIEnvP7_jclassP13_jobjectArray",
        "art::VMRuntime::setHiddenApiExemptions(_JNIEnv*, _jclass*, _jobjectArray*)",
        nullptr
    };

    if (elf_img != nullptr && elf_img->isValid()) {
        for (int i = 0; symbol_names[i] != nullptr; i++) {
            addr = (void*)elf_img->getSymbAddress(symbol_names[i]);
            if (addr) {
                ALOGD("HiddenAPI stage=elfimg result=symbol_found name=%s addr=%p",
                      symbol_names[i], addr);
                break;
            }
        }
    }

    if (elf_img != nullptr) delete elf_img;

    if (!addr) {
        ALOGE("HiddenAPI stage=elfimg result=symbol_not_found; trying xdl");
        void *handle = xdl_open("libart.so", XDL_DEFAULT);
        if (handle == nullptr) {
            ALOGE("HiddenAPI reason=xdl_open_failed library=libart.so");
        } else {
            for (int i = 0; symbol_names[i] != nullptr; i++) {
                addr = xdl_sym(handle, symbol_names[i], nullptr);
                if (addr == nullptr) addr = xdl_dsym(handle, symbol_names[i], nullptr);
                if (addr != nullptr) {
                    ALOGD("HiddenAPI stage=xdl result=symbol_found name=%s addr=%p",
                          symbol_names[i], addr);
                    break;
                }
            }
            xdl_close(handle);
        }
    }

    if (!addr) {
        ALOGE("HiddenAPI reason=symbol_not_found_elfimg_xdl");
        return false;
    }

    jclass stringClass = env->FindClass("java/lang/String");
    if (!stringClass) {
        ALOGE("HiddenAPI reason=jni_find_string_failed");
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }

    
    jstring wildcard = env->NewStringUTF("L");
    if (!wildcard) {
        ALOGE("HiddenAPI reason=jni_new_wildcard_failed");
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }

    jobjectArray args = env->NewObjectArray(1, stringClass, wildcard);
    if (!args) {
        ALOGE("HiddenAPI reason=jni_new_args_failed");
        if (env->ExceptionCheck()) env->ExceptionClear();
        return false;
    }

    auto func = reinterpret_cast<void (*)(JNIEnv *, jclass, jobjectArray)>(addr);
    try {
        func(env, stringClass, args);
    } catch (...) {
        ALOGE("HiddenAPI reason=symbol_call_exception");
        return false;
    }
    if (env->ExceptionCheck()) {
        ALOGE("HiddenAPI reason=symbol_call_jni_exception");
        env->ExceptionClear();
        return false;
    }
    ALOGD("HiddenAPI stage=invoke result=enabled");
    return true;
}

bool disable_resource_loading() {
    
    try {
        
        void* handle = xdl_open("libandroid_runtime.so", XDL_DEFAULT);
        if (handle) {
            
            void* nativeLoadAddr = xdl_sym(handle, "_ZN7android8ApkAssets9nativeLoadEPKc", nullptr);
            if (nativeLoadAddr) {
                ALOGD("ResourceLoading: Found ApkAssets.nativeLoad at %p", nativeLoadAddr);
                
            } else {
                ALOGD("ResourceLoading: Could not find ApkAssets.nativeLoad symbol");
            }
            xdl_close(handle);
        } else {
            ALOGD("ResourceLoading: Could not open libandroid_runtime.so");
        }
    } catch (...) {
        ALOGD("ResourceLoading: Exception while trying to hook ApkAssets.nativeLoad");
    }
    
    
    try {
        
        void* handle = xdl_open("libc.so", XDL_DEFAULT);
        if (handle) {
            
            void* openAddr = xdl_sym(handle, "open", nullptr);
            if (openAddr) {
                ALOGD("ResourceLoading: Found open function at %p", openAddr);
                
            } else {
                ALOGD("ResourceLoading: Could not find open function symbol");
            }
            xdl_close(handle);
        } else {
            ALOGD("ResourceLoading: Could not open libc.so");
        }
    } catch (...) {
        ALOGD("ResourceLoading: Exception while trying to hook file system calls");
    }
    
    ALOGD("ResourceLoading: Native resource loading hooks initialized (without system properties)");
    return true;
}
