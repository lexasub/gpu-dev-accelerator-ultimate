/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.kernels

import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Resolves a kernel name to its declared source path via [KernelCatalog].
 *
 * Literal (non-glob) sources are resolved against the project root and checked for existence.
 * Sources containing glob characters are never guessed: their absolute path stays `null` and
 * [KernelSourceResult.Ok.exists] stays `false`.
 */
object KernelSourceResolver {

    private const val GLOB_CHARS = "*?["

    fun resolve(catalog: KernelCatalog, kernelName: String, projectRoot: Path): KernelSourceResult {
        val match = catalog.match(kernelName) ?: return KernelSourceResult.Unresolved(kernelName)
        if (match.source.any { it in GLOB_CHARS }) {
            return KernelSourceResult.Ok(match.source, null, false, match.patternIndex)
        }
        val absolute = resolveLiteral(match.source, projectRoot)
        val exists = absolute != null && Files.exists(absolute)
        return KernelSourceResult.Ok(match.source, absolute, exists, match.patternIndex)
    }

    private fun resolveLiteral(source: String, projectRoot: Path): Path? = try {
        val path = Path.of(source)
        if (path.isAbsolute) path else projectRoot.resolve(path)
    } catch (_: InvalidPathException) {
        null
    }
}

/** Outcome of [KernelSourceResolver.resolve]. */
sealed interface KernelSourceResult {
    /**
     * A catalog pattern matched. [absoluteSource] is `null` for glob sources or invalid paths;
     * [exists] is only `true` when [absoluteSource] was resolved and exists on disk.
     */
    data class Ok(
        val source: String,
        val absoluteSource: Path?,
        val exists: Boolean,
        val patternIndex: Int
    ) : KernelSourceResult

    /** No pattern in the catalog matched [kernelName]. */
    data class Unresolved(val kernelName: String) : KernelSourceResult
}

/**
 * Translates a kernel source/artifact glob into a full-string [Regex].
 *
 * Semantics: `/` is the only path separator; `*` matches any run of non-`/` characters; `**`
 * crosses `/`; a double star followed by a slash also matches zero directories; `?` matches one
 * non-`/` character; a bracketed character class is supported, including its negated form. All
 * other regex metacharacters are matched literally.
 */
fun globToRegex(glob: String): Regex {
    val out = StringBuilder("^")
    var index = 0
    while (index < glob.length) {
        val char = glob[index]
        when (char) {
            '*' -> {
                val doubleStar = index + 1 < glob.length && glob[index + 1] == '*'
                if (doubleStar && index + 2 < glob.length && glob[index + 2] == '/') {
                    out.append("(?:.*/)?")
                    index += 2
                } else if (doubleStar) {
                    out.append(".*")
                    index++
                } else {
                    out.append("[^/]*")
                }
            }
            '?' -> out.append("[^/]")
            '[' -> {
                val close = glob.indexOf(']', index + 1)
                if (close < 0) {
                    out.append("\\[")
                } else {
                    out.append("(?=[^/])")
                    appendCharClass(out, glob.substring(index + 1, close))
                    index = close
                }
            }
            else -> out.append(escapeLiteral(char))
        }
        index++
    }
    out.append('$')
    return Regex(out.toString())
}

/** Matches [path] against [glob] using [globToRegex] semantics. */
fun matchesGlob(path: String, glob: String): Boolean = globToRegex(glob).matches(path)

private fun appendCharClass(out: StringBuilder, spec: String) {
    out.append('[')
    var start = 0
    if (spec.isNotEmpty() && (spec[0] == '!' || spec[0] == '^')) {
        out.append('^')
        start = 1
    }
    for (index in start until spec.length) {
        val char = spec[index]
        if (char == '\\' || char == ']' || char == '[') out.append('\\')
        out.append(char)
    }
    out.append(']')
}

private fun escapeLiteral(char: Char): String =
    if (char in "\\.^$|+(){}]") "\\$char" else char.toString()
