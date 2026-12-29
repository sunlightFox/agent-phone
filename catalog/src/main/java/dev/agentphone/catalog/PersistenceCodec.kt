package dev.agentphone.catalog

import dev.agentphone.contracts.*
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64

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
) {
    fun restore(base: CatalogRecord) = base.copy(
        source = source,
        displayName = displayName ?: base.displayName,
        packageName = packageName ?: base.packageName,
        versionName = versionName,
        versionCode = versionCode,
        signerSha256 = signerSha256,
        baseApkPath = baseApkPath,
        splitApkPaths = splitApkPaths,
        licenseNote = licenseNote,
        ready = ready,
    )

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
        )
    }
}

/** Keep the five original lines. Base64 protects line and list separators, including in paths. */
object BootstrapPersistenceCodec {
    private fun field(value: String?): String =
        if (value == null) "-" else "+" + Base64.getEncoder().encodeToString(value.toByteArray())

    private fun parseField(value: String): String? {
        if (value == "-") return null
        require(value.startsWith('+'))
        return Base64.getDecoder().decode(value.substring(1)).toString(Charsets.UTF_8)
    }

    fun encode(item: PersistedItem): String = with(item) {
        listOf(
            phase.name, attempt.toString(), source.name, userRemoved.toString(), ready.toString(),
            field(displayName), field(packageName), field(versionName), versionCode?.toString() ?: "-",
            field(signerSha256), field(baseApkPath), splitApkPaths.joinToString(",") { field(it) },
            field(licenseNote),
        ).joinToString("\n")
    }

    fun decode(text: String): PersistedItem? {
        return try {
            val p = text.trim().lines()
            if (p.size != 5 && p.size != 13) return null
            val header = PersistedItem(
                BootstrapPhase.valueOf(p[0]), p[1].toInt(), BootstrapSource.valueOf(p[2]),
                p[3].toBooleanStrict(), p[4].toBooleanStrict(),
            )
            if (header.attempt < 0) return null
            if (p.size == 5) return header
            header.copy(
                displayName = parseField(p[5]),
                packageName = parseField(p[6]),
                versionName = parseField(p[7]),
                versionCode = p[8].takeUnless { it == "-" }?.toLong(),
                signerSha256 = parseField(p[9]),
                baseApkPath = parseField(p[10]),
                splitApkPaths = if (p[11].isEmpty()) emptyList() else
                    p[11].split(',').map { requireNotNull(parseField(it)) },
                licenseNote = parseField(p[12]),
            )
        } catch (_: IllegalArgumentException) { null }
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
