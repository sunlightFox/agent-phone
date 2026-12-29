package dev.agentphone.contracts

import java.util.Collections

/** catalog 提供的图标来源描述，由 desktop 按需加载实际图标。 */
sealed interface IconSource {
    /** desktop 按 catalog 提供的资源名查找内置图标。 */
    data class BuiltIn(val name: String) : IconSource

    /** desktop 优先读取宿主包图标，找不到时可读取同包名的 APK 图标。 */
    data class PackageIcon(val packageName: String, val apkPath: String? = null) : IconSource

    /** 已装入的 base APK 不依赖宿主安装同名包。 */
    data class ApkIcon(val apkPath: String, val packageName: String) : IconSource

    /** desktop 为已就绪但图标不可用的条目显示通用图标。 */
    data object Placeholder : IconSource

    companion object {
        fun forRecord(source: BootstrapSource, packageName: String?, apkPath: String?, fallback: IconSource): IconSource {
            if (source == BootstrapSource.LOCAL_RUNTIME) return fallback
            if (packageName.isNullOrBlank()) return Placeholder
            return PackageIcon(packageName, apkPath?.takeIf { it.startsWith("/") })
        }
    }
}

/** catalog 仅在应用已就绪且可点击时发布此条目。desktop 对所有应用使用同一格子和回调。 */
data class DesktopEntry(
    val appId: AppId,
    val displayName: String,
    val iconSource: IconSource,
    val sortOrder: Int,
) {
    init {
        require(displayName.isNotBlank()) { "displayName must not be blank" }
    }
}

/**
 * catalog 按代向 app 和 desktop 发布目录及对应的首次装入状态。
 * 构造时复制并按 sortOrder、appId 字符串依次升序排列，暴露不可修改的 [entries]。
 * 每个 AppId 至多出现一次。首次装入跟踪的条目须为 READY，其他应用无需装入记录。
 */
class DesktopCatalogSnapshot(
    val generation: Long,
    entries: List<DesktopEntry>,
    val bootstrap: BootstrapSnapshot,
) {
    val entries: List<DesktopEntry> = Collections.unmodifiableList(
        entries.sortedWith(compareBy({ it.sortOrder }, { it.appId.value })),
    )

    init {
        require(generation >= 0) { "generation must be non-negative" }
        val ids = mutableSetOf<AppId>()
        for (entry in this.entries) {
            require(ids.add(entry.appId)) { "Duplicate entry for ${entry.appId}" }
            val state = bootstrap.stateFor(entry.appId)
            require(state == null || state.phase == BootstrapPhase.READY) {
                "Entry ${entry.appId} is not ready"
            }
        }
    }
}
