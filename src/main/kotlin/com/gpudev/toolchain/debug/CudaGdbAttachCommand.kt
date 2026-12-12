/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

/**
 * Builds the cuda-gdb command line that attaches to an already running process.
 *
 * A launch session passes the inferior after `--args`; an attach session has no executable at all
 * and names the process with `-p <pid>`. Debugger flags stay in front, mirroring the documented
 * shape `cuda-gdb [-q] [extra] -p <pid>`.
 */
internal object CudaGdbAttachCommand {

    /**
     * Upper bound for a PID. Linux caps `kernel.pid_max` at 4_194_304 (2^22), so a larger number
     * cannot belong to a live process on any supported host and is treated as a typo.
     */
    const val MAX_PID: Long = 4_194_304L

    fun build(gdb: String, extraArguments: String, pid: Long, quiet: Boolean = false): List<String> {
        require(gdb.isNotBlank()) { "cuda-gdb executable is empty" }
        require(pid in 1..MAX_PID) { "PID must be a whole number in 1..$MAX_PID" }
        return buildList {
            add(gdb)
            if (quiet) add("-q")
            addAll(CudaGdbCommandBuilder.parse(extraArguments))
            add("-p")
            add(pid.toString())
        }
    }

    /** Parses dialog input; `null` means the value is not a usable PID. */
    fun parsePid(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty() || !text.all { it in '0'..'9' }) return null
        val pid = text.toLongOrNull() ?: return null
        return pid.takeIf { it in 1..MAX_PID }
    }

    /** Inline validation message for the PID field, or `null` when [raw] is valid. */
    fun validationError(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return "Enter the PID of a running process"
        if (!text.all { it in '0'..'9' }) return "PID must contain digits only"
        val pid = text.toLongOrNull()
        if (pid == null || pid > MAX_PID) return "PID is out of range (maximum $MAX_PID)"
        if (pid == 0L) return "PID must be greater than 0"
        return null
    }
}
