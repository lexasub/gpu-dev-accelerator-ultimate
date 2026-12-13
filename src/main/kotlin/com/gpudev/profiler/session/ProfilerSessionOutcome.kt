/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.toolchain.exec.ToolResult
import java.io.File

/** Result of one profiler session after checking that there is a report worth importing. */
internal sealed interface ProfilerSessionOutcome {
    data class Importable(val report: File) : ProfilerSessionOutcome
    data class Failed(val message: String) : ProfilerSessionOutcome
}

/**
 * Maps a [ToolResult] to an import decision. A zero exit code is not enough: the report must
 * exist and be non-empty, otherwise the importer would replace the current report with nothing.
 */
internal object ProfilerSessionOutcomes {

    fun classify(request: ProfilerSessionRequest, result: ToolResult): ProfilerSessionOutcome {
        if (!result.success) return ProfilerSessionOutcome.Failed(failureMessage(request, result))
        val report = request.reportFile
        if (!report.isFile) {
            return ProfilerSessionOutcome.Failed("${request.tool.label} did not create ${report.name}.")
        }
        if (report.length() == 0L) {
            return ProfilerSessionOutcome.Failed("${request.tool.label} created an empty ${report.name}.")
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
