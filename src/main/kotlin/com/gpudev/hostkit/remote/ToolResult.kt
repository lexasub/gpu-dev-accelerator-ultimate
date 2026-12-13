/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.remote

/**
 * [executedCommand] is the exact line that ran, rendered for the machine that ran it (see
 * [ExecutedCommandLine]). It is `null` when no process was started, for example on a staging or
 * transport failure, because then no command line exists to copy honestly.
 *
 * The top-level fields mirror the **last** step, so single-command consumers that predate
 * [steps] keep reading `stdout`/`stderr`/`exitCode` unchanged. Adapters build results with
 * [fromSteps]; results constructed by hand simply have no [steps] and are treated as one
 * anonymous command by consumers that need per-step detail.
 */
data class ToolResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val executedCommand: ExecutedCommandLine? = null,
    /** Per-command output in execution order; empty for hand-built results and legacy transports. */
    val steps: List<ToolStepOutput> = emptyList()
) {
    val combined: String get() = combineOutput(stdout, stderr)
    val success: Boolean get() = exitCode == 0 && !timedOut

    companion object {
        /** Wraps [steps] into a result whose top-level fields report the last step. */
        internal fun fromSteps(steps: List<ToolStepOutput>): ToolResult {
            val last = steps.lastOrNull() ?: return ToolResult(-1, "", "No command was provided", false)
            return ToolResult(
                exitCode = last.exitCode,
                stdout = last.stdout,
                stderr = last.stderr,
                timedOut = last.timedOut,
                executedCommand = last.executedCommand,
                steps = steps
            )
        }
    }
}

/**
 * Output of one command of a [ToolInvocation]. A single-command invocation produces one step; a
 * multi-step flow (nvcc cubin, then nvdisasm) produces two, so nothing that an earlier command
 * printed — `ptxas -Xptxas=-v` resource usage, for example — is lost behind the last command's
 * output.
 *
 * [command] is the argv as it was handed to the adapter, after artifact path mapping, so callers
 * can tell which tool produced this output.
 */
data class ToolStepOutput(
    val command: List<String>,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean,
    val executedCommand: ExecutedCommandLine? = null
) {
    val combined: String get() = combineOutput(stdout, stderr)
    val success: Boolean get() = exitCode == 0 && !timedOut
}

private fun combineOutput(stdout: String, stderr: String): String = buildString {
    if (stdout.isNotBlank()) append(stdout)
    if (stderr.isNotBlank()) {
        if (isNotEmpty()) append('\n')
        append(stderr)
    }
}
