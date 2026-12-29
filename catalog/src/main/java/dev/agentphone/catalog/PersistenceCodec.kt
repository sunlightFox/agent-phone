package dev.agentphone.catalog

import dev.agentphone.contracts.*
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64

data class ApkStamp(val size: Long, val modified: Long) {
    companion object {
        fun read(file: File) = ApkStamp(file.length(), file.lastModified())
    }
}

data class PersistedItem(
    val phase: BootstrapPhase,
    val attempt: Int,
    val source: BootstrapSource,
    val userRemoved: Boolean,
    val ready: Boolean,
    val displayName: String? = null,
    val packageName: String? = null,
    val versionName: String? = null,
    val versionCode: Long? = null,
    val signerSha256: String? = null,
    val baseApkPath: String? = null,
    val splitApkPaths: List<String> = emptyList(),
    val licenseNote: String? = null,
    val baseApkBytes: Long? = null,
    val verifiedSha256: String? = null,
    val appId: AppId? = null,
    val sortOrder: Int? = null,
    val apkSha256: String? = null,
    val apkStamp: ApkStamp? = null,
    val binding: EngineBinding? = null,
) {
    fun restore(base: CatalogRecord) = base.copy(
        source = source,
        displayName = displayName ?: base.displayName,
        sortOrder = sortOrder ?: base.sortOrder,
        packageName = packageName ?: base.packageName,
        versionName = versionName,
        versionCode = versionCode,
        signerSha256 = signerSha256,
        baseApkPath = baseApkPath?.takeIf { it.startsWith("/") },
        splitApkPaths = splitApkPaths,
        licenseNote = licenseNote,
        ready = ready,
        baseApkBytes = baseApkBytes,
        verifiedSha256 = verifiedSha256,
        apkSha256 = apkSha256,
        apkStamp = apkStamp,
        binding = binding,
    ).withReadyIcon()

    companion object {
        fun fromReady(record: CatalogRecord, attempt: Int) = PersistedItem(
            BootstrapPhase.READY, attempt, record.source, userRemoved = false, ready = true,
            displayName = record.displayName,
            packageName = record.packageName,
            versionName = record.versionName,
            versionCode = record.versionCode,
            signerSha256 = record.signerSha256,
            baseApkPath = record.baseApkPath,
            splitApkPaths = record.splitApkPaths,
            licenseNote = record.licenseNote,
            baseApkBytes = record.baseApkBytes,
            verifiedSha256 = record.verifiedSha256,
            appId = record.appId,
            sortOrder = record.sortOrder,
            apkSha256 = record.apkSha256,
            apkStamp = record.apkStamp,
            binding = record.binding,
        )
    }
}

/** The first 13 lines retain the legacy layout. Line 14 holds identity and engine metadata.
 * Optional lines 15 and 16 hold the byte count and verification receipt from bootstrap.
 * Base64 protects line and list separators, including in paths.
 */
object BootstrapPersistenceCodec {
    private fun field(value: String?): String =
        if (value == null) "-" else "+" + Base64.getEncoder().encodeToString(value.toByteArray())

    private fun parseField(value: String): String? {
        if (value == "-") return null
        require(value.startsWith('+'))
        return Base64.getDecoder().decode(value.substring(1)).toString(Charsets.UTF_8)
    }

    fun encode(item: PersistedItem): String = with(item) {
        buildList {
            addAll(listOf(
                phase.name, attempt.toString(), source.name, userRemoved.toString(), ready.toString(),
                field(displayName), field(packageName), field(versionName), versionCode?.toString() ?: "-",
                field(signerSha256), field(baseApkPath), splitApkPaths.joinToString(",") { field(it) },
                field(licenseNote),
            ))
            val extra = mutableListOf(field(appId?.value), sortOrder?.toString() ?: "-", field(apkSha256))
            apkStamp?.let { extra += listOf(it.size.toString(), it.modified.toString()) }
            binding?.let {
                extra += listOf(field(it.dataSpaceId), it.generation.toString(), field(it.basePath),
                    field(it.abi), it.installedAtEpochMs.toString())
            }
            add(extra.joinToString(","))
            if (baseApkBytes != null || verifiedSha256 != null) {
                add(baseApkBytes?.toString() ?: "-")
                add(field(verifiedSha256))
            }
        }.joinToString("\n")
    }

    fun decode(text: String): PersistedItem? {
        return try {
            val p = text.trim().lines()
            if (p.size !in setOf(5, 13, 14, 15, 16)) return null
            val header = PersistedItem(
                BootstrapPhase.valueOf(p[0]), p[1].toInt(), BootstrapSource.valueOf(p[2]),
                p[3].toBooleanStrict(), p[4].toBooleanStrict(),
            )
            if (header.attempt < 0) return null
            if (p.size == 5) return header
            val hasExtra = p.size == 14 || p.size == 16
            val receipt = when (p.size) {
                15 -> 13
                16 -> 14
                else -> p.size
            }
            val item = header.copy(
                displayName = parseField(p[5]),
                packageName = parseField(p[6]),
                versionName = parseField(p[7]),
                versionCode = p[8].takeUnless { it == "-" }?.toLong(),
                signerSha256 = parseField(p[9]),
                baseApkPath = parseField(p[10]),
                splitApkPaths = if (p[11].isEmpty()) emptyList() else
                    p[11].split(',').map { requireNotNull(parseField(it)) },
                licenseNote = parseField(p[12]),
                baseApkBytes = p.getOrNull(receipt)?.takeUnless { it == "-" }?.toLong(),
                verifiedSha256 = p.getOrNull(receipt + 1)?.let(::parseField),
            )
            if (hasExtra) decodeExtra(item, p[13]) else item
        } catch (_: IllegalArgumentException) { null }
    }

    private fun decodeExtra(item: PersistedItem, line: String): PersistedItem? {
        val extra = line.split(',')
        if (extra.size !in setOf(1, 3, 5, 8, 10)) return null
        val hasStamp = extra.size == 5 || extra.size == 10
        val stamp = if (hasStamp) ApkStamp(extra[3].toLong(), extra[4].toLong()) else null
        val binding = if (extra.size >= 8) {
            val start = if (hasStamp) 5 else 3
            EngineBinding(requireNotNull(parseField(extra[start])), extra[start + 1].toLong(),
                requireNotNull(parseField(extra[start + 2])), parseField(extra[start + 3]),
                extra[start + 4].toLong())
        } else null
        return item.copy(
            appId = parseField(extra[0])?.let(::AppId),
            sortOrder = extra.getOrNull(1)?.takeUnless { it == "-" }?.toInt(),
            apkSha256 = extra.getOrNull(2)?.let(::parseField),
            apkStamp = stamp,
            binding = binding,
        )
    }
}

object Sha256 {
    private fun format(hash: ByteArray) = hash.joinToString("") { "%02x".format(it) }

    fun hex(bytes: ByteArray): String = format(MessageDigest.getInstance("SHA-256").digest(bytes))
    fun hex(file: File): String = file.inputStream().use { hex(it) }
    fun hex(input: InputStream): String = copyAndHash(input, null)

    /** The caller owns both streams. Progress counts the bytes actually written. */
    fun copyAndHash(input: InputStream, output: OutputStream?, onProgress: (Long) -> Unit = {}): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        var done = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            output?.write(buffer, 0, count)
            digest.update(buffer, 0, count)
            done += count
            onProgress(done)
        }
        return format(digest.digest())
    }
}

/** Strict parser for the flat string-valued manifest/config JSON objects used by bootstrap assets. */
internal object FlatJson {
    fun parse(text: String): Map<String, String>? {
        val result = linkedMapOf<String, String>()
        var i = 0
        fun ws() { while (i < text.length && text[i].isWhitespace()) i++ }
        fun string(): String? {
            if (i >= text.length || text[i++] != '"') return null
            val out = StringBuilder()
            while (i < text.length) { val c = text[i++]; if (c == '"') return out.toString(); if (c == '\\') { if (i >= text.length) return null; val e = text[i++]; out.append(when (e) { '"' -> '"'; '\\' -> '\\'; '/' -> '/'; 'n' -> '\n'; 'r' -> '\r'; 't' -> '\t'; else -> return null }) } else out.append(c) }
            return null
        }
        ws(); if (i >= text.length || text[i++] != '{') return null; ws()
        if (i < text.length && text[i] == '}') { i++; ws(); return if (i == text.length) result else null }
        while (i < text.length) {
            ws(); val key = string() ?: return null; ws(); if (i >= text.length || text[i++] != ':') return null; ws(); val value = string() ?: return null
            if (result.put(key, value) != null) return null
            ws(); if (i >= text.length) return null; val c = text[i++]; if (c == '}') { ws(); return if (i == text.length) result else null }; if (c != ',') return null
        }
        return null
    }
}
