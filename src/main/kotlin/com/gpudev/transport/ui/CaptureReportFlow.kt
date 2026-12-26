/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.ui

import com.gpudev.projectplugin.command.PluginCommandRunResult
import com.gpudev.projectplugin.command.PluginCommandRunner
import com.gpudev.projectplugin.manifest.PluginManifest
import com.gpudev.transport.model.TransportReport
import java.nio.file.Files
import java.nio.file.Path

/** Outcome of one capture-then-report run. */
internal sealed interface CaptureReportResult {
    data class Ok(val report: TransportReport, val logFile: Path) : CaptureReportResult

    data class Failed(val message: String) : CaptureReportResult
}

/**
 * Runs a plugin's `capture` command, takes its declared output file as the transport log and
 * immediately runs `transport-report` against it.
 *
 * Pure JVM: no Swing, no project services and no shell; callers choose the threads, and
 * [PluginCommandRunner]/[TransportReportRunner] carry the process execution.
 */
internal class CaptureReportFlow(
    private val commandRunner: PluginCommandRunner,
    private val reportRunner: TransportReportRunner
) {
    fun run(
        pluginDir: Path,
        manifest: PluginManifest,
        projectPath: Path,
        previousLogFile: Path? = null
    ): CaptureReportResult {
        val command = manifest.commands[CAPTURE_COMMAND]
            ?: return CaptureReportResult.Failed(missingCaptureMessage(manifest))
        val capture = when (
            val result = commandRunner.run(
                pluginDir,
                CAPTURE_COMMAND,
                command,
                projectPath,
                previousLogFile
            )
        ) {
            is PluginCommandRunResult.Failed ->
                return CaptureReportResult.Failed("Cannot run $CAPTURE_COMMAND: ${result.message}")
            is PluginCommandRunResult.Ok -> result
        }
        val logFile = capture.outFile?.takeIf { Files.isRegularFile(it) && Files.size(it) > 0 }
            ?: return CaptureReportResult.Failed(
                "Capture finished (exit ${capture.exitCode}) but no log/output file was produced."
            )
        return when (
            val report = reportRunner.run(pluginDir, manifest.commands, projectPath, logFile, TRANSPORT_COMMAND)
        ) {
            is TransportRunResult.Ok -> CaptureReportResult.Ok(report.report, logFile)
            is TransportRunResult.Failed ->
                CaptureReportResult.Failed("Capture ok, but $TRANSPORT_COMMAND failed: ${report.message}")
        }
    }

    private fun missingCaptureMessage(manifest: PluginManifest): String {
        val names = manifest.commands.keys.sorted().joinToString(", ")
        return if (names.isEmpty()) {
            "No commands declared (expected '$CAPTURE_COMMAND')."
        } else {
            "No '$CAPTURE_COMMAND' command declared (available: $names)."
        }
    }

    companion object {
        const val CAPTURE_COMMAND: String = "capture"
        const val TRANSPORT_COMMAND: String = TransportReportRunner.DEFAULT_COMMAND
    }
}
