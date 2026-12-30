// Agent Phone: adapted for isolated guest execution.
//
// Native path redirection rule table (AK-1 P0 slice 4).
//
// Rules are registered from Java (IOCore -> NativeCore.addIORule ->
// IO::addRule) before NativeCore.enableIO() installs the libc hooks in
// Hook/FileSystemHook.cpp. The Java layer (IOCore.redirectPath) and this
// native table hold the same rules; Java covers java.io callers, this table
// covers direct libc callers reached by the finite hook set documented in
// FileSystemHook.cpp. Neither layer is a complete filesystem virtualization:
// direct syscalls, io_uring, and libc-internal aliases bypass both.

#ifndef VIRTUALM_IO_H
#define VIRTUALM_IO_H

#include <jni.h>

#include <cstddef>
#include <list>
#include <iostream>
#include "BoxCore.h"

using namespace std;

class IO {
public:
    static void init(JNIEnv *env);

    struct RelocateInfo {
        const char *targetPath;
        const char *relocatePath;
    };

    // Registers one prefix rule. Both strings are copied; the caller keeps
    // ownership of the arguments. A duplicate targetPath is ignored (first
    // registration wins, matching IOCore's Java-side map).
    static void addRule(const char *targetPath, const char *relocatePath);

    enum class PathAction {
        // No rule and no blocklist hit: use the caller's path unchanged.
        kPassThrough,
        // A rule matched: PathResolution::path points into the caller's
        // buffer and holds the relocated path.
        kRedirect,
        // Blocklisted path (pre-existing resource-cache/idmap/frro/systemui
        // guard): caller must fail the operation with ENOENT, as the
        // original open/open64 block did.
        kBlock,
        // A rule matched but the relocated path does not fit the caller's
        // buffer: caller passes the original path through so the real
        // kernel result/error is preserved, and counts the overflow.
        kOverflow,
    };

    struct PathResolution {
        PathAction action;
        const char *path;  // valid only when action == kRedirect
    };

    // Resolves one path against the blocklist and rule table.
    //
    // Matching is longest-target-prefix with a path-boundary check: a rule
    // for "/data/data/<pkg>" matches that exact path and anything under it,
    // but not "/data/data/<pkg>2". This replaces the previous strstr
    // anywhere-match (which also matched mid-path occurrences) and mirrors
    // the Java PathMappingTable semantics (slice 1+2), so nested rules
    // (e.g. ".../lib" under the package rule) resolve the same way on
    // both layers. Identity (black) rules are registered Java-side only,
    // so native callers do not get that shadowing; see FileSystemHook.cpp
    // residuals.
    //
    // Paths already containing "/blackbox/" are never re-redirected.
    // Thread-safe; does not touch errno.
    static PathResolution resolvePath(const char *__path, char *buf, size_t bufLen);

    // Number of registered rules, for install-time diagnostics.
    static size_t ruleCount();

    static jstring redirectPath(JNIEnv *env, jstring path);

    static jobject redirectPath(JNIEnv *env, jobject path);
};

#endif
