// Agent Phone: guest-only install, launch and lifecycle reporting.
package top.niunaijun.blackbox.core.system.pm;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ConfigurationInfo;
import android.content.pm.FeatureInfo;
import android.content.pm.InstrumentationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageParser;
import android.content.pm.PermissionInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.os.Build;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import black.android.content.pm.BRApplicationInfoL;
import black.android.content.pm.BRApplicationInfoN;
import black.android.content.pm.BRPackageParserSigningDetails;
import black.android.content.pm.BRSigningInfo;
import black.android.content.res.BRAssetManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.ColdStartProbe;
import top.niunaijun.blackbox.core.PathMappingNamespace;
import top.niunaijun.blackbox.core.env.AppSystemEnv;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.entity.pm.InstallOption;
import top.niunaijun.blackbox.utils.ArrayUtils;
import top.niunaijun.blackbox.utils.FileUtils;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


@SuppressLint({"SdCardPath", "NewApi"})
public class PackageManagerCompat {

    public static PackageInfo generatePackageInfo(BPackageSettings ps, int flags, BPackageUserState state, int userId) {
        if (ps == null) {
            return null;
        }
        BPackage p = ps.pkg;
        if (p != null) {
            PackageInfo packageInfo = null;
            try {
                packageInfo = generatePackageInfo(p, flags, 0, 0, state, userId);
            } catch (Throwable ignored) {
            }
            return packageInfo;
        }
        return null;
    }

    public static PackageInfo generatePackageInfo(BPackage p, int flags, long firstInstallTime, long lastUpdateTime, BPackageUserState state, int userId) {
        long probeStart = ColdStartProbe.now();
        PackageFacts facts = null;
        String factsMode = "off";
        if (PackageFactsStore.isEnabled()
                && checkUseInstalledOrHidden(flags, state, p.applicationInfo)) {
            facts = PackageFactsStore.getOrBuild(p, generation -> buildFacts(p, generation));
            if (facts != null && !factsNamespace(facts).isValid()) {
                // Split/native namespace of mixed generation must never
                // be projected; serve the legacy derivation instead.
                top.niunaijun.blackbox.EngineDiag.log("compat",
                        "stage=facts_namespace_invalid pkg=" + p.packageName
                                + " gen=" + facts.generation + " problems="
                                + factsNamespace(facts).validate());
                facts = null;
            }
            factsMode = facts != null ? "on" : "fallback";
        }
        PackageInfo result = generatePackageInfoInternal(p, flags, firstInstallTime,
                lastUpdateTime, state, userId, facts);
        long ms = ColdStartProbe.now() - probeStart;
        if ((flags & PackageManager.GET_PROVIDERS) != 0 || ms >= 2) {
            ColdStartProbe.span(p.packageName, "pm_generate", probeStart,
                    "flags=" + flags + " facts=" + factsMode
                            + " gen=" + (facts == null ? 0 : facts.generation)
                            + " providers=" + (result == null || result.providers == null
                            ? 0 : result.providers.length));
        }
        return result;
    }

    private static PackageInfo generatePackageInfoInternal(BPackage p, int flags, long firstInstallTime, long lastUpdateTime, BPackageUserState state, int userId, PackageFacts facts) {
        if (!checkUseInstalledOrHidden(flags, state, p.applicationInfo)) {
            return null;
        }

        PackageInfo pi = new PackageInfo();
        pi.packageName = p.packageName;
        pi.versionCode = p.mVersionCode;
        pi.versionName = p.mVersionName;
        pi.sharedUserId = p.mSharedUserId;
        pi.sharedUserLabel = p.mSharedUserLabel;
        pi.applicationInfo = facts != null
                ? projectApplicationInfo(p, facts, flags, userId)
                : generateApplicationInfo(p, flags, state, userId);
        // AK-1 S1: one projected ApplicationInfo template per query;
        // components clone it instead of regenerating (the old path ran
        // the full host-PM/ABI/shared-library derivation per Provider).
        ApplicationInfo template = pi.applicationInfo;
        if (pi.applicationInfo != null) {
            PathMappingNamespace ns = namespaceOf(pi.applicationInfo,
                    facts == null ? 0L : facts.generation,
                    facts == null ? PathMappingNamespace.SourceKind.LEGACY
                            : PathMappingNamespace.SourceKind.FACTS);
            // Derive names only inside one consistent generation;
            // deriving across a length mismatch would mask a mixed
            // namespace instead of surfacing it.
            pi.splitNames = ns.isValid()
                    ? top.niunaijun.blackbox.utils.ChromiumPackagePolicy
                            .splitNames(pi.applicationInfo.splitSourceDirs,
                                    pi.applicationInfo.splitNames)
                    : (pi.applicationInfo.splitNames == null ? null
                            : pi.applicationInfo.splitNames.clone());
        }

        pi.firstInstallTime = firstInstallTime;
        pi.lastUpdateTime = lastUpdateTime;
        if (!p.requestedPermissions.isEmpty()) {
            String[] requestedPermissions = new String[p.requestedPermissions.size()];
            p.requestedPermissions.toArray(requestedPermissions);
            pi.requestedPermissions = requestedPermissions;
        }

        if ((flags & PackageManager.GET_GIDS) != 0) {
            pi.gids = new int[]{};
        }
        if ((flags & PackageManager.GET_CONFIGURATIONS) != 0) {
            int N = p.configPreferences != null ? p.configPreferences.size() : 0;
            if (N > 0) {
                pi.configPreferences = new ConfigurationInfo[N];
                p.configPreferences.toArray(pi.configPreferences);
            }
            N = p.reqFeatures != null ? p.reqFeatures.size() : 0;
            if (N > 0) {
                pi.reqFeatures = new FeatureInfo[N];
                p.reqFeatures.toArray(pi.reqFeatures);
            }
        }
        if ((flags & PackageManager.GET_ACTIVITIES) != 0) {
            pi.activities = null;
            final int N = p.activities.size();
            if (N > 0) {
                int num = 0;
                final ActivityInfo[] res = new ActivityInfo[N];
                for (int i = 0; i < N; i++) {
                    final BPackage.Activity a = p.activities.get(i);
                    res[num++] = generateActivityInfo(a, flags, state, userId, template);
                }
                pi.activities = ArrayUtils.trimToSize(res, num);
            }
        }
        if ((flags & PackageManager.GET_RECEIVERS) != 0) {
            pi.receivers = null;
            final int N = p.receivers.size();
            if (N > 0) {
                int num = 0;
                final ActivityInfo[] res = new ActivityInfo[N];
                for (int i = 0; i < N; i++) {
                    final BPackage.Activity a = p.receivers.get(i);
                    res[num++] = generateActivityInfo(a, flags, state, userId, template);
                }
                pi.receivers = ArrayUtils.trimToSize(res, num);
            }
        }
        if ((flags & PackageManager.GET_SERVICES) != 0) {
            pi.services = null;
            final int N = p.services.size();
            if (N > 0) {
                int num = 0;
                final ServiceInfo[] res = new ServiceInfo[N];
                for (int i = 0; i < N; i++) {
                    final BPackage.Service s = p.services.get(i);
                    
                    ServiceInfo serviceInfo = generateServiceInfo(s, flags, state, userId, template);
                    if(serviceInfo == null) continue;
                    if ((flags & PackageManager.GET_META_DATA) != 0) {
                        if(serviceInfo.metaData != null){
                            res[num++] = serviceInfo;
                        }
                    }else{
                        res[num++] = serviceInfo;
                    }
                }
                pi.services = ArrayUtils.trimToSize(res, num);
            }
        }
        if ((flags & PackageManager.GET_PROVIDERS) != 0) {
            pi.providers = null;
            final int N = p.providers.size();
            if (N > 0) {
                int num = 0;
                final ProviderInfo[] res = new ProviderInfo[N];
                for (int i = 0; i < N; i++) {
                    final BPackage.Provider pr = p.providers.get(i);
                    ProviderInfo providerInfo = generateProviderInfo(pr, flags, state, userId, template);
                    if (providerInfo != null) {
                        res[num++] = providerInfo;
                    }
                }
                pi.providers = ArrayUtils.trimToSize(res, num);
            }
        }
        if ((flags & PackageManager.GET_INSTRUMENTATION) != 0) {
            pi.instrumentation = null;
            int N = p.instrumentation.size();
            if (N > 0) {
                pi.instrumentation = new InstrumentationInfo[N];
                for (int i = 0; i < N; i++) {
                    pi.instrumentation[i] = generateInstrumentationInfo(
                            p.instrumentation.get(i), flags);
                }
            }
        }
        if ((flags & PackageManager.GET_PERMISSIONS) != 0) {
            pi.permissions = null;
            int N = p.permissions.size();
            if (N > 0) {
                pi.permissions = new PermissionInfo[N];
                for (int i = 0; i < N; i++) {
                    pi.permissions[i] = generatePermissionInfo(p.permissions.get(i), flags);
                }
            }
            pi.requestedPermissions = null;
            N = p.requestedPermissions.size();
            if (N > 0) {
                pi.requestedPermissions = new String[N];
                pi.requestedPermissionsFlags = new int[N];
                for (int i = 0; i < N; i++) {
                    final String perm = p.requestedPermissions.get(i);
                    pi.requestedPermissions[i] = perm;
                    




                }
            }
        }
        // AK-1 S1: with facts, signatures come from the install-time
        // record; the per-query host PM reverse lookup is retired.
        PackageInfo base = null;
        if (facts == null) {
            try {
                base = BlackBoxCore.getContext().getPackageManager().getPackageInfo(p.packageName, flags);
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        if ((flags & PackageManager.GET_SIGNATURES) != 0) {
            if (facts != null) {
                pi.signatures = signaturesFromFacts(facts);
            } else if (base == null || base.signatures == null) {
                pi.signatures = p.mSignatures != null ? p.mSignatures
                        : new android.content.pm.Signature[0];
            } else {
                pi.signatures = base.signatures;
            }
        }
        if (BuildCompat.isPie()) {
            if ((flags & PackageManager.GET_SIGNING_CERTIFICATES) != 0) {
                if (facts != null) {
                    pi.signingInfo = buildSigningInfo(signaturesFromFacts(facts));
                } else if (base != null && base.signingInfo != null) {
                    pi.signingInfo = base.signingInfo;
                } else {
                    // Guest-only package (not installed on the host, e.g. an
                    // imported/preinstalled APK): build a real SigningDetails
                    // from the guest's own certificates. The previous code
                    // took SigningDetails.UNKNOWN (which is null) and set a
                    // field on it, throwing inside generatePackageInfo; the
                    // caller swallowed it and returned no PackageInfo at all,
                    // which signature-checking guests (Chromium/trichrome)
                    // surface as a SecurityException native abort.
                    pi.signingInfo = buildSigningInfo(p);
                }
            }
        }
        return pi;
    }

    /**
     * Constructs android.content.pm.SigningInfo carrying the guest
     * package's own signing certificates, for packages the host
     * PackageManager does not know. SigningDetails constructors vary by
     * Android version, so try the known shapes and fall back to field
     * injection; never return a SigningInfo wrapping null details.
     */
    private static android.content.pm.SigningInfo buildSigningInfo(BPackage p) {
        android.content.pm.Signature[] signatures = p.mSigningDetails != null
                && p.mSigningDetails.signatures != null
                ? p.mSigningDetails.signatures
                : (p.mSignatures != null ? p.mSignatures
                        : new android.content.pm.Signature[0]);
        return buildSigningInfo(signatures, p.packageName);
    }

    private static android.content.pm.SigningInfo buildSigningInfo(Signature[] signatures) {
        return buildSigningInfo(signatures, null);
    }

    private static android.content.pm.SigningInfo buildSigningInfo(
            android.content.pm.Signature[] signatures, String packageName) {
        try {
            Class<?> detailsClass = Class.forName(
                    "android.content.pm.PackageParser$SigningDetails");
            Object details = null;
            // (Signature[], int signatureSchemeVersion) - Android 9+
            try {
                java.lang.reflect.Constructor<?> ctor = detailsClass
                        .getDeclaredConstructor(
                                android.content.pm.Signature[].class, int.class);
                ctor.setAccessible(true);
                details = ctor.newInstance(signatures, 2);
            } catch (Throwable ignored) {
            }
            if (details == null) {
                // (Signature[], Signature[] past, int, ArraySet) variants:
                // allocate without a constructor and inject the fields.
                Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
                java.lang.reflect.Field unsafeField =
                        unsafeClass.getDeclaredField("theUnsafe");
                unsafeField.setAccessible(true);
                Object unsafe = unsafeField.get(null);
                details = unsafeClass.getMethod("allocateInstance", Class.class)
                        .invoke(unsafe, detailsClass);
                setField(detailsClass, details, "signatures", signatures);
                setField(detailsClass, details, "pastSigningCertificates",
                        signatures);
                setField(detailsClass, details, "signatureSchemeVersion", 2);
            } else {
                // hasPastSigningCertificates() must not see a null history.
                try {
                    java.lang.reflect.Field past = detailsClass
                            .getDeclaredField("pastSigningCertificates");
                    past.setAccessible(true);
                    if (past.get(details) == null) {
                        past.set(details, signatures);
                    }
                } catch (Throwable ignored) {
                }
            }
            return BRSigningInfo.get()._new(
                    (PackageParser.SigningDetails) details);
        } catch (Throwable failure) {
            top.niunaijun.blackbox.EngineDiag.log("compat",
                    "stage=signing_info_build_failed pkg=" + packageName
                            + " cause=" + failure);
            return null;
        }
    }

    private static void setField(Class<?> type, Object target, String name,
            Object value) {
        try {
            java.lang.reflect.Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (Throwable ignored) {
        }
    }

    public static ActivityInfo generateActivityInfo(BPackage.Activity a, int flags, BPackageUserState state, int userId) {
        return generateActivityInfo(a, flags, state, userId, null);
    }

    static ActivityInfo generateActivityInfo(BPackage.Activity a, int flags, BPackageUserState state, int userId, ApplicationInfo template) {
        if (!checkUseInstalledOrHidden(flags, state, a.info.applicationInfo)) {
            return null;
        }
        
        ActivityInfo ai = new ActivityInfo(a.info);
        ai.metaData = a.metaData;
        ai.processName = BPackageManagerService.fixProcessName(ai.packageName, ai.processName);
        ai.applicationInfo = template != null ? new ApplicationInfo(template)
                : generateApplicationInfo(a.owner, flags, state, userId);
        return ai;
    }

    public static ServiceInfo generateServiceInfo(BPackage.Service s, int flags, BPackageUserState state, int userId) {
        return generateServiceInfo(s, flags, state, userId, null);
    }

    static ServiceInfo generateServiceInfo(BPackage.Service s, int flags, BPackageUserState state, int userId, ApplicationInfo template) {
        if (!checkUseInstalledOrHidden(flags, state, s.info.applicationInfo)) {
            return null;
        }
        
        ServiceInfo si = new ServiceInfo(s.info);
        si.metaData = s.metaData;
        si.processName = BPackageManagerService.fixProcessName(si.packageName, si.processName);
        si.applicationInfo = template != null ? new ApplicationInfo(template)
                : generateApplicationInfo(s.owner, flags, state, userId);
        return si;
    }

    public static ProviderInfo generateProviderInfo(BPackage.Provider p, int flags, BPackageUserState state, int userId) {
        return generateProviderInfo(p, flags, state, userId, null);
    }

    static ProviderInfo generateProviderInfo(BPackage.Provider p, int flags, BPackageUserState state, int userId, ApplicationInfo template) {
        if (!checkUseInstalledOrHidden(flags, state, p.info.applicationInfo)) {
            return null;
        }
        
        ProviderInfo pi = new ProviderInfo(p.info);
        if (pi.authority == null)
            return null;
        pi.metaData = p.metaData;
        pi.processName = BPackageManagerService.fixProcessName(pi.packageName, pi.processName);
        if ((flags & PackageManager.GET_URI_PERMISSION_PATTERNS) == 0) {
            pi.uriPermissionPatterns = null;
        }
        pi.applicationInfo = template != null ? new ApplicationInfo(template)
                : generateApplicationInfo(p.owner, flags, state, userId);
        return pi;
    }

    public static PermissionInfo generatePermissionInfo(
            BPackage.Permission p, int flags) {
        if (p == null) return null;
        if ((flags & PackageManager.GET_META_DATA) == 0) {
            return p.info;
        }
        PermissionInfo pi = new PermissionInfo(p.info);
        pi.metaData = p.metaData;
        return pi;
    }

    public static InstrumentationInfo generateInstrumentationInfo(
            BPackage.Instrumentation i, int flags) {
        if (i == null) return null;
        if ((flags & PackageManager.GET_META_DATA) == 0) {
            return i.info;
        }
        InstrumentationInfo ii = new InstrumentationInfo(i.info);
        ii.metaData = i.metaData;
        return ii;
    }

    /**
     * AK-1 S1 hot path: project from immutable install-time facts.
     * No host PM query, no ABI zip scan, no shared-library resolution.
     * Falls back to the legacy generative derivation when facts are
     * disabled (ak1_facts_off) or unavailable for this call.
     */
    public static ApplicationInfo generateApplicationInfo(BPackage p, int flags, BPackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(flags, state, p.applicationInfo)) {
            return null;
        }
        if (PackageFactsStore.isEnabled() && p.applicationInfo != null) {
            PackageFacts facts = PackageFactsStore.getOrBuild(p,
                    generation -> buildFacts(p, generation));
            if (facts != null && factsNamespace(facts).isValid()) {
                return projectApplicationInfo(p, facts, flags, userId);
            }
        }
        return generateApplicationInfoLegacy(p, flags, state, userId);
    }

    /** Install-time facts write (publish path). Never fatal to install. */
    public static void writeFactsForInstall(BPackage p, File previousFactsFile) {
        if (!PackageFactsStore.isEnabled()) return;
        PackageFactsStore.writeForInstall(p, previousFactsFile,
                generation -> buildFacts(p, generation));
    }

    /** One-time backfill for packages installed before AK-1 (cold scan). */
    public static void ensureFacts(BPackage p) {
        if (!PackageFactsStore.isEnabled() || p == null) return;
        if (PackageFactsStore.factsFileExists(p.packageName)) return;
        long start = ColdStartProbe.now();
        PackageFacts facts = PackageFactsStore.getOrBuild(p,
                generation -> buildFacts(p, generation));
        ColdStartProbe.span(p.packageName, "facts_backfill", start,
                "ok=" + (facts != null) + " gen=" + (facts == null ? 0 : facts.generation));
    }

    private static Signature[] signaturesFromFacts(PackageFacts facts) {
        Signature[] out = new Signature[facts.signatureBytes.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = new Signature(facts.signatureBytes[i]);
        }
        return out;
    }

    /** Split/native namespace of install-time facts, one generation. */
    private static PathMappingNamespace factsNamespace(PackageFacts facts) {
        return new PathMappingNamespace(facts.generation,
                PathMappingNamespace.SourceKind.FACTS,
                facts.baseCodePath, facts.baseCodePath,
                facts.splitNames, facts.splitSourceDirs,
                facts.splitPublicSourceDirs, facts.nativeLibraryDir);
    }

    private static PathMappingNamespace namespaceOf(ApplicationInfo ai,
            long generation, PathMappingNamespace.SourceKind kind) {
        return new PathMappingNamespace(generation, kind,
                ai.sourceDir, ai.publicSourceDir,
                ai.splitNames, ai.splitSourceDirs, ai.splitPublicSourceDirs,
                ai.nativeLibraryDir);
    }

    /** Applies a whole namespace unit; never field-wise from two sources. */
    private static void applyNamespace(ApplicationInfo ai,
                                       PathMappingNamespace ns) {
        if (ns.baseSourceDir != null) ai.sourceDir = ns.baseSourceDir;
        if (ns.basePublicSourceDir != null) {
            ai.publicSourceDir = ns.basePublicSourceDir;
        }
        ai.splitNames = ns.splitNames == null ? null : ns.splitNames.clone();
        ai.splitSourceDirs = ns.splitSourceDirs == null
                ? null : ns.splitSourceDirs.clone();
        ai.splitPublicSourceDirs = ns.splitPublicSourceDirs == null
                ? null : ns.splitPublicSourceDirs.clone();
        ai.nativeLibraryDir = ns.nativeLibraryDir;
    }

    private static ApplicationInfo projectApplicationInfo(BPackage p, PackageFacts facts,
                                                          int flags, int userId) {
        ApplicationInfo ai = new ApplicationInfo(p.applicationInfo);
        if ((flags & PackageManager.GET_META_DATA) != 0) {
            ai.metaData = p.mAppMetaData;
        }
        // Data aliases: credential dir == dataDir, device dir == user_de
        // target; both canonical BEnvironment spellings, matching the
        // IOCore alias groups of the same names.
        ai.dataDir = BEnvironment.getDataDir(p.packageName, userId).getAbsolutePath();
        ai.processName = BPackageManagerService.fixProcessName(p.packageName, ai.packageName);
        ai.uid = p.mExtras.appId;
        // splitNames/sourceDirs/public/nativeLibraryDir projected as one
        // facts-generation unit (validated by the caller).
        applyNamespace(ai, factsNamespace(facts));
        ai.sharedLibraryFiles = facts.sharedLibraryFiles == null
                ? null : facts.sharedLibraryFiles.clone();
        if (BuildCompat.isL()) {
            BRApplicationInfoL.get(ai)._set_primaryCpuAbi(facts.primaryCpuAbi);
            try {
                BRApplicationInfoL.get(ai)._set_secondaryCpuAbi(facts.secondaryCpuAbi);
            } catch (Throwable ignored) {}
            BRApplicationInfoL.get(ai)._set_scanPublicSourceDir(facts.scanPublicSourceDir);
            BRApplicationInfoL.get(ai)._set_scanSourceDir(facts.scanSourceDir);
        }
        if (BuildCompat.isN()) {
            ai.deviceProtectedDataDir = BEnvironment.getDeDataDir(p.packageName, userId).getAbsolutePath();
            if (BRApplicationInfoN.get(ai)._check_deviceEncryptedDataDir() != null) {
                BRApplicationInfoN.get(ai)._set_deviceEncryptedDataDir(ai.deviceProtectedDataDir);
            }
            if (BRApplicationInfoN.get(ai)._check_credentialEncryptedDataDir() != null) {
                BRApplicationInfoN.get(ai)._set_credentialEncryptedDataDir(ai.dataDir);
            }
            if (BRApplicationInfoN.get(ai)._check_deviceProtectedDataDir() != null) {
                BRApplicationInfoN.get(ai)._set_deviceProtectedDataDir(ai.deviceProtectedDataDir);
            }
            if (BRApplicationInfoN.get(ai)._check_credentialProtectedDataDir() != null) {
                BRApplicationInfoN.get(ai)._set_credentialProtectedDataDir(ai.dataDir);
            }
        }
        return ai;
    }

    /**
     * One-time derivation of the immutable facts. Runs the legacy
     * generative path exactly once (host refresh, ABI scan, shared
     * libraries) and records its outputs plus manifest/component/
     * permission/signature facts.
     */
    private static PackageFacts buildFacts(BPackage p, long generation) {
        ApplicationInfo ai = generateApplicationInfoLegacy(p, 0,
                BPackageUserState.create(), 0);
        if (ai == null) return null;
        PackageFacts.Builder b = new PackageFacts.Builder();
        b.generation = generation;
        b.builtAtWallMs = System.currentTimeMillis();
        b.packageName = p.packageName;
        b.versionCode = p.mVersionCode;
        b.versionName = p.mVersionName;
        b.sharedUserId = p.mSharedUserId;
        b.sharedUserLabel = p.mSharedUserLabel;
        b.baseCodePath = p.baseCodePath;
        long[] baseStat = statOf(p.baseCodePath);
        b.baseLength = baseStat == null ? -1 : baseStat[0];
        b.baseMtime = baseStat == null ? -1 : baseStat[1];
        // Stamp split/native as one namespace of this facts generation;
        // a mixed-generation namespace is never persisted.
        PathMappingNamespace ns = namespaceOf(ai, generation,
                PathMappingNamespace.SourceKind.FACTS).repaired();
        if (!ns.isValid()) {
            top.niunaijun.blackbox.EngineDiag.log("compat",
                    "stage=facts_namespace_unbuildable pkg=" + p.packageName
                            + " gen=" + generation + " problems="
                            + ns.validate());
            return null;
        }
        b.splitNames = ns.splitNames;
        b.splitSourceDirs = ns.splitSourceDirs;
        b.splitPublicSourceDirs = ns.splitPublicSourceDirs;
        if (ns.splitSourceDirs != null) {
            b.splitLengths = new long[ns.splitSourceDirs.length];
            b.splitMtimes = new long[ns.splitSourceDirs.length];
            for (int i = 0; i < ns.splitSourceDirs.length; i++) {
                long[] st = statOf(ns.splitSourceDirs[i]);
                b.splitLengths[i] = st == null ? -1 : st[0];
                b.splitMtimes[i] = st == null ? -1 : st[1];
            }
        }
        b.nativeLibraryDir = ns.nativeLibraryDir;
        b.sharedLibraryFiles = ai.sharedLibraryFiles;
        if (BuildCompat.isL()) {
            try { b.primaryCpuAbi = BRApplicationInfoL.get(ai).primaryCpuAbi(); }
            catch (Throwable ignored) {}
            try { b.secondaryCpuAbi = BRApplicationInfoL.get(ai).secondaryCpuAbi(); }
            catch (Throwable ignored) {}
            String scanDir = p.baseCodePath == null ? null
                    : new File(p.baseCodePath).getParent();
            b.scanSourceDir = scanDir;
            b.scanPublicSourceDir = scanDir;
        }
        b.usesLibraries = toArray(p.usesLibraries);
        b.usesOptionalLibraries = toArray(p.usesOptionalLibraries);
        b.requestedPermissions = toArray(p.requestedPermissions);
        b.activities = componentNames(p.activities);
        b.receivers = componentNames(p.receivers);
        b.services = serviceNames(p.services);
        b.providers = providerNames(p.providers);
        b.providerAuthorities = providerAuthorities(p.providers);
        b.providerProcessNames = providerProcessNames(p.providers);
        b.instrumentation = instrumentationNames(p.instrumentation);
        b.permissions = permissionNames(p.permissions);
        // Effective signatures: host's for reference installs (matching
        // the legacy per-query host lookup), guest's own otherwise.
        Signature[] effective = null;
        try {
            PackageInfo host = BlackBoxCore.getContext().getPackageManager()
                    .getPackageInfo(p.packageName, PackageManager.GET_SIGNATURES);
            if (host != null && host.signatures != null) {
                effective = host.signatures;
                b.hostPresent = true;
            }
        } catch (Throwable ignored) {
        }
        if (effective == null) {
            effective = p.mSigningDetails != null && p.mSigningDetails.signatures != null
                    ? p.mSigningDetails.signatures
                    : (p.mSignatures != null ? p.mSignatures : new Signature[0]);
        }
        b.signatureBytes = new byte[effective.length][];
        for (int i = 0; i < effective.length; i++) {
            b.signatureBytes[i] = effective[i] == null ? new byte[0] : effective[i].toByteArray();
        }
        return b.build();
    }

    private static long[] statOf(String path) {
        if (path == null) return null;
        File file = new File(path);
        if (!file.isFile()) return null;
        return new long[]{file.length(), file.lastModified()};
    }

    private static String[] toArray(List<String> in) {
        return in == null ? null : in.toArray(new String[0]);
    }

    private static String[] componentNames(List<BPackage.Activity> in) {
        if (in == null) return null;
        List<String> out = new ArrayList<>(in.size());
        for (BPackage.Activity a : in) out.add(a.info == null ? "" : a.info.name);
        return out.toArray(new String[0]);
    }

    private static String[] serviceNames(List<BPackage.Service> in) {
        if (in == null) return null;
        List<String> out = new ArrayList<>(in.size());
        for (BPackage.Service s : in) out.add(s.info == null ? "" : s.info.name);
        return out.toArray(new String[0]);
    }

    private static String[] providerNames(List<BPackage.Provider> in) {
        if (in == null) return null;
        List<String> out = new ArrayList<>(in.size());
        for (BPackage.Provider pr : in) out.add(pr.info == null ? "" : pr.info.name);
        return out.toArray(new String[0]);
    }

    private static String[] providerAuthorities(List<BPackage.Provider> in) {
        if (in == null) return null;
        List<String> out = new ArrayList<>(in.size());
        for (BPackage.Provider pr : in) {
            out.add(pr.info == null || pr.info.authority == null ? "" : pr.info.authority);
        }
        return out.toArray(new String[0]);
    }

    private static String[] providerProcessNames(List<BPackage.Provider> in) {
        if (in == null) return null;
        List<String> out = new ArrayList<>(in.size());
        for (BPackage.Provider pr : in) {
            out.add(pr.info == null || pr.info.processName == null ? "" : pr.info.processName);
        }
        return out.toArray(new String[0]);
    }

    private static String[] instrumentationNames(List<BPackage.Instrumentation> in) {
        if (in == null) return null;
        List<String> out = new ArrayList<>(in.size());
        for (BPackage.Instrumentation i : in) out.add(i.info == null ? "" : i.info.name);
        return out.toArray(new String[0]);
    }

    private static String[] permissionNames(List<BPackage.Permission> in) {
        if (in == null) return null;
        List<String> out = new ArrayList<>(in.size());
        for (BPackage.Permission perm : in) out.add(perm.info == null ? "" : perm.info.name);
        return out.toArray(new String[0]);
    }

    private static ApplicationInfo generateApplicationInfoLegacy(BPackage p, int flags, BPackageUserState state, int userId) {
        if (!checkUseInstalledOrHidden(flags, state, p.applicationInfo)) {
            return null;
        }
        ApplicationInfo baseApplication;
        try {
            baseApplication = BlackBoxCore.getPackageManager().getApplicationInfo(BlackBoxCore.getHostPkg(), flags);
        } catch (Exception e) {
            return null;
        }
        String sourceDir = p.baseCodePath;
        if (p.applicationInfo == null) {
            p.applicationInfo = BlackBoxCore.getPackageManager()
                    .getPackageArchiveInfo(sourceDir, 0).applicationInfo;
        }
        // 克隆引用自愈（旧容器 v0.4.16）：旧 fixJar 覆盖
        // sharedLibraryFiles 会抹掉 trichrome 等宿主共享库且随
        // BPackageSettings 持久化；生成时向宿主 PM 现查刷新
        // 共享库/split/nativeLibraryDir。
        if (p.installOption.isFlag(InstallOption.FLAG_SYSTEM)) {
            try {
                ApplicationInfo hostAi = BlackBoxCore.getPackageManager()
                        .getApplicationInfo(p.packageName, 0);
                if (hostAi != null) {
                    if (hostAi.sharedLibraryFiles != null) {
                        p.applicationInfo.sharedLibraryFiles = hostAi.sharedLibraryFiles.clone();
                    }
                    // Split/native refresh is all-or-nothing: the old
                    // per-field overwrite could pair splitNames of the
                    // host generation with sourceDirs/nativeLibraryDir
                    // of the previous guest generation. Adopt the host
                    // namespace whole, or keep the current one whole.
                    PathMappingNamespace current = namespaceOf(
                            p.applicationInfo, 0L,
                            PathMappingNamespace.SourceKind.GUEST_INSTALL);
                    PathMappingNamespace candidate = new PathMappingNamespace(
                            0L, PathMappingNamespace.SourceKind.HOST_REFERENCE,
                            p.baseCodePath, p.baseCodePath,
                            hostAi.splitNames, hostAi.splitSourceDirs,
                            hostAi.splitPublicSourceDirs,
                            hostAi.nativeLibraryDir).repaired();
                    PathMappingNamespace adopted =
                            PathMappingNamespace.adopt(current, candidate);
                    if (adopted == candidate) {
                        p.applicationInfo.splitNames = candidate.splitNames == null
                                ? null : candidate.splitNames.clone();
                        p.applicationInfo.splitSourceDirs =
                                candidate.splitSourceDirs == null ? null
                                        : candidate.splitSourceDirs.clone();
                        p.applicationInfo.splitPublicSourceDirs =
                                candidate.splitPublicSourceDirs == null ? null
                                        : candidate.splitPublicSourceDirs.clone();
                        p.applicationInfo.nativeLibraryDir =
                                candidate.nativeLibraryDir;
                    } else {
                        top.niunaijun.blackbox.EngineDiag.log("compat",
                                "stage=host_namespace_not_adopted pkg="
                                        + p.packageName + " current=" + current
                                        + " candidate=" + candidate
                                        + " problems=" + candidate.validate());
                    }
                }
            } catch (Throwable ignored) {}
        }
        ApplicationInfo ai = new ApplicationInfo(p.applicationInfo);
        if ((flags & PackageManager.GET_META_DATA) != 0) {
            ai.metaData = p.mAppMetaData;
        }
        ai.dataDir = BEnvironment.getDataDir(ai.packageName, userId).getAbsolutePath();
        if (!p.installOption.isFlag(InstallOption.FLAG_SYSTEM)) {
            ai.nativeLibraryDir = BEnvironment.getAppLibDir(ai.packageName).getAbsolutePath();
        }
        ai.processName = BPackageManagerService.fixProcessName(p.packageName, ai.packageName);
        ai.publicSourceDir = sourceDir;
        ai.sourceDir = sourceDir;
        ai.uid = p.mExtras.appId;
        // Keep clone references complete. LoadedApk uses these arrays when it
        // builds both the dex path and the native namespace.
        try {
            if (p.applicationInfo.splitNames != null) {
                ai.splitNames = p.applicationInfo.splitNames.clone();
            }
            if (p.applicationInfo.splitSourceDirs != null) {
                ai.splitSourceDirs = p.applicationInfo.splitSourceDirs.clone();
            }
            if (p.applicationInfo.splitPublicSourceDirs != null) {
                ai.splitPublicSourceDirs = p.applicationInfo.splitPublicSourceDirs.clone();
            }
        } catch (Throwable ignored) {}


        if (BuildCompat.isL()) {
            String hostPrimary = null;
            try { hostPrimary = BRApplicationInfoL.get(p.applicationInfo).primaryCpuAbi(); }
            catch (Throwable ignored) {}
            java.util.List<String> apkAbis = new java.util.ArrayList<>();
            try {
                if (sourceDir != null) {
                    String baseAbi = top.niunaijun.blackbox.utils.AbiUtils
                            .bestAbi(new java.io.File(sourceDir));
                    if (baseAbi != null) apkAbis.add(baseAbi);
                }
                if (ai.splitSourceDirs != null) {
                    for (String split : ai.splitSourceDirs) {
                        String splitAbi = top.niunaijun.blackbox.utils.AbiUtils
                                .bestAbi(new java.io.File(split));
                        if (splitAbi != null && !apkAbis.contains(splitAbi)) {
                            apkAbis.add(splitAbi);
                        }
                    }
                }
            } catch (Throwable ignored) {}
            String primaryAbi = top.niunaijun.blackbox.utils.ChromiumPackagePolicy
                    .choosePrimaryAbi(p.installOption.isFlag(InstallOption.FLAG_SYSTEM),
                            hostPrimary, apkAbis, Build.SUPPORTED_ABIS, Build.CPU_ABI);
            BRApplicationInfoL.get(ai)._set_primaryCpuAbi(primaryAbi);
            try {
                String secondary = BRApplicationInfoL.get(ai).secondaryCpuAbi();
                BRApplicationInfoL.get(ai)._set_secondaryCpuAbi(
                        top.niunaijun.blackbox.utils.ChromiumPackagePolicy
                                .compatibleSecondaryAbi(primaryAbi, secondary));
            } catch (Throwable ignored) {}
            String scanDir = sourceDir == null ? null : new java.io.File(sourceDir).getParent();
            BRApplicationInfoL.get(ai)._set_scanPublicSourceDir(scanDir);
            BRApplicationInfoL.get(ai)._set_scanSourceDir(scanDir);
        }
        if (BuildCompat.isN()) {
            ai.deviceProtectedDataDir = BEnvironment.getDeDataDir(p.packageName, userId).getAbsolutePath();

            if (BRApplicationInfoN.get(ai)._check_deviceEncryptedDataDir() != null) {
                BRApplicationInfoN.get(ai)._set_deviceEncryptedDataDir(ai.deviceProtectedDataDir);
            }
            if (BRApplicationInfoN.get(ai)._check_credentialEncryptedDataDir() != null) {
                BRApplicationInfoN.get(ai)._set_credentialEncryptedDataDir(ai.dataDir);
            }
            if (BRApplicationInfoN.get(ai)._check_deviceProtectedDataDir() != null) {
                BRApplicationInfoN.get(ai)._set_deviceProtectedDataDir(ai.deviceProtectedDataDir);
            }
            if (BRApplicationInfoN.get(ai)._check_credentialProtectedDataDir() != null) {
                BRApplicationInfoN.get(ai)._set_credentialProtectedDataDir(ai.dataDir);
            }
        }
        // Final namespace consistency for the legacy derivation:
        // parallel split arrays repaired as one unit (sourceDirs are
        // ground truth), so LoadedApk never sees a mixed generation.
        PathMappingNamespace outNs = namespaceOf(ai, 0L,
                p.installOption.isFlag(InstallOption.FLAG_SYSTEM)
                        ? PathMappingNamespace.SourceKind.HOST_REFERENCE
                        : PathMappingNamespace.SourceKind.GUEST_INSTALL)
                .repaired();
        if (outNs.isValid()) {
            applyNamespace(ai, outNs);
        } else {
            top.niunaijun.blackbox.EngineDiag.log("compat",
                    "stage=legacy_namespace_invalid pkg=" + p.packageName
                            + " problems=" + outNs.validate());
        }
        fixJar(ai, p);
        return ai;
    }

    private static boolean checkUseInstalledOrHidden(int flags, BPackageUserState state,
                                                     ApplicationInfo appInfo) {
        if (AppSystemEnv.isBlackPackage(appInfo.packageName))
            return false;
        
        if (!state.installed || state.hidden) {
            return false;
        }
        return true;
    }

    private static final java.util.concurrent.atomic.AtomicBoolean
            APACHE_MISSING_WARNED = new java.util.concurrent.atomic.AtomicBoolean();

    private static void fixJar(ApplicationInfo info, BPackage pkg) {
        // 真机实证（应用宝 daemon NoClassDefFound
        // org.apache.http.client.ClientProtocolException、DexPathList
        // 只有 guest base.apk）：旧 fixJar 二选一覆盖
        // sharedLibraryFiles——既抹掉 trichrome 等已有共享库
        // （Chrome 嫌疑），存在性误判时还注入不存在的 boot.jar。
        // 现按旧容器 v107：保留已有、通用解析 guest
        // uses-library/uses-optional-library（系统共享库表），
        // apache 全部存在的候选变体都补；bind 时
        // BActivityThread 再 addDexPath 进 guest 类加载器，
        // 不单靠 ai.sharedLibraryFiles 被 LoadedApk 采纳。
        top.niunaijun.blackbox.utils.SharedLibraryLogic.Exists exists =
                path -> FileUtils.isExist(path);
        int sdk = android.os.Build.VERSION.SDK_INT;
        java.util.List<String> declared = new java.util.ArrayList<>();
        if (pkg != null) {
            if (pkg.usesLibraries != null) declared.addAll(pkg.usesLibraries);
            if (pkg.usesOptionalLibraries != null)
                declared.addAll(pkg.usesOptionalLibraries);
        }
        java.util.List<String> resolved = new java.util.ArrayList<>(
                top.niunaijun.blackbox.utils.SharedLibraryLogic
                        .resolveUsesLibraries(sdk, declared,
                                systemSharedLibraryPaths(), exists));
        for (String apache : top.niunaijun.blackbox.utils.SharedLibraryLogic
                .resolvedApachePaths(sdk, exists))
            if (!resolved.contains(apache)) resolved.add(apache);
        info.sharedLibraryFiles = top.niunaijun.blackbox.utils
                .SharedLibraryLogic.merge(info.sharedLibraryFiles, resolved);
        if (top.niunaijun.blackbox.utils.SharedLibraryLogic.noneExists(sdk, exists)
                && APACHE_MISSING_WARNED.compareAndSet(false, true)) {
            android.util.Log.w("PackageManagerCompat",
                    "org.apache.http.legacy 候选 jar 均不存在（sdk=" + sdk
                            + "），已注入偏好路径 "
                            + top.niunaijun.blackbox.utils.SharedLibraryLogic
                                    .apacheCandidates(sdk).get(0)
                            + "；依赖 org.apache.http 的 guest 仍可能 "
                            + "NoClassDefFound，须按设备实际共享库路径归因");
            top.niunaijun.blackbox.EngineDiag.log("compat",
                    "stage=apache_legacy_missing sdk=" + sdk
                            + " preferred=" + top.niunaijun.blackbox.utils
                            .SharedLibraryLogic.apacheCandidates(sdk).get(0));
        }
    }

    private static volatile java.util.Map<String, String> sSystemLibPaths;

    /** 系统共享库表（名称→路径，真实 PM getSharedLibraries，缓存一次）。 */
    private static java.util.Map<String, String> systemSharedLibraryPaths() {
        java.util.Map<String, String> cached = sSystemLibPaths;
        if (cached != null) return cached;
        java.util.Map<String, String> out = new java.util.HashMap<>();
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                for (android.content.pm.SharedLibraryInfo lib
                        : BlackBoxCore.getPackageManager().getSharedLibraries(0)) {
                    // getPath() 为隐藏 API，反射取（被拦则该库不解析，
                    // apache 候选路径不依赖系统表仍可补）
                    String path = null;
                    try {
                        Object v = lib.getClass().getMethod("getPath").invoke(lib);
                        if (v != null) path = String.valueOf(v);
                    } catch (Throwable ignored) {}
                    if (lib != null && lib.getName() != null && path != null)
                        out.put(lib.getName(), path);
                }
            }
        } catch (Throwable ignored) {
            // 拿不到系统表时只靠 apache 候选与已有 sharedLibraryFiles，
            // 不假装已解析其余 uses-library。
        }
        sSystemLibPaths = out;
        return out;
    }

    public static Resources getResources(Context context, ApplicationInfo appInfo) {
        BPackageSettings ps = BPackageManagerService.get().getBPackageSetting(appInfo.packageName);
        if (ps != null) {
            AssetManager assets = BRAssetManager.get()._new();
            BRAssetManager.get(assets).addAssetPath(ps.pkg.baseCodePath);
            try {
                if (appInfo.splitSourceDirs != null) {
                    for (String split : appInfo.splitSourceDirs) BRAssetManager.get(assets).addAssetPath(split);
                }
                // 共享库 apk（如 trichrome 的 icudtl.dat）一并加入
                // asset 路径，否则 guest assets 缺失（旧容器 v0.4.16）。
                if (appInfo.sharedLibraryFiles != null) {
                    for (String lib : appInfo.sharedLibraryFiles) {
                        if (lib != null && lib.endsWith(".apk")) {
                            BRAssetManager.get(assets).addAssetPath(lib);
                        }
                    }
                }
            } catch (Throwable ignored) {}
            Resources hostRes = context.getResources();
            return new Resources(assets, hostRes.getDisplayMetrics(), hostRes.getConfiguration());
        }
        return null;
    }
}
