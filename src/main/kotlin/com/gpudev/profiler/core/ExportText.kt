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

    fun csvField(value: String): String = quote(if (needsFormulaGuard(value)) "'$value" else value)

    /**
     * Renders a numeric cell without the formula guard.
     *
     * Excel/LibreOffice treats a cell starting with `=`, `+`, `-`, `@`, a tab or a line break as a
     * formula, so free text gets an apostrophe prefix. A column this exporter formatted itself
     * (`+5.0`, `-12.5%`) is data: prefixing it would turn every metric column into text and break
     * the CSV for other consumers, so numbers go through [csvNumber] instead.
     */
    fun csvNumber(value: String): String = quote(value)

    fun markdownField(value: String): String = value
        .replace("\\", "\\\\")
        .replace("|", "\\|")
        .replace("\r\n", "<br>")
        .replace("\n", "<br>")
        .replace("\r", "<br>")

    private fun quote(value: String): String {
        val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuotes) "\"${value.replace("\"", "\"\"")}\"" else value
    }

    private fun needsFormulaGuard(value: String): Boolean =
        value.firstOrNull()?.let { it in "=+-@\t\r\n" } == true
}
