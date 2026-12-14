/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Validates the transport log file a plugin command receives through `{log}`.
 *
 * Only a readable regular file is accepted: a directory (such as the project root) is rejected
 * before any command runs, which is the common mix-up. The log is never read or copied here.
 */
object TransportLogInput {
    sealed interface Result {
        data class Ok(val path: Path) : Result
        data class Failed(val message: String) : Result
    }

    /** Checks a persisted or typed path string. Blank input is reported as a missing selection. */
    fun check(raw: String?): Result {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return Result.Failed("no log file selected")
        val path = try {
            Path.of(text)
        } catch (failure: InvalidPathException) {
            return Result.Failed("log path is not usable: ${failure.reason}")
        }
        return check(path)
    }

    /** Checks [path], resolving symlinks and verifying it is a readable regular file. */
    fun check(path: Path?): Result {
        if (path == null) return Result.Failed("no log file selected")
        val absolute = path.toAbsolutePath().normalize()
        if (!Files.isRegularFile(absolute)) {
            return Result.Failed("log file does not exist or is not a regular file: $absolute")
        }
        val real = try {
            absolute.toRealPath()
        } catch (failure: Exception) {
            return Result.Failed("log file cannot be resolved: ${failure.message ?: failure::class.java.name}")
        }
        if (!Files.isReadable(real)) {
            return Result.Failed("log file is not readable: $real")
        }
        return Result.Ok(real)
    }
}
