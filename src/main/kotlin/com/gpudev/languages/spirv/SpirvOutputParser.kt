/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv

/** One diagnostic extracted from glslc, glslangValidator or spirv-val output. */
internal data class SpirvDiagnostic(
    val file: String?,
    val line: Int?,
    val column: Int?,
    val severity: Severity,
    val message: String
) {
    enum class Severity { ERROR, WARNING, INFO }

    /**
     * The clickable console shape: `file:line: error: message`, or the bare message when the tool
     * reported no source position. [com.gpudev.ui.console.GpuSourceLineFilter] makes the prefix a
     * link to the shader.
     */
    fun display(): String {
        if (file == null) {
            val linePart = line?.let { "line $it: " }.orEmpty()
            return severity.name.lowercase() + ": " + linePart + message
        }
        val linePart = line?.let { ":$it" }.orEmpty()
        val columnPart = column?.let { ":$it" }.orEmpty()
        return "$file$linePart$columnPart: " + severity.name.lowercase() + ": " + message
    }
}

/**
 * Parses shader-tool diagnostics.
 *
 * glslc and clang-shaped tools print `path:line:col: error: message`. glslangValidator prefixes the
 * position with a severity token instead: `ERROR: path:line: message`, sometimes after a bare
 * `path` line. spirv-val prints `error: line N: message` without a path. All three shapes are
 * normalized so the console shows one `file:line: message` format.
 */
internal object SpirvOutputParser {

    private val GCC_STYLE = Regex("""^(.+?):(\d+)(?::(\d+))?:\s*(error|warning|note|info):\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val GLSLANG_STYLE = Regex("""^(ERROR|WARNING):\s*(.+?):(\d+):\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val SPIRV_VAL_STYLE = Regex("""^(error|warning):\s*line\s+(\d+):\s*(.*)$""", RegexOption.IGNORE_CASE)

    fun parse(output: String): List<SpirvDiagnostic> {
        val diagnostics = mutableListOf<SpirvDiagnostic>()
        for (rawLine in output.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val diagnostic = gccDiagnostic(line) ?: glslangDiagnostic(line) ?: spirvValDiagnostic(line)
            if (diagnostic != null) diagnostics += diagnostic
        }
        return diagnostics
    }

    private fun gccDiagnostic(line: String): SpirvDiagnostic? {
        val match = GCC_STYLE.find(line) ?: return null
        return SpirvDiagnostic(
            file = match.groupValues[1],
            line = match.groupValues[2].toIntOrNull(),
            column = match.groupValues[3].toIntOrNull(),
            severity = severity(match.groupValues[4]),
            message = match.groupValues[5]
        )
    }

    private fun glslangDiagnostic(line: String): SpirvDiagnostic? {
        val match = GLSLANG_STYLE.find(line) ?: return null
        return SpirvDiagnostic(
            file = match.groupValues[2],
            line = match.groupValues[3].toIntOrNull(),
            column = null,
            severity = severity(match.groupValues[1]),
            message = match.groupValues[4]
        )
    }

    private fun spirvValDiagnostic(line: String): SpirvDiagnostic? {
        val match = SPIRV_VAL_STYLE.find(line) ?: return null
        return SpirvDiagnostic(
            file = null,
            line = match.groupValues[2].toIntOrNull(),
            column = null,
            severity = severity(match.groupValues[1]),
            message = match.groupValues[3]
        )
    }

    fun errorCount(output: String): Int = parse(output).count { it.severity == SpirvDiagnostic.Severity.ERROR }

    fun warningCount(output: String): Int = parse(output).count { it.severity == SpirvDiagnostic.Severity.WARNING }

    /** At most [limit] diagnostics in the clickable console shape; errors come first. */
    fun firstDiagnostics(output: String, limit: Int = 10): List<String> =
        parse(output)
            .sortedBy { if (it.severity == SpirvDiagnostic.Severity.ERROR) 0 else 1 }
            .take(limit)
            .map { it.display() }

    private fun severity(raw: String): SpirvDiagnostic.Severity = when (raw.lowercase()) {
        "error" -> SpirvDiagnostic.Severity.ERROR
        "warning" -> SpirvDiagnostic.Severity.WARNING
        else -> SpirvDiagnostic.Severity.INFO
    }
}
