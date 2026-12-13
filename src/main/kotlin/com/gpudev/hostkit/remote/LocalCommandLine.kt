/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.remote

import java.io.File

/**
 * Renders the exact line a local process runs, for the platform shell it runs in.
 *
 * Redaction happens before quoting, so a masked value cannot leak through quoting either. [shell]
 * defaults to the host shell; tests pass a fixed shell to keep Windows and POSIX expectations
 * deterministic.
 */
internal object LocalCommandLine {

    fun describe(
        command: List<String>,
        workDir: File?,
        environment: List<String> = emptyList(),
        shell: CommandShell = HostShell.current
    ): ExecutedCommandLine {
        val redacted = CommandRedaction.redactAll(command)
        val directory = workDir?.absolutePath?.let(CommandRedaction::redactArgument)
        return ExecutedCommandLine(
            text = ShellCommandLine.line(redacted, directory, shell, environment),
            origin = CommandOrigin.LOCAL,
            workDir = directory
        )
    }
}
