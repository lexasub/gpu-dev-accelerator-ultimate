/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.vulkan

import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.toolchain.nvcc.ProbeParts
import java.io.File
import java.util.Locale

/**
 * Well-known Vulkan SDK and system install locations used as the last resolution fallback.
 *
 * `glslc`, `glslangValidator`, the SPIRV-Tools binaries and `vulkaninfo` are commonly installed
 * below `$VULKAN_SDK`, `/opt/vulkan-sdk/<version>` or a distribution package directory, and are not
 * necessarily on the PATH of a non-interactive ssh session. The same candidate order is used
 * locally (a filesystem check) and remotely (one shell probe), so diagnostics agree with what
 * execution would use.
 *
 * Every root is tried with three shapes: `<root>/bin/<tool>`, `<root>/<tool>` and
 * `<root>/<tool>/<tool>`. Windows additionally appends `.exe` and uses the SDK's `\Bin` directory.
 *
 * Pure: nothing here reads tool state; [resolveLocally] is the only filesystem-touching helper and
 * it reads the process environment for `$VULKAN_SDK` only.
 */
internal object VulkanKnownLocations {

    const val PROBE_TIMEOUT_MS = 15_000

    const val WINDOWS_VULKAN_ROOT = "C:\\VulkanSDK"
    const val VULKAN_SDK_ENV = "VULKAN_SDK"

    private const val POSIX_OPT = "/opt"
    private const val POSIX_LOCAL = "/usr/local"
    private val POSIX_FIXED_ROOTS = listOf("/opt/vulkan-sdk", "/usr/local/vulkan-sdk", "/usr")
    private val POSIX_LAST_ROOTS = listOf("/usr/local", "/usr/lib/vulkan-tools", "/usr/share/vulkan")

    /** Vulkan SDK releases are plain dotted versions (`1.4.321.0`), unlike CUDA's `cuda-12.4`. */
    private val POSIX_VERSIONED = Regex("""^\d+(?:\.\d+)*$""")

    /**
     * Vulkan roots in documented order: `$VULKAN_SDK`, `/opt/vulkan-sdk`, `/usr/local/vulkan-sdk`,
     * every versioned directory below those two bases (highest first), then the distribution
     * locations. Windows has `%VULKAN_SDK%` and the versioned `C:\VulkanSDK\*` roots.
     */
    fun roots(windows: Boolean, versioned: List<String>, sdkRoot: String = ""): List<String> {
        val explicit = sdkRoot.trim()
        return if (windows) {
            buildList {
                if (explicit.isNotEmpty()) add(explicit)
                versioned.forEach { add("$WINDOWS_VULKAN_ROOT\\$it") }
            }
        } else {
            buildList {
                if (explicit.isNotEmpty()) add(explicit)
                addAll(POSIX_FIXED_ROOTS)
                versioned.forEach { add(it) }
                addAll(POSIX_LAST_ROOTS)
            }
        }
    }

    /**
     * Exact candidate executable paths: every root in order, every executable name in order, and
     * the three supported layouts per root. Windows tries `\Bin` first.
     */
    fun candidates(windows: Boolean, roots: List<String>, names: List<String>): List<String> =
        buildList {
            for (root in roots) {
                for (name in names) {
                    val directory = name.removeSuffixIgnoreCase(".exe")
                    for (file in executableNames(windows, listOf(name))) {
                        val bin = if (windows) "Bin" else "bin"
                        add(subPath(root, windows, bin, file))
                        add(subPath(root, windows, file))
                        add(subPath(root, windows, directory, file))
                    }
                }
            }
        }

    private fun String.removeSuffixIgnoreCase(suffix: String): String =
        if (endsWith(suffix, ignoreCase = true)) substring(0, length - suffix.length) else this

    /** Versioned SDK directory names sorted by numeric version, highest first. */
    fun sortVersionedDescending(names: Iterable<String>): List<String> =
        names.mapNotNull { name ->
            POSIX_VERSIONED.matchEntire(name)?.let { match ->
                name to match.value.split('.').map(String::toInt)
            }
        }
            .sortedWith { left, right ->
                compareVersions(right.second, left.second)
                    .takeIf { it != 0 }
                    ?: right.first.compareTo(left.first)
            }
            .map { it.first }

    private fun compareVersions(left: List<Int>, right: List<Int>): Int {
        for (index in 0 until maxOf(left.size, right.size)) {
            val difference = left.getOrElse(index) { 0 }.compareTo(right.getOrElse(index) { 0 })
            if (difference != 0) return difference
        }
        return 0
    }

    /**
     * The candidate checks and root expression shared with the combined CUDA+Vulkan probe, built
     * together so callers need only one lookup.
     */
    fun probeParts(names: List<String>): ProbeParts {
        val checks = executableNames(windows = false, names = names).joinToString(" ") { name ->
            "[ -f \"\$d/bin/$name\" ] && [ -x \"\$d/bin/$name\" ] && { echo \"\$d/bin/$name\"; exit 0; }; " +
                "[ -f \"\$d/$name\" ] && [ -x \"\$d/$name\" ] && { echo \"\$d/$name\"; exit 0; }; " +
                "[ -f \"\$d/$name/$name\" ] && [ -x \"\$d/$name/$name\" ] && { echo \"\$d/$name/$name\"; exit 0; }"
        }
        val versioned = "\$(ls -d $POSIX_OPT/vulkan-sdk/* 2>/dev/null | sort -Vr) " +
            "\$(ls -d $POSIX_LOCAL/vulkan-sdk/* 2>/dev/null | sort -Vr)"
        val roots = "\"\${$VULKAN_SDK_ENV:-}\" ${POSIX_FIXED_ROOTS.joinToString(" ")} $versioned " +
            POSIX_LAST_ROOTS.joinToString(" ")
        return ProbeParts(roots, checks)
    }

    /** First non-blank line of the probe output is the path; blank output means "not found". */
    fun parseRemoteProbeOutput(stdout: String): String? =
        stdout.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }

    /** Runs the single remote probe and parses the first line; `null` means not found. */
    fun probeRemotely(names: List<String>, execute: (List<String>) -> ToolResult?): String? {
        if (names.isEmpty()) return null
        val parts = probeParts(names)
        val command = listOf("sh", "-c", "for d in ${parts.roots}; do ${parts.checks}; done")
        val result = execute(command) ?: return null
        if (!result.success) return null
        return parseRemoteProbeOutput(result.stdout)
    }

    /** Local filesystem search over the same candidate order; `null` means not found. */
    fun resolveLocally(names: List<String>): String? {
        val windows = isWindows()
        val sdk = System.getenv(VULKAN_SDK_ENV).orEmpty()
        return resolveInRoots(windows, roots(windows, discoverVersionedRoots(windows), sdk), names)
    }

    /** Testable filesystem search over an explicit root list, in the same candidate order. */
    fun resolveInRoots(windows: Boolean, roots: List<String>, names: List<String>): String? {
        for (candidate in candidates(windows, roots, names)) {
            val file = File(candidate)
            if (file.isFile && file.canExecute()) return file.absolutePath
        }
        return null
    }

    /** Full versioned root paths, highest version first within each base directory. */
    fun discoverVersionedRoots(windows: Boolean): List<String> {
        if (windows) {
            val names = File(WINDOWS_VULKAN_ROOT).listFiles()?.map { it.name }.orEmpty()
            return sortVersionedDescending(names).map { "$WINDOWS_VULKAN_ROOT\\$it" }
        }
        val opt = sortVersionedDescending(File(POSIX_OPT).listFiles()?.map { it.name }.orEmpty())
        val local = sortVersionedDescending(File(POSIX_LOCAL).listFiles()?.map { it.name }.orEmpty())
        return opt.map { "$POSIX_OPT/$it" } + local.map { "$POSIX_LOCAL/$it" }
    }

    private fun executableNames(windows: Boolean, names: List<String>): List<String> =
        if (windows) {
            names.flatMap { name ->
                if (name.lowercase(Locale.ROOT).endsWith(".exe")) listOf(name) else listOf("$name.exe", name)
            }
        } else {
            names
        }

    private fun subPath(root: String, windows: Boolean, vararg parts: String): String {
        val separator = if (windows) "\\" else "/"
        return root.trimEnd('\\', '/') + separator + parts.joinToString(separator)
    }

    private fun isWindows(): Boolean =
        System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
}
