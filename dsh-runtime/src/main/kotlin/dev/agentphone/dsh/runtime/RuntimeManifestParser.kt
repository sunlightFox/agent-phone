package dev.agentphone.dsh.runtime

internal const val CA_PATH = "ca/ca-bundle.pem"

internal fun validAssetPath(path: String): Boolean =
    path.length <= 1024 && path.count { it == '/' } < 64 &&
        path.none { it == '\\' || it == ':' || it.code < 32 } &&
        path.split('/').none { it.isEmpty() || it == "." || it == ".." }

internal fun lockPath(path: String) = ".lock" in path.split('/')

object RuntimeManifestParser {
    fun parse(text: String): RuntimeManifest {
        val root = Fields(ManifestJson(text).read(), "manifest")
        val files = root.list("files").map {
            val file = Fields(it, "files[]")
            RuntimeFile(file.string("path"), file.size(), file.string("sha256")).also { record ->
                require(validAssetPath(record.path) && !lockPath(record.path) &&
                    record.path.substringBefore('/') !in setOf("COMPLETE", ".asset-manifest")) {
                    "清单文件路径无效"
                }
                require(record.sha256.matches(Regex("[0-9a-fA-F]{64}"))) { "清单 SHA-256 无效" }
                file.finish()
            }
        }
        require(files.map { it.path }.toSet().size == files.size) { "清单文件路径重复" }
        val manifest = RuntimeManifest(
            root.string("version"), root.string("abi"), files, root.string("source"), root.string("license"),
            root.string("nodePath"), root.string("entryPath"), root.strings("executables"),
            root.strings("provides"), root.list("presets").map {
                val preset = Fields(it, "presets[]")
                Preset(preset.string("name"), preset.strings("references")).also { preset.finish() }
            },
        )
        root.finish()
        return manifest
    }

    private class Fields(value: Any?, private val name: String) {
        private val fields = (value as? Map<*, *>)?.entries?.associateTo(linkedMapOf<String, Any?>()) {
            (it.key as String) to it.value
        } ?: throw IllegalArgumentException("$name 必须是对象")
        private fun bad(key: String): Nothing = throw IllegalArgumentException("$name.$key 缺失或类型无效")
        fun string(key: String) = stringValue(fields.remove(key), key)
        fun list(key: String) = fields.remove(key) as? List<*> ?: bad(key)
        fun strings(key: String) = list(key).map { stringValue(it, key) }
        fun size() = (fields.remove("size") as? Long)?.takeIf { it >= 0 } ?: bad("size")
        fun finish() = require(fields.isEmpty()) { "$name 含未知字段" }
        private fun stringValue(value: Any?, key: String) =
            (value as? String)?.takeIf { it.isNotBlank() && it.none { ch -> ch.code < 32 } } ?: bad(key)
    }
}

/** 清单只使用对象、数组、字符串和整数。 */
private class ManifestJson(private val input: String) {
    private var offset = 0

    fun read(): Any {
        val value = value(0)
        whitespace()
        if (offset != input.length) invalid()
        return value
    }

    private fun value(depth: Int): Any {
        if (depth > 12) invalid()
        whitespace()
        return when (input.getOrNull(offset) ?: invalid()) {
            '{' -> {
                offset++
                val fields = linkedMapOf<String, Any>()
                members('}') {
                    val key = string()
                    if (!take(':') || key in fields) invalid()
                    fields[key] = value(depth + 1)
                }
                fields
            }
            '[' -> {
                offset++
                val items = mutableListOf<Any>()
                members(']') { items.add(value(depth + 1)) }
                items
            }
            '"' -> string()
            '-', in '0'..'9' -> integer()
            else -> invalid()
        }
    }

    private fun members(end: Char, member: () -> Unit) {
        if (take(end)) return
        do {
            whitespace()
            member()
            if (take(end)) return
        } while (take(','))
        invalid()
    }

    private fun integer(): Long {
        val start = offset
        if (input[offset] == '-') offset++
        when (input.getOrNull(offset) ?: invalid()) {
            '0' -> offset++
            in '1'..'9' -> while ((input.getOrNull(offset) ?: '\u0000') in '0'..'9') offset++
            else -> invalid()
        }
        return input.substring(start, offset).toLongOrNull() ?: invalid()
    }

    private fun string(): String {
        if (input.getOrNull(offset++) != '"') invalid()
        val out = StringBuilder()
        while (offset < input.length) {
            val ch = input[offset++]
            when {
                ch == '"' -> return out.toString()
                ch == '\\' -> out.append(escape())
                ch.code < 32 -> invalid()
                else -> out.append(ch)
            }
        }
        invalid()
    }

    private fun escape(): Char = when (val ch = input.getOrNull(offset++) ?: invalid()) {
        '"', '\\', '/' -> ch
        'b' -> '\b'
        'f' -> '\u000c'
        'n' -> '\n'
        'r' -> '\r'
        't' -> '\t'
        'u' -> {
            if (offset + 4 > input.length) invalid()
            val digits = input.substring(offset, offset + 4)
            if (digits.length != 4 || digits.any { it !in "0123456789abcdefABCDEF" }) invalid()
            offset += 4
            digits.toInt(16).toChar()
        }
        else -> invalid()
    }

    private fun whitespace() {
        while (offset < input.length && input[offset] in " \t\r\n") offset++
    }

    private fun take(ch: Char): Boolean {
        whitespace()
        if (input.getOrNull(offset) != ch) return false
        offset++
        return true
    }

    private fun invalid(): Nothing = throw IllegalArgumentException("清单 JSON 无效（位置 $offset）")
}
