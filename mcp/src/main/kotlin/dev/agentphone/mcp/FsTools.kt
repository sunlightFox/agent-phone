package dev.agentphone.mcp

import dev.agentphone.bridge.*
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.util.ArrayDeque

private const val PAGE_BYTES = 65_536
private const val LIST_LIMIT = 500
private const val TREE_LIMIT = 1_000
private const val MAX_DEPTH = 4

/** Register against the container files directory, not the dsh working directory. */
fun ToolRegistry.registerFsTools(root: File) {
    val fs = ContainerFiles(root.canonicalFile.toPath())
    val version = ContractVersion("1.0")
    val path = JsonSchema(JsonType.STRING, description = "相对 files/ 的路径，空串或 . 表示根，不接受绝对路径、.. 或符号链接")
    register(ToolDescriptor("fs_list", version, "先列容器目录再读文件。每层目录在前，按名称排序，单层最多 500 项，递归最多 1000 项。",
        JsonSchema(JsonType.OBJECT, mapOf(
            "path" to path,
            "recursive" to JsonSchema(JsonType.BOOLEAN, description = "默认 false，省略 path 时从根目录开始"),
            "maxDepth" to JsonSchema(JsonType.NUMBER, description = "递归深度，整数 1..4，默认 4，直接子项为 1"),
            "offset" to JsonSchema(JsonType.NUMBER, description = "非递归时跳过的条目数，非负整数，默认 0"),
        ), additionalProperties = false), SideEffect.READ_ONLY)) { call ->
        fs.access(call.arguments["path"] as? String ?: "") { fs.list(it, call.arguments) }
    }
    register(ToolDescriptor("fs_read", version, "读取 fs_list 确认过的 UTF-8 文本。截断时用 nextOffset 续读，NOT_FOUND 时查看 parentEntries。",
        JsonSchema(JsonType.OBJECT, mapOf(
            "path" to path,
            "offset" to JsonSchema(JsonType.NUMBER, description = "起始字节，非负整数，默认 0，须位于 UTF-8 字符边界"),
            "limit" to JsonSchema(JsonType.NUMBER, description = "字节上限，整数 1..65536，默认 65536，须容纳至少一个完整字符"),
        ), required = setOf("path"), additionalProperties = false), SideEffect.READ_ONLY)) { call ->
        fs.access(call.arguments.getValue("path") as String) { fs.read(it, call.arguments) }
    }
}

private fun Map<String, Any?>.integer(key: String, default: Long, range: LongRange): Long {
    val number = this[key] as? Number ?: return default
    val value = number.toLong()
    require(value in range && value.toDouble() == number.toDouble()) { "$key 必须是 $range 范围内的整数" }
    return value
}

// The bridge enum has no filesystem codes. MCP forwards content.code when the enum is null.
private fun failure(code: String, message: String, vararg details: Pair<String, Any?>) =
    ToolResult(mapOf("code" to code, "message" to message, *details), isError = true)

private class ContainerFiles(private val root: Path) {
    private fun denied() = failure("PATH_DENIED", "仅支持 files/ 下的相对路径，不跟随符号链接")

    fun access(path: String, operation: (Path) -> ToolResult): ToolResult {
        if ('\u0000' in path || File(path).isAbsolute || ".." in path.split('/')) return denied()
        try {
            var current = root
            for (part in path.split('/')) {
                if (part.isEmpty() || part == ".") continue
                val child = current.resolve(part)
                val attrs = try {
                    attributes(child)
                } catch (_: NoSuchFileException) {
                    return failure("NOT_FOUND", "路径不存在，请按 parentEntries 纠正路径",
                        "parentPath" to relative(current), "parentEntries" to children(current).take(20).map { it.name })
                }
                if (attrs.isSymbolicLink) return denied()
                current = child
            }
            if (!inside(current)) return denied()
            return operation(current)
        } catch (_: IOException) {
            return failure("IO_ERROR", "无法访问文件或目录，请重新列目录核实")
        } catch (_: SecurityException) {
            return denied()
        }
    }

    private fun inside(path: Path) = path.toFile().canonicalFile.toPath().startsWith(root)
    private fun relative(path: Path) = root.relativize(path).toString().ifEmpty { "." }
    private fun attributes(path: Path) = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

    private class Entry(val path: Path, val attrs: BasicFileAttributes) {
        val name = path.fileName.toString()
    }

    private fun children(dir: Path): List<Entry> {
        if (!inside(dir) || !Files.isDirectory(dir, NOFOLLOW_LINKS)) throw SecurityException()
        return Files.newDirectoryStream(dir).use { stream ->
            stream.mapNotNull { child ->
                val attrs = try {
                    attributes(child)
                } catch (_: NoSuchFileException) {
                    return@mapNotNull null // Downloads and staging files may disappear during enumeration.
                }
                if (attrs.isDirectory || attrs.isRegularFile) Entry(child, attrs) else null
            }.sortedWith(compareByDescending<Entry> { it.attrs.isDirectory }.thenBy { it.name })
        }
    }

    fun list(path: Path, args: Map<String, Any?>): ToolResult {
        val recursive = args["recursive"] == true
        val depth = args.integer("maxDepth", MAX_DEPTH.toLong(), 1L..MAX_DEPTH.toLong()).toInt()
        val offset = args.integer("offset", 0, 0L..Int.MAX_VALUE.toLong()).toInt()
        require(!recursive || offset == 0) { "递归时不支持 offset" }
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) return failure("NOT_DIRECTORY", "请对文件使用 fs_read")

        if (!recursive) {
            val children = children(path)
            val page = children.drop(offset).take(LIST_LIMIT)
            val truncated = offset + page.size < children.size
            return ToolResult(mapOf("entries" to page.map(::listingEntry), "total" to children.size,
                "totalExact" to true, "truncated" to truncated,
                "nextOffset" to (offset + page.size).takeIf { truncated }))
        }

        val entries = mutableListOf<Map<String, Any>>()
        val pending = ArrayDeque<Pair<Path, Int>>()
        pending.add(path to 1)
        var total = 0
        var truncated = false
        traversal@ while (pending.isNotEmpty()) {
            val (dir, level) = pending.removeFirst()
            for (child in children(dir)) {
                total++
                if (total > TREE_LIMIT) {
                    truncated = true
                    break@traversal
                }
                entries += listingEntry(child)
                if (level < depth && child.attrs.isDirectory) pending.add(child.path to level + 1)
            }
        }
        return ToolResult(mapOf("entries" to entries, "total" to total, "totalExact" to !truncated,
            "truncated" to truncated, "nextOffset" to null))
    }

    private fun listingEntry(child: Entry): Map<String, Any> = mapOf(
        "name" to child.name, "path" to relative(child.path),
        "type" to if (child.attrs.isDirectory) "dir" else "file",
        "size" to child.attrs.size(), "modifiedAt" to child.attrs.lastModifiedTime().toMillis(),
    )

    fun read(path: Path, args: Map<String, Any?>): ToolResult {
        val offset = args.integer("offset", 0, 0L..Long.MAX_VALUE)
        val limit = args.integer("limit", PAGE_BYTES.toLong(), 1L..PAGE_BYTES.toLong()).toInt()
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return failure("NOT_FILE", "请用 fs_list 查看目录")

        Files.newByteChannel(path, READ, NOFOLLOW_LINKS).use { file ->
            val size = file.size()
            if (offset > size) return failure("INVALID_RANGE", "offset 超出文件大小", "size" to size)
            file.position(offset)
            val bytes = ByteBuffer.allocate(minOf(size - offset, limit.toLong()).toInt())
            while (bytes.hasRemaining() && file.read(bytes) > 0) { /* fill one page */ }
            bytes.flip()
            if (offset > 0 && bytes.hasRemaining() && (bytes.get(0).toInt() and 0xc0) == 0x80) {
                val prefixStart = (offset - 3).coerceAtLeast(0)
                file.position(prefixStart)
                val prefix = ByteBuffer.allocate((offset - prefixStart).toInt())
                while (prefix.hasRemaining() && file.read(prefix) > 0) { /* read UTF-8 prefix */ }
                prefix.flip()
                val prefixChars = CharBuffer.allocate(prefix.remaining())
                val prefixResult = Charsets.UTF_8.newDecoder().decode(prefix, prefixChars, false)
                if (!prefixResult.isError && prefix.hasRemaining()) {
                    return failure("INVALID_RANGE", "offset 必须位于字符边界，请使用 nextOffset", "size" to size)
                }
            }
            // A split UTF-8 suffix remains unconsumed and is read again on the next page.
            val chars = CharBuffer.allocate(bytes.remaining())
            val result = Charsets.UTF_8.newDecoder().decode(bytes, chars, offset + bytes.limit() == size)
            if (result.isError || bytes.array().take(bytes.limit()).contains(0.toByte())) {
                return failure("BINARY_FILE", "含 NUL 或非法 UTF-8，无法作为文本读取", "size" to size)
            }
            if (bytes.position() == 0 && offset < size) {
                return failure("INVALID_RANGE", "limit 太小，请至少为下一个字符保留 4 字节", "size" to size)
            }
            chars.flip()
            val next = offset + bytes.position()
            return ToolResult(mapOf("path" to relative(path), "text" to chars.toString(), "size" to size,
                "offset" to offset, "truncated" to (next < size), "nextOffset" to next.takeIf { it < size }))
        }
    }
}
