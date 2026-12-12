/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.run

/**
 * Bounded console rendering for external tool output.
 *
 * Long validation runs and RenderDoc logs can print thousands of lines, while the GPU console is
 * meant to be readable. The head and the tail are both kept because the interesting parts are at
 * the extremes: startup diagnostics at the top and the validation/capture summary at the bottom.
 */
internal object ConsoleOutput {

    const val DEFAULT_MAX_LINES = 400

    fun truncate(text: String, maxLines: Int = DEFAULT_MAX_LINES): String {
        if (maxLines <= 0 || text.isEmpty()) return text
        val lines = text.lineSequence().toList()
        if (lines.size <= maxLines) return text
        val head = maxLines / 2
        val tail = maxLines - head
        val omitted = lines.size - head - tail
        return buildString {
            lines.subList(0, head).forEach { appendLine(it) }
            appendLine("… $omitted line(s) omitted …")
            lines.subList(lines.size - tail, lines.size).forEachIndexed { index, line ->
                if (index != tail - 1) appendLine(line) else append(line)
            }
        }
    }

    /** The first non-blank line, for notifications where a full report does not fit. */
    fun firstLine(text: String): String =
        text.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty()
}
