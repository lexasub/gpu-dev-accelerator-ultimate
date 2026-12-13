/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.toolchain.exec.ToolArtifact
import com.gpudev.toolchain.exec.ToolArtifactKind
import com.gpudev.toolchain.exec.ToolInvocation
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Output layout below the project root: `<project>/.gpudev/profiler/<timestamp>-<tool>/`. */
object ProfilerSessionLayout {
    const val RELATIVE_ROOT = ".gpudev/profiler"

    private val TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun timestamp(now: LocalDateTime): String = now.format(TIMESTAMP_FORMAT)

    fun outputDirectory(projectRoot: File, tool: ProfilerSessionTool, timestamp: String): File =
        File(projectRoot, "$RELATIVE_ROOT/$timestamp-${tool.id}")
}

/**
 * Builds the exact profiler command line and the execution artifacts for one session.
 *
 * Artifacts tell remote adapters what to upload and download: the program is an [INPUT], the
 * produced report is an [OUTPUT]. [ToolInvocation.workDir] is the user's working directory, which
 * the adapter maps to the remote path.
 */
internal object ProfilerSessionCommand {

    fun build(toolPath: String, request: ProfilerSessionRequest): List<String> =
        when (request.tool) {
            ProfilerSessionTool.NCU -> ncuCommand(toolPath, request)
            ProfilerSessionTool.NSYS -> nsysCommand(toolPath, request)
        }

    fun invocation(toolPath: String, request: ProfilerSessionRequest): ToolInvocation = ToolInvocation(
        command = build(toolPath, request),
        workDir = request.workingDirectory?.trim()?.takeIf(String::isNotEmpty)?.let(::File),
        artifacts = listOf(
            ToolArtifact(File(request.executable), ToolArtifactKind.INPUT),
            ToolArtifact(request.reportFile, ToolArtifactKind.OUTPUT)
        )
    )

    private fun ncuCommand(toolPath: String, request: ProfilerSessionRequest): List<String> = buildList {
        add(toolPath)
        add("--set")
        add(request.ncuSet)
        add("--target-processes")
        add("all")
        add("--export")
        add(request.reportFile.absolutePath)
        add("--force-overwrite")
        add(request.executable)
        addAll(request.arguments)
    }

    private fun nsysCommand(toolPath: String, request: ProfilerSessionRequest): List<String> = buildList {
        add(toolPath)
        add("profile")
        add("--trace=${request.nsysTraceText()}")
        add("--force-overwrite=true")
        add("-o")
        add(request.nsysOutputPrefix.absolutePath)
        add(request.executable)
        addAll(request.arguments)
    }
}
