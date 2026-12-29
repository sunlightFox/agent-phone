package dev.agentphone.dsh.runtime

import java.io.File

private val credential = Regex(
    """(?i)(?:\bbearer\s+|\b(?:(?:mcp|web|dsh_web)[_-]?)?token["']?\s*[:=]\s*["']?|\bapi[_-]?key["']?\s*[:=]\s*["']?)[^\s"',;&}]+"""
)
private val accessDenied = Regex("""(?i)\b(?:errno|error)\s*[=:]?\s*13\b|\bEACCES\b|permission denied""")

internal fun exceptionDetail(error: Throwable) = generateSequence(error) { it.cause }
    .take(5).joinToString("\n") { it.toString() }

internal fun replaceSecret(text: String, secret: String) =
    if (secret.isEmpty()) text else text.replace(secret, "<redacted>")

/** 先整串替换已知令牌和带标签的凭据，再限长，避免在边界处泄漏令牌前缀。 */
internal fun safeDiagnostic(
    text: String,
    mcpToken: String = "",
    webToken: String = "",
    redact: (String, String) -> String = ::replaceSecret,
    limit: Int = 3072,
): String {
    var safe = text
    for (secret in listOf(mcpToken, webToken).sortedByDescending { it.length }) {
        if (secret.isNotEmpty()) safe = redact(safe, secret)
    }
    return credential.replace(safe, "<redacted>").take(limit)
}

internal fun startDetail(node: File, error: Exception): String {
    val detail = exceptionDetail(error)
    return buildString {
        appendLine("无法启动 Node 进程")
        appendLine("node=${fileStatus(node)}")
        if (accessDenied.containsMatchIn(detail)) {
            appendLine("errno=13 / EACCES：请检查 W^X、SELinux 与 APK 原生库提取。targetSdk 35 不能直接执行 filesDir 中的程序")
        }
        append(detail)
    }
}
