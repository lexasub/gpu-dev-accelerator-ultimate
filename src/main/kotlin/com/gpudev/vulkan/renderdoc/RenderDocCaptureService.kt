/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.renderdoc

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.exec.ToolArtifact
import com.gpudev.toolchain.exec.ToolArtifactKind
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.vulkan.run.ExternalCommand
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import java.io.File

/** One RenderDoc capture requested by the user. */
internal data class RenderDocCaptureRequest(
    val command: ExternalCommand,
    val captureFile: String? = null,
    val waitForExit: Boolean = true,
    val apiValidation: Boolean = false
)

/**
 * Capture outcome. [failure] is set before any process runs (missing tool, unsupported backend);
 * [result] is the tool output when it did run. [captures] contains only files newer than this run.
 */
internal data class RenderDocCaptureOutcome(
    val profileName: String,
    val tool: String?,
    val command: List<String>,
    val template: String,
    val result: ToolResult?,
    val captures: List<File>,
    val failure: String? = null
) {
    val success: Boolean get() = failure == null && result?.success == true
}

/**
 * Thin RenderDoc launcher: build `renderdoccmd capture`, run it through the active toolchain, then
 * locate the `.rdc` it wrote. No capture parsing, no replay, no run-configuration integration.
 *
 * CLion's remote toolchain is rejected explicitly: it runs commands on a host whose filesystem the
 * IDE cannot inspect, so the produced capture could be reported but never opened or revealed. The
 * plugin SSH shared-filesystem profile is supported because the capture appears under the mount.
 */
internal object RenderDocCaptureService {

    const val ACTION_ID = "renderdoc-capture"
    const val CLOCK_SLACK_MS = 5_000L

    fun capture(project: Project, request: RenderDocCaptureRequest): RenderDocCaptureOutcome {
        val profile = GpuToolchain.activeProfile(project)
        if (profile.kind == ToolchainKind.CLION_SSH_DEFAULT) {
            return failure(profile.name, RenderDocMessages.unsupportedRemote())
        }
        val tool = GpuToolchain.renderdoc(project)
            ?: return failure(profile.name, RenderDocMessages.missingTool(profile.name))
        val template = RenderDocCommandBuilder.normalizeTemplate(
            request.captureFile?.takeIf(String::isNotBlank)
                ?: RenderDocCommandBuilder.defaultTemplate(
                    project.basePath,
                    request.command.executable,
                    RenderDocCommandBuilder.timestamp()
                )
        )
        val command = RenderDocCommandBuilder.capture(
            tool = tool,
            executable = request.command.executable,
            arguments = request.command.arguments,
            options = RenderDocCaptureOptions(
                workingDirectory = request.command.workingDirectory,
                captureFile = template,
                waitForExit = request.waitForExit,
                apiValidation = request.apiValidation
            )
        )
        val startedAt = System.currentTimeMillis() - CLOCK_SLACK_MS
        val invocation = ToolInvocation(
            command = command,
            workDir = request.command.workDirFile,
            artifacts = buildList {
                add(ToolArtifact(File(template), ToolArtifactKind.PATH_REFERENCE))
                request.command.workDirFile?.let { add(ToolArtifact(it, ToolArtifactKind.PATH_REFERENCE)) }
            }
        )
        val result = GpuToolchain.execute(project, invocation, ACTION_ID)
        val captures = findCaptures(template, startedAt, request.captureFile.isNullOrBlank())
        return RenderDocCaptureOutcome(profile.name, tool, command, template, result, captures)
    }

    private fun findCaptures(template: String, sinceMs: Long, scanDefaultDirectories: Boolean): List<File> {
        val directory = File(template).parentFile ?: File(".")
        val candidates = directory.listFiles().orEmpty()
            .map { CaptureFileStamp(it.absolutePath, it.lastModified()) }
        val matches = RenderDocCaptureFiles.produced(template, candidates, sinceMs)
        if (matches.isNotEmpty() || !scanDefaultDirectories) return matches.map { File(it.path) }
        val directories = RenderDocCommandBuilder.defaultCaptureDirectories(
            home = System.getProperty("user.home").orEmpty(),
            xdgDataHome = System.getenv("XDG_DATA_HOME"),
            windows = SystemInfo.isWindows
        )
        val defaults = directories.flatMap { path ->
            File(path).listFiles().orEmpty().map { CaptureFileStamp(it.absolutePath, it.lastModified()) }
        }
        return RenderDocCaptureFiles.producedInDirectories(directories, defaults, sinceMs).map { File(it.path) }
    }

    private fun failure(profileName: String, message: String): RenderDocCaptureOutcome =
        RenderDocCaptureOutcome(profileName, null, emptyList(), "", null, emptyList(), message)
}
