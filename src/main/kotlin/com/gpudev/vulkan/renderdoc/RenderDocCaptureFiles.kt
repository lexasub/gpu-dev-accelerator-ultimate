/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.renderdoc

import java.io.File

/** Modification time of one candidate capture file; keeps detection independent of the filesystem. */
internal data class CaptureFileStamp(val path: String, val modifiedMs: Long)

/**
 * Finds the `.rdc` files one `renderdoccmd capture` run produced.
 *
 * RenderDoc appends `_frame<N>` to the template (and `_2` and up when the same frame is captured
 * twice), so matching is by prefix, not by an exact filename. The `sinceMs` guard prevents a
 * previous run's capture in the same directory from being reported as new.
 */
internal object RenderDocCaptureFiles {

    fun matches(template: String, path: String): Boolean {
        val normalized = RenderDocCommandBuilder.normalizeTemplate(template)
        if (normalized.isEmpty()) return false
        val expectedDirectory = directoryOf(normalized)
        val actualDirectory = directoryOf(path)
        if (expectedDirectory.isNotEmpty() && actualDirectory.isNotEmpty() && expectedDirectory != actualDirectory) {
            return false
        }
        val stem = fileNameOf(normalized)
        val name = fileNameOf(path)
        if (!name.endsWith(".rdc", ignoreCase = true)) return false
        return name.equals("${stem}_capture.rdc", ignoreCase = true) ||
            (name.startsWith("${stem}_frame", ignoreCase = true) && name.endsWith(".rdc", ignoreCase = true))
    }

    /** New captures in the template's directory, oldest first. */
    fun produced(template: String, files: List<CaptureFileStamp>, sinceMs: Long): List<CaptureFileStamp> =
        files.filter { it.modifiedMs >= sinceMs && matches(template, it.path) }
            .sortedBy(CaptureFileStamp::modifiedMs)

    /** Fallback for a blank template: any new `.rdc` in one of RenderDoc's default directories. */
    fun producedInDirectories(
        directories: List<String>,
        files: List<CaptureFileStamp>,
        sinceMs: Long
    ): List<CaptureFileStamp> {
        val wanted = directories.map { normalizeDirectory(it) }.filter(String::isNotEmpty).toSet()
        return files.filter { file ->
            file.modifiedMs >= sinceMs &&
                file.path.endsWith(".rdc", ignoreCase = true) &&
                normalizeDirectory(directoryOf(file.path)) in wanted
        }.sortedBy(CaptureFileStamp::modifiedMs)
    }

    private fun directoryOf(path: String): String {
        val trimmed = path.trim()
        val separator = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
        return if (separator >= 0) trimmed.substring(0, separator) else ""
    }

    private fun fileNameOf(path: String): String =
        path.trim().substringAfterLast('/').substringAfterLast('\\')

    private fun normalizeDirectory(path: String): String =
        path.trim().trimEnd('/', '\\')
}

/** Human-readable failures for the RenderDoc workflow. */
internal object RenderDocMessages {

    fun missingTool(profileName: String): String =
        "renderdoccmd was not found for profile '$profileName'. Install RenderDoc (Arch: " +
            "sudo pacman -S renderdoc; Debian/Ubuntu: sudo apt install renderdoc) or set " +
            "'renderdoccmd path' in Settings | Tools | GPU Dev Accelerator."

    fun unsupportedRemote(): String =
        "RenderDoc capture is not available with CLion's remote SSH toolchain: renderdoccmd runs " +
            "on the remote host and the .rdc cannot be opened from the IDE. Use a local profile or " +
            "the plugin SSH shared-filesystem profile."

    fun missingGui(): String =
        "The RenderDoc GUI ('renderdoc') was not found on PATH. Install the renderdoc package to " +
            "open the capture; the .rdc file is still on disk."

    fun noCaptureFound(template: String): String =
        "renderdoccmd finished but no new .rdc file was found for template '$template'. Check the " +
            "RenderDoc output for a failed injection, and make sure the program actually rendered a frame."
}
