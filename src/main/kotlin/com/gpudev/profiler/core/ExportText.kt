package com.gpudev.profiler.core

/**
 * Field encodings shared by every profiler export, so CSV/Markdown written from different
 * features escape identically.
 *
 * CSV follows RFC 4180: a field is quoted when it contains a comma, a quote, or a line break,
 * and embedded quotes are doubled. Markdown cannot quote, so it escapes the table separator
 * with a backslash and folds line breaks into `<br>`; a backslash is escaped first so the
 * escaping round-trips.
 */
internal object ExportText {

    fun csvField(value: String): String {
        val safeValue = if (value.firstOrNull()?.let { it in "=+-@\t\r\n" } == true) "'$value" else value
        val needsQuotes = safeValue.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuotes) "\"${safeValue.replace("\"", "\"\"")}\"" else safeValue
    }

    fun markdownField(value: String): String = value
        .replace("\\", "\\\\")
        .replace("|", "\\|")
        .replace("\r\n", "<br>")
        .replace("\n", "<br>")
        .replace("\r", "<br>")
}
