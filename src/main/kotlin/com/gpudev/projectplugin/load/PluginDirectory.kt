/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import com.gpudev.projectplugin.manifest.PluginManifest
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Read-only view of one plugin directory, and the only sanctioned way to build paths inside it.
 *
 * Everything a plugin references must stay inside [root]. This class is that security boundary: it
 * rejects `..` escapes lexically and symlinks whose real target lives outside the root, so a plugin
 * can never point the runner at a file of its host.
 */
class PluginDirectory(val root: Path) {
    private val lexicalRoot: Path = root.toAbsolutePath().normalize()
    private val realRoot: Path? = runCatching { lexicalRoot.toRealPath() }.getOrNull()

    /**
     * Resolves [relative] inside [root], or returns `null` when the result is unusable: blank or
     * absolute input, a path that escapes the root with `..`, a symlink whose real target is outside
     * the root, a missing root, or a target that does not exist.
     *
     * The returned path is canonical, so it is safe to compare against other real paths.
     */
    fun resolve(relative: String): Path? {
        val candidate = candidateFor(relative) ?: return null
        val real = runCatching { candidate.toRealPath() }.getOrNull() ?: return null
        val boundary = realRoot ?: return null
        return real.takeIf { it.startsWith(boundary) }
    }

    /** Lexically checked candidate: relative, non-blank, and not escaping the root with `..`. */
    private fun candidateFor(relative: String): Path? {
        val raw = relative.trim()
        if (raw.isEmpty()) return null
        val requested = runCatching { Paths.get(raw) }.getOrNull() ?: return null
        if (requested.isAbsolute) return null
        val candidate = lexicalRoot.resolve(requested).normalize()
        return candidate.takeIf { it.startsWith(lexicalRoot) }
    }

    /**
     * Location of `plugin.json` when it exists inside the plugin root and passes the same boundary
     * checks as [resolve]. Missing or escaping manifests return `null`.
     */
    fun manifestPath(): Path? = resolve(PluginManifest.FILE_NAME)

    /**
     * Text of a file that [resolve] accepts, or `null` on any resolution, decoding, size or I/O
     * problem. Callers get a validation issue instead of an exception.
     */
    fun readText(relative: String, maxBytes: Long = MAX_READ_BYTES): String? {
        val path = resolve(relative) ?: return null
        return readBounded(path, maxBytes)
    }

    /** Reads [path] only when it is a regular file within [maxBytes], bounded at the stream level. */
    private fun readBounded(path: Path, maxBytes: Long = MAX_READ_BYTES): String? = runCatching {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            null
        } else {
            Files.newInputStream(path).use { input ->
                val limit = minOf(maxBytes + 1, Int.MAX_VALUE.toLong()).toInt()
                val bytes = input.readNBytes(limit)
                if (bytes.size.toLong() > maxBytes) null else String(bytes, StandardCharsets.UTF_8)
            }
        }
    }.getOrNull()

    companion object {
        const val MAX_READ_BYTES: Long = 2L * 1024L * 1024L
    }
}
