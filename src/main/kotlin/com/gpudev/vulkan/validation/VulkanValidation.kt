/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.validation

import com.gpudev.vulkan.run.ConsoleOutput
import java.util.Locale

/** Severity printed by the Khronos validation layer. */
internal enum class ValidationSeverity(val label: String) {
    ERROR("Error"),
    WARNING("Warning"),
    INFO("Info"),
    VERBOSE("Verbose")
}

/** One `file:line`-shaped source reference, kept exactly as printed so the console can link it. */
internal data class ValidationLocation(val file: String, val line: Int? = null) {
    fun display(): String = if (line != null) "$file:$line" else file
}

/** One complete `Validation Error/Warning/...` block, including its continuation lines. */
internal data class ValidationFinding(
    val severity: ValidationSeverity,
    val vuid: String?,
    val message: String,
    val messageId: String? = null,
    val locations: List<ValidationLocation> = emptyList(),
    val objects: List<String> = emptyList(),
    val objectGroups: List<Int> = emptyList(),
    val specText: String? = null,
    val rawLines: List<String> = emptyList()
) {
    val firstLocation: ValidationLocation? get() = locations.firstOrNull()

    /** Single console line: severity, VUID, first clickable location, then the message. */
    fun consoleLine(): String = buildString {
        append(severity.label.padEnd(8))
        vuid?.let { append(it).append("  ") }
        firstLocation?.let { append(it.display()).append(" — ") }
        append(message.oneLine().take(MAX_MESSAGE_CHARS))
    }

    private fun String.oneLine(): String = replace(Regex("\\s+"), " ").trim()

    private companion object {
        const val MAX_MESSAGE_CHARS = 400
    }
}

/** Distinct VUID with the number of findings that named it. */
internal data class VuidCount(val vuid: String, val count: Int)

/**
 * Parsed result of one validation-enabled run.
 *
 * [rawOutput] is ANSI-stripped but otherwise untouched, so a surprising message can still be read
 * in full after the compact per-finding list.
 */
internal data class ValidationReport(
    val findings: List<ValidationFinding>,
    val rawOutput: String
) {
    val errorCount: Int get() = findings.count { it.severity == ValidationSeverity.ERROR }
    val warningCount: Int get() = findings.count { it.severity == ValidationSeverity.WARNING }
    val infoCount: Int get() = findings.count { it.severity == ValidationSeverity.INFO }
    val verboseCount: Int get() = findings.count { it.severity == ValidationSeverity.VERBOSE }
    val isClean: Boolean get() = findings.isEmpty()

    /** Most frequent VUIDs first; ties are alphabetical so the summary is deterministic. */
    val topVuids: List<VuidCount>
        get() = findings.mapNotNull(ValidationFinding::vuid)
            .groupingBy { it }
            .eachCount()
            .map { (vuid, count) -> VuidCount(vuid, count) }
            .sortedWith(compareByDescending<VuidCount> { it.count }.thenBy { it.vuid })

    /** `N errors, M warnings, top VUIDs: ...` — the one-line verdict for consoles and popups. */
    fun headline(): String {
        val parts = mutableListOf(countLabel(errorCount, "error"), countLabel(warningCount, "warning"))
        if (infoCount > 0) parts += "$infoCount info"
        if (verboseCount > 0) parts += "$verboseCount verbose"
        val top = topVuids.take(TOP_VUID_LIMIT).joinToString { "${it.vuid} (${it.count})" }
        parts += if (top.isEmpty()) "top VUIDs: none" else "top VUIDs: $top"
        return parts.joinToString(", ")
    }

    /** Summary, one line per finding, then the bounded raw output. */
    fun consoleBody(rawLimit: Int = ConsoleOutput.DEFAULT_MAX_LINES): String = buildString {
        appendLine(headline())
        if (findings.isEmpty()) {
            appendLine("No Khronos validation messages were reported.")
        } else {
            appendLine()
            findings.take(FINDING_LINE_LIMIT).forEach { appendLine(it.consoleLine()) }
            if (findings.size > FINDING_LINE_LIMIT) {
                appendLine("… ${findings.size - FINDING_LINE_LIMIT} more finding(s) omitted; see raw output")
            }
        }
        appendLine()
        appendLine("Raw output:")
        append(ConsoleOutput.truncate(rawOutput.ifBlank { "(no output)" }, rawLimit))
    }

    private fun countLabel(count: Int, singular: String): String =
        "$count $singular" + if (count == 1) "" else "s"

    companion object {
        const val TOP_VUID_LIMIT = 6
        const val FINDING_LINE_LIMIT = 200
    }
}

/**
 * Parser for Khronos Vulkan validation-layer output.
 *
 * Understood shapes (1.1 and newer):
 * ```
 * Validation Error: [ VUID-VkInstanceCreateInfo-pNext-pNext ] Object 0: handle = 0x..., type = ...; |
 * MessageID = 0x... | vkCreateInstance: message
 * The Vulkan spec states: ...
 *     Objects - 2
 *     [0] 0x..., type: VK_OBJECT_TYPE_INSTANCE
 *     file: /src/main.cpp, line: 42
 * ```
 *
 * The parser only accepts text anchored on a `Validation ...` header, so unrelated loader
 * warnings, driver messages and program output are never mistaken for findings. Continuation lines
 * are attached only while they look like one of the documented extensions; anything else ends the
 * finding and is ignored.
 */
internal object VulkanValidationParser {

    private val HEADER = Regex(
        """^\s*Validation\s+(Performance\s+Warning|Error|Warning|Information|Info|Verbose)\s*:?\s*""" +
            """(?:\[\s*(VUID-[^\s\]]+)\s*\])?\s*(.*)$""",
        RegexOption.IGNORE_CASE
    )
    private val MESSAGE_ID = Regex("""\|\s*MessageID\s*=\s*([^|\s]+)\s*\|""", RegexOption.IGNORE_CASE)
    private val MESSAGE_ID_WITHOUT_TRAILING = Regex(
        """\|?\s*MessageID\s*=\s*\S+\s*\|?""",
        RegexOption.IGNORE_CASE
    )
    private val OBJECT_HEADER = Regex(
        """Object\s+(\d+)\s*:\s*handle\s*=\s*([^,;]+),\s*type\s*=\s*([A-Za-z0-9_]+)\s*;?""",
        RegexOption.IGNORE_CASE
    )
    private val OBJECTS_HEADER = Regex("""^Objects\s*[-:]\s*(\d+)\s*$""", RegexOption.IGNORE_CASE)
    private val OBJECT_ENTRY = Regex(
        """^\[(\d+)]\s*(0x[0-9a-f]+),\s*type:\s*([A-Za-z0-9_]+).*$""",
        RegexOption.IGNORE_CASE
    )
    private const val SPEC_PREFIX = "The Vulkan spec states:"
    private val ANSI = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]""")
    private val WHITESPACE = Regex("""\s+""")
    private val LAYER_NAME = Regex("VK_LAYER_KHRONOS_validation", RegexOption.IGNORE_CASE)
    private val LAYER_FAILURE = Regex(
        """(?i)(not found|not present|not registered|missing|failed to load|could not (?:be )?(?:find|load)|""" +
            """unable to (?:find|load)|does not exist)"""
    )

    private val LOCATION_PATTERNS = listOf(
        Regex("""(?i)\bfile\s*:\s*(.+?),\s*line\s*:\s*(\d+)"""),
        Regex("""(?i)\bfile\s*:\s*(.+?)\s*\((\d+)\)"""),
        Regex("""(?i)\b(?:source|at)\s*:?\s*(.+?)\s*[:(](\d+)\)?"""),
        Regex("""((?:[A-Za-z]:)?[\\/][^\s:()\[\],;]+)\s*[:\(](\d+)\)?"""),
        Regex("""([A-Za-z0-9_.-]+[\\/][A-Za-z0-9_./\\-]+)\((\d+)\)""")
    )
    private val SOURCE_EXTENSION = Regex(
        """\.(?:c|cc|cpp|cxx|h|hh|hpp|hxx|glsl|vert|frag|comp|geom|tesc|tese|hlsl|metal|cl|cu|cuh|""" +
            """inc|inl|spvasm|kt|rs|py|go|java|js|ts|m|mm)$""",
        RegexOption.IGNORE_CASE
    )

    fun parse(output: String): ValidationReport {
        val lines = output.lineSequence().map(::stripAnsi).map { it.trimEnd('\r') }.toList()
        val findings = mutableListOf<ValidationFinding>()
        var current: FindingBuilder? = null
        lines.forEachIndexed { index, line ->
            val header = HEADER.find(line)
            if (header != null) {
                current?.let { findings += it.build() }
                current = start(header, line)
                return@forEachIndexed
            }
            val builder = current ?: return@forEachIndexed
            if (line.isBlank()) {
                if (nextIsContinuation(lines, index, builder)) return@forEachIndexed
                findings += builder.build()
                current = null
                return@forEachIndexed
            }
            if (isContinuation(line, builder)) {
                builder.consume(line)
            } else {
                findings += builder.build()
                current = null
            }
        }
        current?.let { findings += it.build() }
        return ValidationReport(findings, lines.joinToString("\n"))
    }

    /** True when loader output says the validation layer itself could not be loaded. */
    fun layerMissing(output: String): Boolean = output.lineSequence().any { line ->
        LAYER_NAME.containsMatchIn(line) && LAYER_FAILURE.containsMatchIn(line)
    }

    /** ANSI SGR sequences are removed for parsing and for the console copy of the raw output. */
    fun stripAnsi(line: String): String = ANSI.replace(line, "")

    private fun start(match: MatchResult, rawLine: String): FindingBuilder {
        val severity = when (match.groupValues[1].lowercase(Locale.ROOT)) {
            "warning", "performance warning" -> ValidationSeverity.WARNING
            "information", "info" -> ValidationSeverity.INFO
            "verbose" -> ValidationSeverity.VERBOSE
            else -> ValidationSeverity.ERROR
        }
        val rest = match.groupValues[3]
        val builder = FindingBuilder(
            severity = severity,
            vuid = vuidOf(match.groupValues[2]),
            messageId = MESSAGE_ID.find(rest)?.groupValues?.get(1),
            message = messageFrom(rest),
            rawLines = mutableListOf(rawLine)
        )
        OBJECT_HEADER.findAll(rest).forEach { objectMatch ->
            builder.objects += "Object ${objectMatch.groupValues[1]}: handle " +
                "${objectMatch.groupValues[2].trim()}, type ${objectMatch.groupValues[3].trim()}"
        }
        return builder
    }

    private fun vuidOf(raw: String): String? = raw.trim()
        .trimEnd('.', ',', ';', ':')
        .takeIf { it.startsWith("VUID-", ignoreCase = true) }
        ?.takeIf(String::isNotEmpty)

    private fun messageFrom(rest: String): String {
        val withoutObjects = OBJECT_HEADER.replace(rest, " ")
        val withoutId = MESSAGE_ID.replace(withoutObjects, "|")
            .replace(MESSAGE_ID_WITHOUT_TRAILING, "|")
        return withoutId.substringAfterLast('|')
            .trim()
            .trim(';', '|', ' ')
            .replace(WHITESPACE, " ")
    }

    private fun isContinuation(line: String, builder: FindingBuilder): Boolean {
        val trimmed = line.trim()
        if (trimmed.startsWith(SPEC_PREFIX, ignoreCase = true)) return true
        if (OBJECTS_HEADER.containsMatchIn(trimmed)) return true
        if (OBJECT_ENTRY.containsMatchIn(trimmed)) return true
        if (parseLocation(trimmed) != null) return true
        return line.firstOrNull()?.isWhitespace() == true || !builder.hasMessage()
    }

    private fun nextIsContinuation(lines: List<String>, index: Int, builder: FindingBuilder): Boolean {
        for (next in index + 1 until lines.size) {
            val candidate = lines[next]
            if (candidate.isBlank()) continue
            return isContinuation(candidate, builder)
        }
        return false
    }

    private fun parseLocation(line: String): ValidationLocation? =
        LOCATION_PATTERNS.asSequence().mapNotNull { pattern ->
            val match = pattern.find(line) ?: return@mapNotNull null
            val file = match.groupValues[1].trim().trim('"', '\'', ',', ';')
            val lineNumber = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            if (file.length < 3 || !file.contains(SOURCE_EXTENSION)) {
                null
            } else {
                ValidationLocation(file, lineNumber)
            }
        }.firstOrNull()

    /** Mutable block while its header and continuation lines are read. */
    private class FindingBuilder(
        private val severity: ValidationSeverity,
        private val vuid: String?,
        private val messageId: String?,
        message: String,
        val rawLines: MutableList<String>
    ) {
        val objects = mutableListOf<String>()
        val objectGroups = mutableListOf<Int>()
        private val locations = mutableListOf<ValidationLocation>()
        private val messageParts = mutableListOf<String>()
        private var specText: String? = null
        private var message = message

        fun hasMessage(): Boolean = message.isNotEmpty()

        fun consume(rawLine: String) {
            rawLines += rawLine
            val trimmed = rawLine.trim()
            val location = parseLocation(trimmed)
            when {
                trimmed.startsWith(SPEC_PREFIX, ignoreCase = true) ->
                    specText = trimmed.substringAfter(':').trim()
                OBJECTS_HEADER.find(trimmed) != null ->
                    objectGroups += OBJECTS_HEADER.find(trimmed)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                OBJECT_ENTRY.containsMatchIn(trimmed) -> objects += trimmed
                location != null -> locations += location
                message.isEmpty() -> message = trimmed.replace(WHITESPACE, " ")
                else -> messageParts += trimmed.replace(WHITESPACE, " ")
            }
        }

        fun build(): ValidationFinding {
            val fullMessage = (listOf(message) + messageParts)
                .filter(String::isNotBlank)
                .joinToString(" ")
            return ValidationFinding(
                severity = severity,
                vuid = vuid,
                message = fullMessage.ifBlank { "(no message)" },
                messageId = messageId,
                locations = locations.toList(),
                objects = objects.toList(),
                objectGroups = objectGroups.toList(),
                specText = specText,
                rawLines = rawLines.toList()
            )
        }
    }
}
