/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.nvcc

import com.gpudev.toolchain.exec.ToolResult
import java.io.File
import java.util.Locale

/** Candidate checks and roots for one probe command, shared by the combined lookup. */
internal data class ProbeParts(val roots: String, val checks: String)

/**
 * Well-known CUDA Toolkit install locations used as the last resolution fallback.
 *
 * CUDA is commonly installed below `/opt/cuda` or `/usr/local/cuda*` but is not necessarily on the
 * PATH of a non-interactive ssh session. The same candidate order is used locally (a filesystem
 * check) and remotely (one shell probe), so diagnostics agree with what execution would use.
 *
 * Every root is tried with three shapes: `<root>/bin/<tool>`, `<root>/<tool>` and
 * `<root>/<tool>/<tool>`. The last one covers tools shipped in their own subdirectory, such as
 * Arch's `/opt/cuda/compute-sanitizer/compute-sanitizer`.
 *
 * Pure: nothing here reads tool state; [resolveLocally] is the only filesystem-touching helper.
 */
internal object CudaKnownLocations {

    const val PROBE_TIMEOUT_MS = 15_000
    const val WINDOWS_CUDA_ROOT = "C:\\Program Files\\NVIDIA GPU Computing Toolkit\\CUDA"

    private const val POSIX_OPT = "/opt"
    private const val POSIX_LOCAL = "/usr/local"
    private val POSIX_FIXED_ROOTS = listOf("/opt/cuda", "/usr/local/cuda")
    private val POSIX_LAST_ROOTS = listOf("/usr/lib/cuda", "/usr/lib/wsl/lib")

    private val POSIX_VERSIONED = Regex("""^cuda-(\d+(?:\.\d+)*)$""")
    private val WINDOWS_VERSIONED = Regex("""^v(\d+(?:\.\d+)*)$""")

    /**
     * CUDA roots in documented order: `/opt/cuda`, `/usr/local/cuda`, every versioned
     * `/opt/cuda-*` and `/usr/local/cuda-*` (highest first within each base), then the two
     * distribution paths. Windows has only the versioned toolkit roots.
     */
    fun roots(windows: Boolean, versioned: List<String>): List<String> =
        if (windows) {
            versioned.map { "$WINDOWS_CUDA_ROOT\\$it" }
        } else {
            buildList {
                addAll(POSIX_FIXED_ROOTS)
                versioned.forEach { add(it) }
                addAll(POSIX_LAST_ROOTS)
            }
        }

    /**
     * Exact candidate executable paths: every root in order, every executable name in order, and
     * the three supported layouts per root.
     */
    fun candidates(windows: Boolean, roots: List<String>, names: List<String>): List<String> =
        buildList {
            for (root in roots) {
                for (name in names) {
                    val directory = name.removeSuffixIgnoreCase(".exe")
                    for (file in executableNames(windows, listOf(name))) {
                        add(subPath(root, windows, "bin", file))
                        add(subPath(root, windows, file))
                        add(subPath(root, windows, directory, file))
                    }
                }
            }
        }

    private fun String.removeSuffixIgnoreCase(suffix: String): String =
        if (endsWith(suffix, ignoreCase = true)) substring(0, length - suffix.length) else this

    /** Versioned directory names sorted by numeric version, highest first. */
    fun sortVersionedDescending(names: Iterable<String>, windows: Boolean = false): List<String> {
        val pattern = if (windows) WINDOWS_VERSIONED else POSIX_VERSIONED
        return names.mapNotNull { name ->
            pattern.matchEntire(name)?.let { match ->
                name to match.groupValues[1].split('.').map(String::toInt)
            }
        }
            .sortedWith { left, right ->
                compareVersions(right.second, left.second)
                    .takeIf { it != 0 }
                    ?: right.first.compareTo(left.first)
            }
            .map { it.first }
    }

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
        val versioned = "\$(ls -d $POSIX_OPT/cuda-* 2>/dev/null | sort -Vr) " +
            "\$(ls -d $POSIX_LOCAL/cuda-* 2>/dev/null | sort -Vr)"
        val roots = "${POSIX_FIXED_ROOTS.joinToString(" ")} $versioned " +
            POSIX_LAST_ROOTS.joinToString(" ")
        return ProbeParts(roots, checks)
    }

    /** Runs the single remote probe and parses the first line; `null` means not found. */
    fun probeRemotely(names: List<String>, execute: (List<String>) -> ToolResult?): String? {
        if (names.isEmpty()) return null
        val parts = probeParts(names)
        val command = listOf("sh", "-c", "for d in ${parts.roots}; do ${parts.checks}; done")
        val result = execute(command) ?: return null
        if (!result.success) return null
        return result.stdout.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    }

    /** Local filesystem search over the same candidate order; `null` means not found. */
    fun resolveLocally(names: List<String>): String? {
        val windows = isWindows()
        return resolveInRoots(windows, roots(windows, discoverVersionedRoots(windows)), names)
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
            val names = File(WINDOWS_CUDA_ROOT).listFiles()?.map { it.name }.orEmpty()
            return sortVersionedDescending(names, windows).map { "$WINDOWS_CUDA_ROOT\\$it" }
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
