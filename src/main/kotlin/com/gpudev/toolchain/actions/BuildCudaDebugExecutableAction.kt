/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.actions

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.gpudev.languages.cuda.CudaFileType
import com.gpudev.toolchain.settings.NvccBuildPreset
import com.gpudev.toolchain.settings.ToolchainProfile
import com.gpudev.ui.console.GpuConsoleService
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.nvcc.NvccCommandBuilder
import com.gpudev.toolchain.nvcc.NvccCommandOptions
import com.gpudev.toolchain.exec.NvccOutputParser
import com.gpudev.hostkit.remote.ToolArtifact
import com.gpudev.hostkit.remote.ToolArtifactKind
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import java.io.File

/**
 * Links one or more selected .cu files into an executable that cuda-gdb can load.
 *
 * The plain compile action only emits `.o` objects, so debugging needs this separate link step.
 * Debug flags come from Settings: `-g` (host) and `-G` (device, forces `-O0` for device code).
 */
class BuildCudaDebugExecutableAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val flavorReason = project?.let {
            GpuActionPresentation.cudaToolUnavailableReason(GpuToolchain.activeProfile(it).flavor)
        }
        e.presentation.isEnabled = project != null && flavorReason == null
        e.presentation.description = flavorReason
            ?: "Link selected .cu files into an executable for cuda-gdb, honoring -g/-G settings"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val flavorReason = GpuActionPresentation.cudaToolUnavailableReason(GpuToolchain.activeProfile(project).flavor)
        if (flavorReason != null) {
            CompileCudaAction.notifyNotApplicable(project, "CUDA debug build unavailable", flavorReason)
            return
        }
        val sources = chooseSources(project) ?: return
        FileDocumentManager.getInstance().saveAllDocuments()
        val output = chooseOutput(project, sources) ?: return

        val profile = GpuToolchain.activeProfile(project)
        val console = GpuConsoleService.getInstance(project)
        console.print("Building ${output.name} with nvcc", "Starting… (see Progress for status)")
        printDebugGuidance(console, profile)

        GpuToolchain.inBackground(project, "Building ${output.name} with nvcc", { _ ->
            buildExecutable(project, sources, output, profile)
        }, { pair ->
            if (pair == null) {
                CompileCudaAction.notifyMissingNvcc(project)
                return@inBackground
            }
            val (command, result) = pair
            console.print("nvcc: ${command.joinToString(" ")}", result.combined.ifBlank { "(no output)" }, !result.success)
            notifyResult(project, output, result)
        })
    }

    private fun chooseSources(project: Project): List<VirtualFile>? {
        val descriptor = FileChooserDescriptorFactory.createMultipleFilesNoJarsDescriptor()
            .withTitle("Select CUDA Source Files to Link")
            .withFileFilter { it.fileType == CudaFileType.INSTANCE }
        val files = FileChooser.chooseFiles(descriptor, project, null).toList()
        return files.ifEmpty { null }
    }

    private fun chooseOutput(project: Project, sources: List<VirtualFile>): File? {
        val first = sources.first()
        val saver = FileSaverDescriptor(
            "Build CUDA Debug Executable",
            "Choose where to write the linked executable"
        )
        val wrapper = FileChooserFactory.getInstance()
            .createSaveFileDialog(saver, project)
            .save(first.parent, first.nameWithoutExtension) ?: return null
        return wrapper.file
    }

    private fun buildExecutable(
        project: Project,
        sources: List<VirtualFile>,
        output: File,
        profile: ToolchainProfile
    ): Pair<List<String>, ToolResult>? {
        val nvcc = GpuToolchain.nvcc(project) ?: return null
        val includeRoot = project.basePath ?: sources.first().parent.path
        val sourcePaths = sources.map { it.path }
        val command = NvccCommandBuilder.link(
            nvcc,
            sourcePaths,
            output.path,
            NvccCommandOptions.fromProfile(profile).copy(includeDirectories = listOf(includeRoot))
        )
        val invocation = ToolInvocation(
            command,
            File(sources.first().parent.path),
            sources.map { ToolArtifact(File(it.path), ToolArtifactKind.INPUT) } +
                listOf(
                    ToolArtifact(output, ToolArtifactKind.OUTPUT),
                    ToolArtifact(File(includeRoot), ToolArtifactKind.PATH_REFERENCE)
                )
        )
        return command to GpuToolchain.execute(project, invocation, ACTION_ID)
    }

    private fun printDebugGuidance(console: GpuConsoleService, profile: ToolchainProfile) {
        when (profile.buildPreset) {
            NvccBuildPreset.DEBUG -> console.print(
                "cuda-gdb debug build",
                "-G disables device optimizations (device code is built at -O0), so step through kernels here " +
                    "and switch the toolchain preset to Profile when measuring performance."
            )
            else -> console.print(
                "cuda-gdb debug build",
                "The active toolchain preset is ${profile.buildPreset.label}, so no -g/-G debug info is " +
                    "emitted. Select the Debug preset in Settings | Tools | GPU Dev Accelerator before debugging."
            )
        }
    }

    private fun notifyResult(project: Project, output: File, result: ToolResult) {
        val group = NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
        if (result.success) {
            group.createNotification(
                "CUDA executable built",
                output.absolutePath,
                NotificationType.INFORMATION
            ).notify(project)
        } else {
            group.createNotification(
                "CUDA executable build failed",
                if (result.timedOut) "nvcc timed out" else
                    "${NvccOutputParser.errorCount(result.combined)} error(s) — see GPU Dev console",
                NotificationType.ERROR
            ).notify(project)
        }
    }

    private companion object {
        const val ACTION_ID = "build-cuda-debug-executable"
    }
}
