package dev.agentphone.catalog

import dev.agentphone.contracts.*

/** Stable launch identities and presentation defaults for the first-run catalog. */
object BuiltInApps {
    val DSH = CatalogRecord(BuiltInAppIds.DSH, "DeepSeek Harness", IconSource.BuiltIn("dsh"), 0, BootstrapSource.LOCAL_RUNTIME)
    val CHROME = CatalogRecord(AppId("browser.chrome"), "Chrome", IconSource.PackageIcon("com.android.chrome"), 1, BootstrapSource.HOST_REFERENCE, packageName = "com.android.chrome")
    val QQ_DOWNLOADER = CatalogRecord(AppId("market.qqdownloader"), "应用宝", IconSource.PackageIcon("com.tencent.android.qqdownloader"), 2, BootstrapSource.HOST_REFERENCE, packageName = "com.tencent.android.qqdownloader")
    val all = listOf(DSH, CHROME, QQ_DOWNLOADER)
}

data class EngineBinding(val dataSpaceId: String, val generation: Long, val basePath: String, val abi: String?,
    val installedAtEpochMs: Long)

data class CatalogRecord(
    val appId: AppId, val displayName: String, val iconSource: IconSource, val sortOrder: Int,
    val source: BootstrapSource, val packageName: String? = null, val versionName: String? = null,
    val versionCode: Long? = null, val signerSha256: String? = null, val baseApkPath: String? = null,
    val splitApkPaths: List<String> = emptyList(), val licenseNote: String? = null,
    val ready: Boolean = false,
    val baseApkBytes: Long? = null,
    val verifiedSha256: String? = null,
    val apkSha256: String? = null,
    val apkStamp: ApkStamp? = null,
    val binding: EngineBinding? = null,
)

/** Derive the icon from the published source, including after a move or a host update. */
internal fun CatalogRecord.withReadyIcon(): CatalogRecord {
    if (!ready) return this
    val icon = IconSource.forRecord(source, packageName, baseApkPath?.takeIf { it.startsWith("/") }, iconSource)
    return if (icon == iconSource) this else copy(iconSource = icon)
}

/** Synchronized, main-process single-writer catalog. */
class CatalogStore(initial: List<CatalogRecord> = BuiltInApps.all) {
    private val records = initial.associate { it.appId to it.withReadyIcon() }.toMutableMap()
    private val states = initial.associate { it.appId to BootstrapState(it.appId, BootstrapPhase.PENDING, source = it.source) }.toMutableMap()
    private val removed = mutableSetOf<AppId>()
    private val listeners = mutableSetOf<(DesktopCatalogSnapshot) -> Unit>()
    private var generation = 0L
    @Synchronized fun nextSortOrder(): Int =
        maxOf(BuiltInApps.all.size, (records.values.maxOfOrNull { it.sortOrder } ?: -1) + 1)

    @Synchronized fun snapshot(): DesktopCatalogSnapshot = makeSnapshot()
    /** Full MCP-facing directory. Desktop snapshots intentionally contain only ready entries. */
    @Synchronized fun recordsSnapshot(): List<Pair<CatalogRecord, BootstrapState?>> = records.values
        .sortedWith(compareBy<CatalogRecord>({ it.sortOrder }, { it.appId.value }))
        .map { it to states[it.appId] }
    @Synchronized fun subscribe(listener: (DesktopCatalogSnapshot) -> Unit): AutoCloseable {
        listeners += listener
        listener(makeSnapshot())
        return AutoCloseable { synchronized(this) { listeners -= listener } }
    }
    @Synchronized fun upsert(record: CatalogRecord, state: BootstrapState) {
        require(record.appId == state.appId)
        val published = record.withReadyIcon()
        if (records[record.appId] == published && states[record.appId] == state) return
        records[record.appId] = published
        states[record.appId] = state
        if (state.phase == BootstrapPhase.USER_REMOVED) removed += record.appId
        else if (state.phase == BootstrapPhase.READY) removed -= record.appId
        publish()
    }
    @Synchronized fun remove(appId: AppId) {
        records.remove(appId)
        if (BuiltInApps.all.none { it.appId == appId }) {
            states.remove(appId)
            removed.remove(appId)
        }
        publish()
    }
    @Synchronized fun markUserRemoved(appId: AppId, attempt: Int = states[appId]?.attempt ?: 0) {
        val r = records[appId] ?: BuiltInApps.all.firstOrNull { it.appId == appId } ?: return
        upsert(r.copy(ready = false), BootstrapState(appId, BootstrapPhase.USER_REMOVED, attempt = attempt, source = r.source))
    }
    @Synchronized fun state(appId: AppId) = states[appId]
    @Synchronized fun record(appId: AppId) = records[appId]
    @Synchronized fun isUserRemoved(appId: AppId) = appId in removed
    private fun publish() { generation++; val s = makeSnapshot(); listeners.toList().forEach { it(s) } }
    private fun makeSnapshot(): DesktopCatalogSnapshot {
        val entries = records.values.filter { it.ready && it.appId !in removed && states[it.appId]?.phase == BootstrapPhase.READY }
            .map { DesktopEntry(it.appId, it.displayName, it.iconSource, it.sortOrder) }
        val builtInStates = BuiltInApps.all.map { base ->
            states[base.appId] ?: BootstrapState(base.appId, BootstrapPhase.PENDING, source = base.source)
        }
        val builtInIds = builtInStates.mapTo(mutableSetOf()) { it.appId }
        val dynamicStates = recordsSnapshot().mapNotNull { (record, state) ->
            state?.takeUnless { record.appId in builtInIds }
        }
        val allStates = builtInStates + dynamicStates
        return DesktopCatalogSnapshot(generation, entries, BootstrapSnapshot(allStates))
    }
}
