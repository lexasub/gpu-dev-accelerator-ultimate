/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.remote

import java.util.Locale

/**
 * Translates paths between the IDE machine and the machine that runs GPU tools.
 *
 * Remote paths are always POSIX. Local paths may be Windows paths; they are normalized to forward
 * slashes before matching. [toLocal] returns null when a path cannot be mapped back.
 */
interface PathMapper {
    fun toRemote(localPath: String): String?
    fun toLocal(remotePath: String): String?

    /** True when both sides see the same files, so no upload/download is required. */
    fun isSharedFs(): Boolean

    /**
     * Local root of the mapped tree, or `null` when the mapper is not anchored to one (identity).
     * Temporary artifacts for a shared filesystem are created below this root, so the same path
     * exists on both sides.
     */
    fun localRoot(): String? = null

    /** Remote counterpart of [localRoot], or `null` when it cannot be named. */
    fun remoteRoot(): String? = null
}

/** Same absolute path on both sides, e.g. a project on a mount visible at the same path. */
class IdentityPathMapper : PathMapper {
    override fun toRemote(localPath: String): String? = normalizePath(localPath).ifEmpty { null }
    override fun toLocal(remotePath: String): String? = normalizePath(remotePath).ifEmpty { null }
    override fun isSharedFs(): Boolean = true
}

/**
 * Maps [localRoot] to [remoteRoot] and everything below it.
 *
 * [caseSensitive] applies to the local side only (Windows drive letters and directory names);
 * remote POSIX matching is always case-sensitive.
 */
class PrefixPathMapper(
    localRoot: String,
    remoteRoot: String,
    private val caseSensitive: Boolean = true,
    private val sharedFilesystem: Boolean = true
) : PathMapper {

    private val localRoot: String = normalizePath(localRoot)
    private val remoteRoot: String = normalizePath(remoteRoot)

    init {
        require(localRoot.isNotEmpty() && remoteRoot.isNotEmpty()) {
            "Prefix mapping needs both a local root and a remote root"
        }
    }

    override fun toRemote(localPath: String): String? =
        join(remoteRoot, remainder(localPath, localRoot, caseSensitive))

    override fun toLocal(remotePath: String): String? =
        join(localRoot, remainder(remotePath, remoteRoot, caseSensitive = true))

    override fun isSharedFs(): Boolean = sharedFilesystem

    override fun localRoot(): String? = localRoot

    override fun remoteRoot(): String? = remoteRoot

    private fun remainder(path: String, root: String, caseSensitive: Boolean): String? {
        val normalized = normalizePath(path)
        if (normalized.isEmpty()) return null
        val matcher = if (root.trimEnd('/').isEmpty()) "/" else root.trimEnd('/')
        val comparablePath = comparable(normalized, caseSensitive)
        val comparableRoot = comparable(matcher, caseSensitive)
        if (comparableRoot == "/") {
            return if (comparablePath.startsWith("/")) normalized.removePrefix("/") else null
        }
        return when {
            comparablePath == comparableRoot -> ""
            comparablePath.startsWith("$comparableRoot/") -> normalized.substring(matcher.length + 1)
            else -> null
        }
    }

    private fun join(root: String, remainder: String?): String? {
        if (remainder == null) return null
        val base = root.trimEnd('/')
        if (remainder.isEmpty()) return base.ifEmpty { "/" }
        return if (base.isEmpty()) "/$remainder" else "$base/$remainder"
    }

    private fun comparable(path: String, caseSensitive: Boolean): String =
        if (caseSensitive) path else path.lowercase(Locale.ROOT)
}

/**
 * Normalizes a path for mapping: forward slashes, no duplicate separators, no trailing slash,
 * resolved `.`/`..` segments. Windows drive letters are preserved (`C:\a\b` -> `C:/a/b`).
 */
internal fun normalizePath(path: String): String {
    val trimmed = path.trim().replace('\\', '/')
    if (trimmed.isEmpty()) return ""
    val drive = driveOf(trimmed)
    val rest = trimmed.removePrefix(drive)
    val absolute = rest.startsWith("/")
    return assemble(drive, absolute, resolveSegments(rest, absolute))
}

private fun driveOf(path: String): String =
    if (path.length >= 2 && path[1] == ':' && path[0].isLetter()) path.substring(0, 2) else ""

private fun resolveSegments(rest: String, absolute: Boolean): String {
    val segments = ArrayDeque<String>()
    for (segment in rest.split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> {
                if (segments.isNotEmpty() && segments.last() != "..") {
                    segments.removeLast()
                } else if (!absolute) {
                    segments.addLast(segment)
                }
            }
            else -> segments.addLast(segment)
        }
    }
    return segments.joinToString("/")
}

private fun assemble(drive: String, absolute: Boolean, joined: String): String = when {
    drive.isNotEmpty() -> if (joined.isEmpty()) "$drive/" else "$drive/$joined"
    absolute -> "/$joined"
    else -> joined
}
