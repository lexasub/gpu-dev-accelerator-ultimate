/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.renderdoc

import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Options accepted by `renderdoccmd capture` (verified against RenderDoc 1.46). */
internal data class RenderDocCaptureOptions(
    val workingDirectory: String? = null,
    val captureFile: String? = null,
    val waitForExit: Boolean = true,
    val apiValidation: Boolean = false
)

/**
 * Builds `renderdoccmd capture` command lines.
 *
 * Verified 1.46 syntax:
 * ```
 * renderdoccmd capture [-w] [-c <template>] [-d <dir>] [--opt-*] <executable> [args...]
 * ```
 * `-c` is a filename *template*: RenderDoc appends `_frame<N>.rdc` (or `_capture.rdc`), so the
 * produced file is resolved by prefix rather than assumed to be exactly the template.
 */
internal object RenderDocCommandBuilder {

    const val CAPTURE_COMMAND = "capture"
    const val OUTPUT_DIRECTORY = "build/renderdoc"

    fun capture(
        tool: String,
        executable: String,
        arguments: List<String>,
        options: RenderDocCaptureOptions
    ): List<String> = buildList {
        add(tool)
        add(CAPTURE_COMMAND)
        if (options.waitForExit) add("-w")
        options.captureFile?.trim()?.takeIf(String::isNotEmpty)?.let {
            add("-c")
            add(normalizeTemplate(it))
        }
        options.workingDirectory?.trim()?.takeIf(String::isNotEmpty)?.let {
            add("-d")
            add(it)
        }
        if (options.apiValidation) add("--opt-api-validation")
        add(executable)
        addAll(arguments)
    }

    /** The GUI opens a capture with `renderdoc <file.rdc>`; the command is local-only. */
    fun openCapture(gui: String, capturePath: String): List<String> = listOf(gui, capturePath)

    /** RenderDoc itself strips a trailing `.rdc`; doing it here keeps detection consistent. */
    fun normalizeTemplate(template: String): String {
        val trimmed = template.trim()
        return if (trimmed.endsWith(".rdc", ignoreCase = true)) {
            trimmed.substring(0, trimmed.length - 4)
        } else {
            trimmed
        }
    }

    /**
     * Default capture template inside the project's build tree, for example
     * `<project>/build/renderdoc/vkcube-20261212-231500`. Keeping it in the project makes the
     * produced file visible through a plugin SSH shared filesystem and avoids writing outside the
     * tree the user is working in.
     */
    fun defaultTemplate(baseDirectory: String?, executable: String, timestamp: String): String {
        val base = baseDirectory?.trim()?.takeIf(String::isNotEmpty) ?: "."
        val name = File(executable).name.substringBeforeLast('.', File(executable).name)
        val safe = name.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifBlank { "capture" }
        return File(File(base, OUTPUT_DIRECTORY), "$safe-$timestamp").path
    }

    /** RenderDoc's default capture directories, used only when the user clears the template. */
    fun defaultCaptureDirectories(home: String, xdgDataHome: String?, windows: Boolean): List<String> =
        if (windows) {
            listOf("$home\\Documents\\RenderDoc", "$home\\renderdoc")
        } else {
            val data = xdgDataHome?.trim()?.takeIf(String::isNotEmpty) ?: "$home/.local/share"
            listOf("$data/renderdoc/captures", "$home/renderdoc")
        }

    /** Timestamp suffix for the default template; injectable for deterministic tests. */
    fun timestamp(now: LocalDateTime = LocalDateTime.now()): String =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT).format(now)
}
