package dev.agentphone.engine

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.zip.ZipFile

internal data class ArchiveManifest(
    val packageName: String,
    val splitName: String?,
    val requiredSplits: Set<String>,
    val requiresSplits: Boolean,
) {
    companion object {
        /** Read the compiled APK XML to distinguish a base from a standalone split. */
        fun read(zip: ZipFile): ArchiveManifest {
            val entry = requireNotNull(zip.getEntry("AndroidManifest.xml")) { "APK has no AndroidManifest.xml" }
            val bytes = zip.getInputStream(entry).use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    require(output.size() + size <= MAX_MANIFEST_SIZE) { "APK manifest is too large" }
                    output.write(buffer, 0, size)
                }
                output.toByteArray()
            }
            return BinaryManifest(bytes).read()
        }

        private const val MAX_MANIFEST_SIZE = 4 * 1024 * 1024
    }
}

private class BinaryManifest(bytes: ByteArray) {
    private val buffer = ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
    private lateinit var strings: StringPool

    fun read(): ArchiveManifest {
        val xml = chunk(0, buffer.limit())
        require(xml.type == 0x0003 && xml.end == buffer.limit()) { "Invalid compiled APK XML" }
        var position = xml.headerSize
        var depth = 0
        var manifest: Map<Attribute, String>? = null
        val dependencies = linkedSetOf<String>()
        while (position < xml.end) {
            val node = chunk(position, xml.end)
            when (node.type) {
                0x0001 -> strings = StringPool(node)
                0x0102 -> {
                    val extension = position + node.headerSize
                    require(node.end - extension >= 20) { "Truncated XML start element" }
                    val name = strings.read(buffer.getInt(extension + 4))
                    when {
                        depth == 0 -> {
                            require(name == "manifest" && manifest == null) { "Invalid APK manifest root" }
                            manifest = attributes(node, extension)
                            manifest[Attribute(null, "configForSplit")]?.takeIf(String::isNotEmpty)?.let(dependencies::add)
                        }
                        depth == 1 && name == "uses-split" -> {
                            val dependency = attributes(node, extension)[Attribute(ANDROID_NS, "name")]
                            require(!dependency.isNullOrBlank()) { "uses-split has no name" }
                            dependencies.add(dependency)
                        }
                    }
                    depth++
                }
                0x0103 -> {
                    require(depth > 0) { "Unbalanced APK manifest" }
                    depth--
                }
            }
            position = node.end
        }
        val root = requireNotNull(manifest) { "APK has no manifest root" }
        require(depth == 0) { "Unbalanced APK manifest" }
        val packageName = root[Attribute(null, "package")]
        require(!packageName.isNullOrBlank()) { "APK manifest has no package name" }
        val splitRequired = root[Attribute(ANDROID_NS, "isSplitRequired")] == "true"
        // Specific split-type closure is left to the platform/integration layer. At minimum require splits.
        val splitTypes = !root[Attribute(ANDROID_NS, "requiredSplitTypes")].isNullOrBlank()
        return ArchiveManifest(packageName, root[Attribute(null, "split")], dependencies, splitRequired || splitTypes)
    }

    private fun attributes(node: Chunk, extension: Int): Map<Attribute, String> {
        val start = extension + u16(extension + 8)
        val size = u16(extension + 10)
        val count = u16(extension + 12)
        require(start >= extension + 20 && start <= node.end && size >= 20 && count <= (node.end - start) / size) {
            "Invalid XML attributes"
        }
        val attributes = mutableMapOf<Attribute, String>()
        repeat(count) { index ->
            val offset = start + index * size
            val name = Attribute(strings.read(buffer.getInt(offset)), requireNotNull(strings.read(buffer.getInt(offset + 4))))
            val raw = strings.read(buffer.getInt(offset + 8))
            val value = buffer.getInt(offset + 16)
            val decoded = when (buffer.get(offset + 15).toInt() and 0xff) {
                0x03 -> requireNotNull(strings.read(value))
                0x12 -> (value != 0).toString()
                else -> raw ?: value.toString()
            }
            require(attributes.put(name, decoded) == null) { "Duplicate XML attribute" }
        }
        return attributes
    }

    private fun chunk(position: Int, limit: Int): Chunk {
        require(limit - position >= 8) { "Truncated XML chunk" }
        val header = u16(position + 2)
        val size = buffer.getInt(position + 4)
        require(header >= 8 && size >= header && size <= limit - position) { "Invalid XML chunk size" }
        return Chunk(u16(position), position, header, position + size)
    }

    private fun u16(offset: Int) = buffer.getShort(offset).toInt() and 0xffff

    private inner class StringPool(private val chunk: Chunk) {
        private val offsets = chunk.start + chunk.headerSize
        private val count: Int
        private val start: Int
        private val utf8: Boolean

        init {
            require(chunk.headerSize >= 28) { "Truncated XML string pool" }
            count = buffer.getInt(chunk.start + 8)
            val relativeStart = buffer.getInt(chunk.start + 20)
            require(relativeStart in chunk.headerSize..(chunk.end - chunk.start)) { "Invalid XML string pool start" }
            start = chunk.start + relativeStart
            require(count in 0..((start - offsets) / 4)) { "Invalid XML string pool count" }
            utf8 = buffer.getInt(chunk.start + 16) and 0x100 != 0
        }

        fun read(index: Int): String? {
            if (index == -1) return null
            require(index in 0 until count) { "Invalid XML string index" }
            val offset = buffer.getInt(offsets + index * 4)
            require(offset in 0 until (chunk.end - start)) { "Invalid XML string offset" }
            val position = start + offset
            val available = chunk.end - position
            val view = buffer.duplicate().order(LITTLE_ENDIAN)
            view.position(position)
            view.limit(chunk.end)
            val length = if (utf8) {
                readUtf8Length(view) // UTF-16 code unit count
                readUtf8Length(view)
            } else {
                val first = view.short.toInt() and 0xffff
                val units = if (first and 0x8000 != 0) {
                    ((first and 0x7fff) shl 16) or (view.short.toInt() and 0xffff)
                } else {
                    first
                }
                require(units <= available / 2) { "Invalid UTF-16 XML string length" }
                units * 2
            }
            val terminator = if (utf8) 1 else 2
            require(length <= view.remaining() - terminator) { "Truncated XML string" }
            val value = ByteArray(length)
            view.get(value)
            return String(value, if (utf8) Charsets.UTF_8 else Charsets.UTF_16LE)
        }

        private fun readUtf8Length(view: ByteBuffer): Int {
            val first = view.get().toInt() and 0xff
            return if (first and 0x80 == 0) first else ((first and 0x7f) shl 8) or (view.get().toInt() and 0xff)
        }
    }

    private data class Attribute(val namespace: String?, val name: String)
    private data class Chunk(val type: Int, val start: Int, val headerSize: Int, val end: Int)

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
