/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import java.nio.file.Path

/** One process to execute directly (no shell): the argv, where to run it, and a hard timeout. */
data class CommandRequest(
    val argv: List<String>,
    val workdir: Path,
    val timeoutMs: Long
)

/**
 * Captured outcome of a [CommandRequest]. A non-zero [exitCode] is data, not an exception: callers
 * decide whether it is a failure.
 */
data class CommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
)

/**
 * Executes a [CommandRequest]. Implementations must honour [CommandRequest.timeoutMs] and must never
 * run a plugin argv through a shell, so placeholders cannot inject commands.
 */
interface CommandRunner {
    fun run(request: CommandRequest): CommandResult
}
