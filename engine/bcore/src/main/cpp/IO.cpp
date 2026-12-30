// Agent Phone: adapted for isolated guest execution.

#include "IO.h"
#include "Log.h"

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <vector>

jmethodID getAbsolutePathMethodId;

namespace {

struct Rule {
    char *targetPath;
    char *relocatePath;
    size_t targetLen;
};

std::mutex gRuleMutex;
std::vector<Rule> gRules;

// Pre-existing blocklist, previously duplicated in FileSystemHook's
// open/open64 replacements (which were never actually installed) and in
// the old IO::redirectPath(const char*). Kept verbatim in effect: these
// substrings fail with ENOENT instead of reaching the kernel. This is a
// substring heuristic, so a legitimate guest path containing e.g.
// "systemui" is also blocked; that false-positive risk is a documented
// residual of this slice, not silently widened or narrowed here.
bool isBlocked(const char *path) {
    return strstr(path, "resource-cache") != nullptr ||
           strstr(path, "@idmap") != nullptr ||
           strstr(path, ".frro") != nullptr ||
           strstr(path, "systemui") != nullptr;
}

// Prefix match with a path boundary: exact match, or the next character
// after the target is '/'. A target already ending in '/' matches any
// continuation.
bool matchesRule(const Rule &rule, const char *path, size_t pathLen) {
    if (pathLen < rule.targetLen) {
        return false;
    }
    if (strncmp(path, rule.targetPath, rule.targetLen) != 0) {
        return false;
    }
    if (pathLen == rule.targetLen) {
        return true;
    }
    if (rule.targetLen > 0 && rule.targetPath[rule.targetLen - 1] == '/') {
        return true;
    }
    return path[rule.targetLen] == '/';
}

}  // namespace

IO::PathResolution IO::resolvePath(const char *__path, char *buf, size_t bufLen) {
    if (__path == nullptr || __path[0] == '\0') {
        return {PathAction::kPassThrough, nullptr};
    }

    if (isBlocked(__path)) {
        return {PathAction::kBlock, nullptr};
    }

    // Already inside the virtual root: never redirect twice.
    if (strstr(__path, "/blackbox/") != nullptr) {
        return {PathAction::kPassThrough, nullptr};
    }

    const size_t pathLen = strlen(__path);
    std::lock_guard<std::mutex> lock(gRuleMutex);
    const Rule *best = nullptr;
    for (const Rule &rule : gRules) {
        if (matchesRule(rule, __path, pathLen) &&
            (best == nullptr || rule.targetLen > best->targetLen)) {
            best = &rule;
        }
    }
    if (best == nullptr) {
        return {PathAction::kPassThrough, nullptr};
    }

    const char *suffix = __path + best->targetLen;
    const int written = snprintf(buf, bufLen, "%s%s", best->relocatePath, suffix);
    if (written < 0 || static_cast<size_t>(written) >= bufLen) {
        return {PathAction::kOverflow, nullptr};
    }
    return {PathAction::kRedirect, buf};
}

jstring IO::redirectPath(JNIEnv *env, jstring path) {
    return BoxCore::redirectPathString(env, path);
}

jobject IO::redirectPath(JNIEnv *env, jobject path) {
    return BoxCore::redirectPathFile(env, path);
}

void IO::addRule(const char *targetPath, const char *relocatePath) {
    if (targetPath == nullptr || relocatePath == nullptr ||
        targetPath[0] == '\0' || relocatePath[0] == '\0') {
        ALOGE("IO::addRule ignoring empty rule");
        return;
    }
    std::lock_guard<std::mutex> lock(gRuleMutex);
    for (const Rule &rule : gRules) {
        if (strcmp(rule.targetPath, targetPath) == 0) {
            return;  // first registration wins, as in IOCore's Java map
        }
    }
    Rule rule;
    rule.targetPath = strdup(targetPath);
    rule.relocatePath = strdup(relocatePath);
    rule.targetLen = strlen(targetPath);
    if (rule.targetPath == nullptr || rule.relocatePath == nullptr) {
        ALOGE("IO::addRule out of memory for %s", targetPath);
        free(rule.targetPath);
        free(rule.relocatePath);
        return;
    }
    gRules.push_back(rule);
}

size_t IO::ruleCount() {
    std::lock_guard<std::mutex> lock(gRuleMutex);
    return gRules.size();
}

void IO::init(JNIEnv *env) {
    jclass tmpFile = env->FindClass("java/io/File");
    getAbsolutePathMethodId = env->GetMethodID(tmpFile, "getAbsolutePath", "()Ljava/lang/String;");
}
