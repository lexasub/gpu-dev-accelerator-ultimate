/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.hostkit.remote.ToolResult
import java.io.File

/** Result of one profiler session after checking that there is a report worth importing. */
internal sealed interface ProfilerSessionOutcome {
    data class Importable(val report: File) : ProfilerSessionOutcome
    data class Failed(val message: String) : ProfilerSessionOutcome
    data class Canceled(val message: String) : ProfilerSessionOutcome
}

/**
 * Maps a [ToolResult] to an import decision. A zero exit code is not enough: the report must
 * exist and be non-empty, otherwise the importer would replace the current report with nothing.
 *
 * The report names are the ones the tools really produce: `ncu --export …/x.ncu-rep` and
 * `nsys profile -o …/x` write `x.ncu-rep` / `x.nsys-rep` respectively (ncu does not double the
 * suffix when it is already present, and nsys appends it to the bare prefix).
 */
internal object ProfilerSessionOutcomes {

    /** Creates the run directory, or returns an actionable message instead of failing later. */
    fun ensureOutputDirectory(directory: File): String? {
        if (directory.isDirectory) return null
        if (directory.mkdirs() || directory.isDirectory) return null
        return "Could not create ${directory.absolutePath}. " +
            "Check that the project directory is writable, then run the profile again."
    }

    fun classify(
        request: ProfilerSessionRequest,
        result: ToolResult,
        canceled: Boolean = false
    ): ProfilerSessionOutcome {
        if (canceled) {
            return ProfilerSessionOutcome.Canceled(
                "Profiling was stopped before ${request.tool.label} produced an importable report. " +
                    "The current report is unchanged; the partial artifact, if any, stays in " +
                    "${request.outputDirectory.absolutePath} for inspection."
            )
        }
        if (!result.success) return ProfilerSessionOutcome.Failed(failureMessage(request, result))
        val report = request.reportFile
        if (!report.isFile) {
            return ProfilerSessionOutcome.Failed(
                "${request.tool.label} exited successfully but did not create ${report.name} " +
                    "in ${report.parentFile?.absolutePath ?: report.absolutePath}. " +
                    "The program may not have launched any kernels; see the console output."
            )
        }
        if (report.length() == 0L) {
            return ProfilerSessionOutcome.Failed(
                "${request.tool.label} created an empty ${report.name} in " +
                    "${report.parentFile?.absolutePath ?: report.absolutePath}. " +
                    "See the console output for the profiler diagnostics."
            )
        }
        return ProfilerSessionOutcome.Importable(report)
    }

    private fun failureMessage(request: ProfilerSessionRequest, result: ToolResult): String {
        if (result.timedOut) {
            return "Profiling timed out. Increase the timeout in Settings | Tools | GPU Dev Accelerator."
        }
        val firstLine = result.combined.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty)
        return firstLine ?: "${request.tool.label} exited with code ${result.exitCode}."
    }
}
