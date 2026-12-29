package dev.agentphone.dsh.runtime

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

internal const val NODE_NAME = "libnode.so"
internal const val EXTRACTION_HINT =
    "请检查 APK 的 arm64-v8a jniLibs 和 extractNativeLibs=true（useLegacyPackaging=true）"

// 保留 ELF 原有的 DT_NEEDED / SONAME。额外提供 PATH 中的 node 命令，主进程直接执行 libnode.so。
private val aliases = mapOf(
    "node" to NODE_NAME,
    "libcrypto.so.4" to "libcrypto.so",
    "libssl.so.4" to "libssl.so",
    "libicudata.so.79" to "libicudata.so",
    "libicui18n.so.79" to "libicui18n.so",
    "libicuuc.so.79" to "libicuuc.so",
    "libz.so.1" to "libz.so",
)

internal val nativeNames = aliases.values + listOf("libcares.so", "libsqlite3.so", "libc++_shared.so")

internal fun fileStatus(file: File) =
    "${file.absolutePath} exists=${file.exists()} canExecute=${file.canExecute()} length=${file.length()}"

internal fun checkNativeFiles(directory: File) {
    for (name in nativeNames) {
        val file = File(directory, name)
        if (!file.isFile || !file.canRead() || file.length() <= 0 || (name == NODE_NAME && !file.canExecute())) {
            throw IOException("nativeLibraryDir 文件不可用 ${fileStatus(file)} canRead=${file.canRead()}\n$EXTRACTION_HINT")
        }
    }
}

internal fun prepareNativeLinks(links: File, directory: File) {
    val path = links.toPath()
    require(!Files.isSymbolicLink(path)) { "原生链接目录不能是符号链接 $links" }
    Files.createDirectories(path)
    // 此目录会进入搜索路径。只接受预定的链接，不覆盖普通文件，也不沿旧目标写入。
    Files.newDirectoryStream(path).use { entries ->
        for (entry in entries) {
            require(entry.fileName.toString() in aliases && Files.isSymbolicLink(entry)) {
                "原生链接目录存在非预期文件 $entry"
            }
        }
    }
    for ((alias, name) in aliases) {
        val link = path.resolve(alias)
        val target = File(directory, name).toPath()
        try {
            // 覆盖安装会改变 /data/app/ 下的路径，包括已断开的旧链接。
            if (Files.exists(link, LinkOption.NOFOLLOW_LINKS) && Files.readSymbolicLink(link) != target) {
                Files.delete(link)
            }
            if (!Files.isSymbolicLink(link)) Files.createSymbolicLink(link, target)
            if (!Files.isSameFile(link, target)) throw IOException("原生链接目标不符")
        } catch (e: Exception) {
            throw IOException("无法准备原生链接 $link → $target", e)
        }
    }
}
