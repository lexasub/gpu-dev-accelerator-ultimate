/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

/**
 * Best-effort check that a PID is visible on the toolchain host before cuda-gdb attaches to it.
 *
 * The check is intentionally one cheap `ps` call and never inspects permissions: whether the user
 * may `ptrace` the process depends on the process owner, capabilities and `ptrace_scope`, and only
 * cuda-gdb can answer that authoritatively. Anything the check cannot prove (missing `ps`, timeout,
 * transport failure, odd exit codes) is [Status.Unknown] and must not block the attach.
 */
internal object CudaGdbAttachPreflight {

    sealed class Status {
        /** The host reports a live process with that PID. */
        data object Exists : Status()

        /** `ps` ran to completion and reported no such process. */
        data object Missing : Status()

        /** The check could not answer; the caller proceeds and lets cuda-gdb report the truth. */
        data class Unknown(val detail: String? = null) : Status()
    }

    /** `-o comm=` prints the command name without a header, so missing PIDs yield empty output. */
    fun command(pid: Long): List<String> = listOf("ps", "-p", pid.toString(), "-o", "comm=")

    fun parse(
        exitCode: Int,
        stdout: String,
        timedOut: Boolean = false,
        stderr: String = ""
    ): Status {
        if (timedOut) return Status.Unknown("ps timed out")
        val name = stdout.trim()
        return when {
            exitCode == 0 && name.isNotEmpty() -> Status.Exists
            // A clean "no rows" answer. When ps also complained (restricted /proc, unsupported
            // option, broken shell) treat it as unknown rather than a false negative.
            exitCode == 1 && name.isEmpty() && stderr.isBlank() -> Status.Missing
            else -> Status.Unknown(stderr.trim().takeIf { it.isNotEmpty() })
        }
    }
}
