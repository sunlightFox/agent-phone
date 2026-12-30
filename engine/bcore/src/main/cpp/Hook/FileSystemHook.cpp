// Agent Phone: adapted for isolated guest execution.
//
// Finite native path hook (AK-1 P0 slice 4).
//
// Before this slice, FileSystemHook::init() only resolved libc open/open64
// via xdl and never installed any hook, so the replacements below were dead
// code and native callers bypassed the IO rule table entirely. This slice
// installs Dobby inline hooks on a finite set of libc entry points and
// routes their path argument through IO::resolvePath (blocklist + rule
// table). Inline-hooking the libc symbols (rather than patching each
// image's PLT/GOT) covers guest .so files loaded later as well as the
// stub's own code; rules only match guest paths, so host paths pass
// through unchanged apart from the pre-existing blocklist.
//
// Coverage matrix (direct libc callers only):
//   open, open64, __open_2          block + redirect
//   openat, openat64, __openat_2    block + redirect for absolute paths
//                                   and AT_FDCWD; a relative path with a
//                                   real dirfd passes through untouched
//                                   (counted), since resolving it would
//                                   need the dirfd's own path
//   stat, stat64, lstat, lstat64    block + redirect
//   fstatat, fstatat64              same dirfd rule as openat
//   access                          block + redirect
//   faccessat                       same dirfd rule as openat
//   readlink                        block + redirect of the link path;
//                                   the returned target is the real one
//   readlinkat                      same dirfd rule as openat
// On LP64 several *64 symbols are aliases of the plain symbol (same
// address); installation dedupes by address and counts them as
// alias-covered instead of double-hooking.
//
// Explicitly NOT covered (residuals, by design of this finite slice):
//   - fopen/fopen64 and other libc functions that reach the kernel via
//     hidden internal aliases (__openat etc.) instead of the public PLT
//     symbols above.
//   - fortify __*_chk variants other than __open_2/__openat_2
//     (e.g. __stat_chk-style entry points), syscall() and raw svc,
//     io_uring, and io paths inside the linker/ART that never call libc
//     path APIs.
//   - mkdir/unlink/rename/chmod/truncate/opendir/dlopen path handling:
//     guest native code using those on un-redirected guest paths still
//     hits the host filesystem view. Java-layer callers remain covered
//     by IOCore/UnixFileSystemHook as before.
//   - Java identity (black) rules, e.g. /sdcard/Pictures shadowing the
//     /sdcard rule, are registered Java-side only; native callers follow
//     the broader redirect instead.
//   - /proc/self/maps, smaps, stat, exe, fd/*: intentionally not
//     redirected or fabricated; they show the real stub process. Only
//     cmdline/status get real-consistency treatment (see IOCore.proc).
//
// Failure semantics: a symbol that cannot be resolved or hooked is
// counted and logged, and that entry point keeps its real behavior. When
// an original call fails, its errno is preserved across counter/logging
// work and returned untouched. Blocked paths fail with ENOENT, matching
// the original open/open64 block. Diagnostic counters are process-local
// atomics surfaced through logcat (install summary, first few events per
// function, then every 1024th redirect); there is no JNI readout in this
// slice.
//
// ABI limit: Dobby ships only arm64-v8a/armeabi-v7a static archives in
// this tree and bcore's abiFilters is arm64-v8a only, so this code is
// built into the arm64 libblackbox.so from source. The x86_64 emulator
// flavor borrows a prebuilt libblackbox.so and does NOT contain these
// hooks until an x86_64 Dobby archive / source build exists.

#include "FileSystemHook.h"
#include "IO.h"
#include "Log.h"
#include "xdl.h"

#include <fcntl.h>
#include <stdarg.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>

#include <atomic>
#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <cstring>

extern "C" int DobbyHook(void *address, void *replace_call, void **origin_call);

namespace {

enum class Fn : size_t {
    kOpen,
    kOpen64,
    kOpen2,
    kOpenAt,
    kOpenAt64,
    kOpenAt2,
    kStat,
    kStat64,
    kLstat,
    kLstat64,
    kFstatAt,
    kFstatAt64,
    kAccess,
    kFAccessAt,
    kReadlink,
    kReadlinkAt,
    kCount,
};

const char *const kFnNames[] = {
        "open",     "open64",   "__open_2",  "openat",    "openat64", "__openat_2",
        "stat",     "stat64",   "lstat",     "lstat64",   "fstatat",  "fstatat64",
        "access",   "faccessat", "readlink", "readlinkat",
};

struct Counters {
    std::atomic<uint64_t> calls{0};
    std::atomic<uint64_t> redirected{0};
    std::atomic<uint64_t> blocked{0};
    std::atomic<uint64_t> overflow{0};
    std::atomic<uint64_t> relativePassthrough{0};
    std::atomic<uint64_t> failedAfterRedirect{0};
};

Counters gCounters[static_cast<size_t>(Fn::kCount)];
std::atomic<uint64_t> gInstallFailures{0};
std::atomic<uint64_t> gAliasCovered{0};
std::atomic<bool> gInstalled{false};

// Reentrancy guard: logging or allocation inside a replacement must never
// recurse into path resolution. A re-entered call goes straight to the
// original with its path untouched.
thread_local int gDepth = 0;

struct DepthGuard {
    bool reentered;
    DepthGuard() : reentered(gDepth > 0) { ++gDepth; }
    ~DepthGuard() { --gDepth; }
};

constexpr size_t kPathBufLen = 4096;
// Log the first few redirect/block events per function, then stay quiet
// except for a periodic redirect summary, so a guest opening its data
// files in a loop does not flood logcat or slow the hot path.
constexpr uint64_t kLogFirstEvents = 8;
constexpr uint64_t kLogEveryRedirects = 1024;

Counters &counters(Fn fn) {
    return gCounters[static_cast<size_t>(fn)];
}

// Resolves `path` for one hooked call. Returns the path to hand to the
// original function (the caller's own pointer or `buf`), or nullptr when
// the call must fail with ENOENT (blocked). `redirected` reports whether
// a rule rewrote the path, for failure accounting.
const char *resolveForCall(Fn fn, const char *path, char *buf, size_t bufLen,
                           bool *redirected) {
    *redirected = false;
    if (path == nullptr) {
        return path;  // let the original produce its real EFAULT
    }
    const IO::PathResolution resolution = IO::resolvePath(path, buf, bufLen);
    Counters &c = counters(fn);
    switch (resolution.action) {
        case IO::PathAction::kBlock: {
            const uint64_t n = c.blocked.fetch_add(1) + 1;
            if (n <= kLogFirstEvents) {
                ALOGD("FileSystemHook: %s blocked %s (blocked=%llu)",
                      kFnNames[static_cast<size_t>(fn)], path,
                      static_cast<unsigned long long>(n));
            }
            return nullptr;
        }
        case IO::PathAction::kRedirect: {
            *redirected = true;
            const uint64_t n = c.redirected.fetch_add(1) + 1;
            if (n <= kLogFirstEvents || n % kLogEveryRedirects == 0) {
                ALOGD("FileSystemHook: %s redirect %s -> %s (redirected=%llu)",
                      kFnNames[static_cast<size_t>(fn)], path, resolution.path,
                      static_cast<unsigned long long>(n));
            }
            return resolution.path;
        }
        case IO::PathAction::kOverflow: {
            const uint64_t n = c.overflow.fetch_add(1) + 1;
            if (n <= kLogFirstEvents) {
                ALOGE("FileSystemHook: %s relocated path too long for %s, "
                      "passing original through (overflow=%llu)",
                      kFnNames[static_cast<size_t>(fn)], path,
                      static_cast<unsigned long long>(n));
            }
            return path;
        }
        case IO::PathAction::kPassThrough:
            return path;
    }
    return path;
}

// For *at entry points: absolute paths ignore dirfd in the kernel, and
// AT_FDCWD relative paths resolve against the cwd (blocklist still
// applies; absolute-prefix rules simply won't match). A relative path
// with a real dirfd is passed through untouched and counted.
bool shouldResolveAt(Fn fn, int dirfd, const char *path) {
    if (path == nullptr || path[0] == '/' || dirfd == AT_FDCWD) {
        return true;
    }
    counters(fn).relativePassthrough.fetch_add(1);
    return false;
}

// Runs one hooked call: resolves, invokes `call` with the effective path,
// preserves the original errno across accounting, and returns its result.
template <typename Call>
auto runHooked(Fn fn, const char *path, Call &&call) -> decltype(call(path)) {
    using Result = decltype(call(path));
    Counters &c = counters(fn);
    c.calls.fetch_add(1);
    DepthGuard guard;
    if (guard.reentered || path == nullptr) {
        return call(path);
    }
    char buf[kPathBufLen];
    bool redirected = false;
    const char *effective = resolveForCall(fn, path, buf, sizeof(buf), &redirected);
    if (effective == nullptr) {
        errno = ENOENT;
        return static_cast<Result>(-1);
    }
    Result result = call(effective);
    const int savedErrno = errno;
    if (result == static_cast<Result>(-1) && redirected) {
        const uint64_t n = c.failedAfterRedirect.fetch_add(1) + 1;
        if (n <= kLogFirstEvents) {
            ALOGD("FileSystemHook: %s redirected %s -> %s failed errno=%d "
                  "(failedAfterRedirect=%llu)",
                  kFnNames[static_cast<size_t>(fn)], path, effective, savedErrno,
                  static_cast<unsigned long long>(n));
        }
    }
    errno = savedErrno;
    return result;
}

template <typename Call>
auto runHookedAt(Fn fn, int dirfd, const char *path, Call &&call) -> decltype(call(path)) {
    if (!shouldResolveAt(fn, dirfd, path)) {
        counters(fn).calls.fetch_add(1);
        return call(path);
    }
    return runHooked(fn, path, static_cast<Call &&>(call));
}

using OpenFn = int (*)(const char *, int, ...);
using Open2Fn = int (*)(const char *, int);
using OpenAtFn = int (*)(int, const char *, int, ...);
using OpenAt2Fn = int (*)(int, const char *, int);
using StatFn = int (*)(const char *, void *);
using FstatAtFn = int (*)(int, const char *, void *, int);
using AccessFn = int (*)(const char *, int);
using FAccessAtFn = int (*)(int, const char *, int, int);
using ReadlinkFn = ssize_t (*)(const char *, char *, size_t);
using ReadlinkAtFn = ssize_t (*)(int, const char *, char *, size_t);

OpenFn orig_open = nullptr;
OpenFn orig_open64 = nullptr;
Open2Fn orig___open_2 = nullptr;
OpenAtFn orig_openat = nullptr;
OpenAtFn orig_openat64 = nullptr;
OpenAt2Fn orig___openat_2 = nullptr;
StatFn orig_stat = nullptr;
StatFn orig_stat64 = nullptr;
StatFn orig_lstat = nullptr;
StatFn orig_lstat64 = nullptr;
FstatAtFn orig_fstatat = nullptr;
FstatAtFn orig_fstatat64 = nullptr;
AccessFn orig_access = nullptr;
FAccessAtFn orig_faccessat = nullptr;
ReadlinkFn orig_readlink = nullptr;
ReadlinkAtFn orig_readlinkat = nullptr;

bool needsMode(int flags) {
    return (flags & O_CREAT) != 0 || (flags & O_TMPFILE) == O_TMPFILE;
}

int openImpl(Fn fn, OpenFn orig, const char *pathname, int flags, mode_t mode) {
    if (orig == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHooked(fn, pathname, [&](const char *path) {
        return needsMode(flags) ? orig(path, flags, mode) : orig(path, flags);
    });
}

int openAtImpl(Fn fn, OpenAtFn orig, int dirfd, const char *pathname, int flags,
               mode_t mode) {
    if (orig == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHookedAt(fn, dirfd, pathname, [&](const char *path) {
        return needsMode(flags) ? orig(dirfd, path, flags, mode)
                                : orig(dirfd, path, flags);
    });
}

int new_open(const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (needsMode(flags)) {
        va_list args;
        va_start(args, flags);
        mode = va_arg(args, mode_t);
        va_end(args);
    }
    return openImpl(Fn::kOpen, orig_open, pathname, flags, mode);
}

int new_open64(const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (needsMode(flags)) {
        va_list args;
        va_start(args, flags);
        mode = va_arg(args, mode_t);
        va_end(args);
    }
    return openImpl(Fn::kOpen64, orig_open64, pathname, flags, mode);
}

int new___open_2(const char *pathname, int flags) {
    if (orig___open_2 == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHooked(Fn::kOpen2, pathname,
                     [&](const char *path) { return orig___open_2(path, flags); });
}

int new_openat(int dirfd, const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (needsMode(flags)) {
        va_list args;
        va_start(args, flags);
        mode = va_arg(args, mode_t);
        va_end(args);
    }
    return openAtImpl(Fn::kOpenAt, orig_openat, dirfd, pathname, flags, mode);
}

int new_openat64(int dirfd, const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (needsMode(flags)) {
        va_list args;
        va_start(args, flags);
        mode = va_arg(args, mode_t);
        va_end(args);
    }
    return openAtImpl(Fn::kOpenAt64, orig_openat64, dirfd, pathname, flags, mode);
}

int new___openat_2(int dirfd, const char *pathname, int flags) {
    if (orig___openat_2 == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHookedAt(Fn::kOpenAt2, dirfd, pathname,
                       [&](const char *path) { return orig___openat_2(dirfd, path, flags); });
}

int new_stat(const char *pathname, void *buf) {
    if (orig_stat == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHooked(Fn::kStat, pathname,
                     [&](const char *path) { return orig_stat(path, buf); });
}

int new_stat64(const char *pathname, void *buf) {
    if (orig_stat64 == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHooked(Fn::kStat64, pathname,
                     [&](const char *path) { return orig_stat64(path, buf); });
}

int new_lstat(const char *pathname, void *buf) {
    if (orig_lstat == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHooked(Fn::kLstat, pathname,
                     [&](const char *path) { return orig_lstat(path, buf); });
}

int new_lstat64(const char *pathname, void *buf) {
    if (orig_lstat64 == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHooked(Fn::kLstat64, pathname,
                     [&](const char *path) { return orig_lstat64(path, buf); });
}

int new_fstatat(int dirfd, const char *pathname, void *buf, int flags) {
    if (orig_fstatat == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHookedAt(Fn::kFstatAt, dirfd, pathname,
                       [&](const char *path) { return orig_fstatat(dirfd, path, buf, flags); });
}

int new_fstatat64(int dirfd, const char *pathname, void *buf, int flags) {
    if (orig_fstatat64 == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHookedAt(Fn::kFstatAt64, dirfd, pathname, [&](const char *path) {
        return orig_fstatat64(dirfd, path, buf, flags);
    });
}

int new_access(const char *pathname, int mode) {
    if (orig_access == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHooked(Fn::kAccess, pathname,
                     [&](const char *path) { return orig_access(path, mode); });
}

int new_faccessat(int dirfd, const char *pathname, int mode, int flags) {
    if (orig_faccessat == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHookedAt(Fn::kFAccessAt, dirfd, pathname, [&](const char *path) {
        return orig_faccessat(dirfd, path, mode, flags);
    });
}

ssize_t new_readlink(const char *pathname, char *buf, size_t bufsiz) {
    if (orig_readlink == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHooked(Fn::kReadlink, pathname,
                     [&](const char *path) { return orig_readlink(path, buf, bufsiz); });
}

ssize_t new_readlinkat(int dirfd, const char *pathname, char *buf, size_t bufsiz) {
    if (orig_readlinkat == nullptr) {
        errno = ENOSYS;
        return -1;
    }
    return runHookedAt(Fn::kReadlinkAt, dirfd, pathname, [&](const char *path) {
        return orig_readlinkat(dirfd, path, buf, bufsiz);
    });
}

struct HookSpec {
    Fn fn;
    void *replacement;
    void **original;
};

}  // namespace

void FileSystemHook::init() {
    bool expected = false;
    if (!gInstalled.compare_exchange_strong(expected, true)) {
        ALOGD("FileSystemHook: already installed, skipping");
        return;
    }

    void *handle = xdl_open("libc.so", XDL_DEFAULT);
    if (handle == nullptr) {
        gInstallFailures.fetch_add(static_cast<uint64_t>(Fn::kCount));
        ALOGE("FileSystemHook: xdl_open(libc.so) failed, no native path hooks "
              "(installFailures=%llu)",
              static_cast<unsigned long long>(gInstallFailures.load()));
        return;
    }

    const HookSpec specs[] = {
            {Fn::kOpen, reinterpret_cast<void *>(new_open),
             reinterpret_cast<void **>(&orig_open)},
            {Fn::kOpen64, reinterpret_cast<void *>(new_open64),
             reinterpret_cast<void **>(&orig_open64)},
            {Fn::kOpen2, reinterpret_cast<void *>(new___open_2),
             reinterpret_cast<void **>(&orig___open_2)},
            {Fn::kOpenAt, reinterpret_cast<void *>(new_openat),
             reinterpret_cast<void **>(&orig_openat)},
            {Fn::kOpenAt64, reinterpret_cast<void *>(new_openat64),
             reinterpret_cast<void **>(&orig_openat64)},
            {Fn::kOpenAt2, reinterpret_cast<void *>(new___openat_2),
             reinterpret_cast<void **>(&orig___openat_2)},
            {Fn::kStat, reinterpret_cast<void *>(new_stat),
             reinterpret_cast<void **>(&orig_stat)},
            {Fn::kStat64, reinterpret_cast<void *>(new_stat64),
             reinterpret_cast<void **>(&orig_stat64)},
            {Fn::kLstat, reinterpret_cast<void *>(new_lstat),
             reinterpret_cast<void **>(&orig_lstat)},
            {Fn::kLstat64, reinterpret_cast<void *>(new_lstat64),
             reinterpret_cast<void **>(&orig_lstat64)},
            {Fn::kFstatAt, reinterpret_cast<void *>(new_fstatat),
             reinterpret_cast<void **>(&orig_fstatat)},
            {Fn::kFstatAt64, reinterpret_cast<void *>(new_fstatat64),
             reinterpret_cast<void **>(&orig_fstatat64)},
            {Fn::kAccess, reinterpret_cast<void *>(new_access),
             reinterpret_cast<void **>(&orig_access)},
            {Fn::kFAccessAt, reinterpret_cast<void *>(new_faccessat),
             reinterpret_cast<void **>(&orig_faccessat)},
            {Fn::kReadlink, reinterpret_cast<void *>(new_readlink),
             reinterpret_cast<void **>(&orig_readlink)},
            {Fn::kReadlinkAt, reinterpret_cast<void *>(new_readlinkat),
             reinterpret_cast<void **>(&orig_readlinkat)},
    };

    void *hookedAddresses[static_cast<size_t>(Fn::kCount)] = {};
    size_t hookedCount = 0;
    uint64_t installed = 0;

    for (const HookSpec &spec : specs) {
        const char *name = kFnNames[static_cast<size_t>(spec.fn)];
        void *address = xdl_sym(handle, name, nullptr);
        if (address == nullptr) {
            gInstallFailures.fetch_add(1);
            ALOGE("FileSystemHook: %s not found in libc.so, left unhooked "
                  "(installFailures=%llu)",
                  name, static_cast<unsigned long long>(gInstallFailures.load()));
            continue;
        }
        bool alias = false;
        for (size_t i = 0; i < hookedCount; ++i) {
            if (hookedAddresses[i] == address) {
                alias = true;
                break;
            }
        }
        if (alias) {
            // LP64 alias of an already-hooked symbol: callers enter the
            // first replacement, which is semantically identical. Point
            // this spec's original at the same address for completeness;
            // its own replacement is never installed.
            *spec.original = address;
            gAliasCovered.fetch_add(1);
            ALOGD("FileSystemHook: %s aliases an already-hooked symbol at %p",
                  name, address);
            continue;
        }
        void *origin = nullptr;
        const int rc = DobbyHook(address, spec.replacement, &origin);
        if (rc != 0 || origin == nullptr) {
            gInstallFailures.fetch_add(1);
            ALOGE("FileSystemHook: DobbyHook(%s) failed rc=%d, left unhooked "
                  "(installFailures=%llu)",
                  name, rc, static_cast<unsigned long long>(gInstallFailures.load()));
            continue;
        }
        *spec.original = origin;
        hookedAddresses[hookedCount++] = address;
        ++installed;
        ALOGD("FileSystemHook: hooked %s at %p", name, address);
    }

    xdl_close(handle);
    ALOGD("FileSystemHook: installed=%llu aliasCovered=%llu installFailures=%llu "
          "rules=%zu",
          static_cast<unsigned long long>(installed),
          static_cast<unsigned long long>(gAliasCovered.load()),
          static_cast<unsigned long long>(gInstallFailures.load()), IO::ruleCount());
}
