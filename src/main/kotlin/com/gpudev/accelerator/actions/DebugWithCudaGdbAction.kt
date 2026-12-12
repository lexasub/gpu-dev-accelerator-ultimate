/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.actions

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.gpudev.accelerator.settings.GpuDevSettings
import com.gpudev.accelerator.settings.ToolchainKind
import com.gpudev.accelerator.settings.ToolchainPresentation
import com.gpudev.accelerator.tools.CudaGdbCommandBuilder
import com.gpudev.accelerator.tools.CudaGdbRemoteCommand
import com.gpudev.accelerator.tools.CudaGdbSession
import com.gpudev.accelerator.tools.GpuToolchain
import com.gpudev.accelerator.tools.ResolvedToolchain
import com.gpudev.accelerator.tools.ToolchainResolver
import java.io.File
import javax.swing.JComponent

/**
 * Starts an interactive cuda-gdb session for a CUDA executable.
 *
 * Local profiles run cuda-gdb directly. The plugin SSH backend (shared filesystem, no transfers)
 * runs it on the configured host through `ssh -tt`, so the PTY session stays interactive and the
 * user's local paths are mapped to the host before the command is built. CLion's default SSH
 * toolchain is refused explicitly: its API only runs captured commands, so it cannot host an
 * interactive debugger.
 */
class DebugWithCudaGdbAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        GpuToolchain.recordProfileUsage(project, ACTION_ID)
        GpuToolchain.inBackground(project, "Checking cuda-gdb availability", { _ -> probe(project) }, { probe ->
            when {
                probe.clionRemote -> notifyClionRemoteUnsupported(project)
                probe.missingHost -> notifyMissingHost(project, probe.resolved)
                probe.gdb == null -> notifyMissingCudaGdb(project, probe.resolved)
                else -> openDialog(project, probe)
            }
        })
    }

    /**
     * Resolves the backend and cuda-gdb in one background round trip.
     *
     * The CLion and "no host" cases deliberately skip the cuda-gdb probe: both would otherwise run
     * a resolution that cannot lead to an interactive session.
     */
    private fun probe(project: Project): Probe {
        val resolved = ToolchainResolver.resolve(project)
        val remote = resolved.profile.kind == ToolchainKind.PLUGIN_SSH_SHARED_FS
        val missingHost = remote && resolved.profile.remote.host.isBlank()
        val clionRemote = resolved.profile.kind == ToolchainKind.CLION_SSH_DEFAULT && GpuToolchain.isRemote(project)
        val gdb = if (missingHost || clionRemote) null else GpuToolchain.cudaGdb(project)
        return Probe(resolved, clionRemote, missingHost, gdb)
    }

    private fun openDialog(project: Project, probe: Probe) {
        val remote = probe.resolved.profile.kind == ToolchainKind.PLUGIN_SSH_SHARED_FS
        val dialog = CudaGdbDialog(project, probe.gdb.orEmpty(), remote)
        if (!dialog.showAndGet()) return
        val request = dialog.request

        val settings = GpuDevSettings.getInstance().state
        settings.cudaGdbLastExecutable = request.executable
        settings.cudaGdbProgramArguments = request.programArguments
        settings.cudaGdbWorkingDirectory = request.workingDirectory
        settings.cudaGdbPath = request.gdbPath
        settings.cudaGdbExtraArgs = request.extraArguments

        val gdb = request.gdbPath.ifBlank { probe.gdb ?: return }
        if (remote) launchRemote(project, probe.resolved, gdb, request) else launchLocal(project, gdb, request)
    }

    private fun launchLocal(project: Project, gdb: String, request: CudaGdbRequest) {
        val command = CudaGdbCommandBuilder.build(
            gdb,
            request.extraArguments,
            request.executable,
            request.programArguments
        )
        val workingDirectory = request.workingDirectory.takeIf { it.isNotBlank() }?.let(::File)
            ?: File(request.executable).parentFile
        val title = "cuda-gdb: ${File(request.executable).name}"
        CudaGdbSession.launch(project, command, workingDirectory, title)?.let { error ->
            notify(project, "cuda-gdb could not start", error, NotificationType.ERROR)
        }
    }

    private fun launchRemote(
        project: Project,
        resolved: ResolvedToolchain,
        gdb: String,
        request: CudaGdbRequest
    ) {
        val workingDirectory = request.workingDirectory.takeIf { it.isNotBlank() }
            ?: File(request.executable).parent
        val plan = CudaGdbRemoteCommand.plan(
            remote = resolved.profile.remote,
            mapper = resolved.mapper,
            gdb = gdb,
            extraArguments = request.extraArguments,
            executable = request.executable,
            programArguments = request.programArguments,
            workDirectory = workingDirectory
        )
        when (plan) {
            is CudaGdbRemoteCommand.Plan.Failure ->
                notify(project, "cuda-gdb could not start", plan.message, NotificationType.ERROR)

            is CudaGdbRemoteCommand.Plan.Ready -> {
                val host = resolved.profile.remote.host.trim()
                val title = "cuda-gdb: ${File(plan.remoteExecutable).name} @ $host"
                val header = "Plugin SSH backend (${ToolchainPresentation.displayName(resolved.profile)}) · " +
                    "host $host · working directory ${plan.remoteDirectory ?: "ssh login directory"} · no file transfer"
                CudaGdbSession.launch(
                    project = project,
                    command = plan.commandLine,
                    workDirectory = null,
                    title = title,
                    mapper = resolved.mapper,
                    header = header
                )?.let { error ->
                    notify(
                        project,
                        "cuda-gdb could not start",
                        "$error\n\nRemote command: ${plan.remoteCommand}",
                        NotificationType.ERROR
                    )
                }
            }
        }
    }

    private fun notifyClionRemoteUnsupported(project: Project) {
        notify(
            project,
            "Interactive cuda-gdb needs the plugin SSH backend",
            "The active CLion toolchain is remote and CLion's deployment API only runs captured commands, " +
                "so it cannot host an interactive debugger. Create a \"Plugin SSH (shared filesystem)\" " +
                "toolchain for the same host and select it for this project.",
            NotificationType.WARNING
        )
    }

    private fun notifyMissingHost(project: Project, resolved: ResolvedToolchain) {
        notify(
            project,
            "Plugin SSH toolchain has no host",
            "Set the host for toolchain \"${ToolchainPresentation.displayName(resolved.profile)}\" in " +
                "Settings | Tools | GPU Dev Accelerator.",
            NotificationType.WARNING
        )
    }

    private fun notifyMissingCudaGdb(project: Project, resolved: ResolvedToolchain) {
        val host = resolved.profile.remote.host.trim().takeIf {
            resolved.profile.kind != ToolchainKind.LOCAL && it.isNotEmpty()
        }
        val message = if (host == null) {
            "Install the CUDA Toolkit and add cuda-gdb to PATH, or set its path in " +
                "Settings | Tools | GPU Dev Accelerator."
        } else {
            "Install the CUDA Toolkit on '$host' so a non-interactive SSH shell can run cuda-gdb, or set " +
                "its path in toolchain \"${ToolchainPresentation.displayName(resolved.profile)}\"."
        }
        notify(project, "cuda-gdb not found", message, NotificationType.WARNING)
    }

    private fun notify(project: Project, title: String, content: String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification(title, content, type)
            .notify(project)
    }

    private data class Probe(
        val resolved: ResolvedToolchain,
        val clionRemote: Boolean,
        val missingHost: Boolean,
        val gdb: String?
    )

    private data class CudaGdbRequest(
        val executable: String,
        val programArguments: String,
        val workingDirectory: String,
        val gdbPath: String,
        val extraArguments: String
    )

    private class CudaGdbDialog(project: Project, gdb: String, private val remote: Boolean) : DialogWrapper(project) {

        private val settings = GpuDevSettings.getInstance().state
        private val executableField = TextFieldWithBrowseButton()
        private val programArgumentsField = JBTextField(settings.cudaGdbProgramArguments)
        private val workingDirectoryField = TextFieldWithBrowseButton()
        private val gdbField = TextFieldWithBrowseButton()
        private val extraArgumentsField = JBTextField(settings.cudaGdbExtraArgs)

        init {
            title = "Debug with cuda-gdb"
            initFileFields(project)
            gdbField.text = gdb
            workingDirectoryField.text = settings.cudaGdbWorkingDirectory
            init()
        }

        val request: CudaGdbRequest
            get() = CudaGdbRequest(
                executableField.text.trim(),
                programArgumentsField.text.trim(),
                workingDirectoryField.text.trim(),
                gdbField.text.trim(),
                extraArgumentsField.text.trim()
            )

        private fun initFileFields(project: Project) {
            val executableDescriptor = FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
                .withTitle("Select CUDA Executable to Debug")
            executableField.addBrowseFolderListener(
                "Select CUDA Executable to Debug", null, project, executableDescriptor
            )
            executableField.text = settings.cudaGdbLastExecutable

            val directoryDescriptor = FileChooserDescriptorFactory.createSingleFolderDescriptor()
                .withTitle("Select Working Directory")
            workingDirectoryField.addBrowseFolderListener(
                "Select Working Directory", null, project, directoryDescriptor
            )

            val gdbDescriptor = FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
                .withTitle("Select cuda-gdb Executable")
            gdbField.addBrowseFolderListener("Select cuda-gdb Executable", null, project, gdbDescriptor)
            gdbField.toolTipText = "Empty = resolve cuda-gdb on the toolchain host"
        }

        override fun doValidate(): ValidationInfo? {
            val executable = executableField.text.trim()
            if (executable.isEmpty()) {
                return ValidationInfo("Choose the CUDA executable to debug", executableField)
            }
            // On a remote profile the files are checked on the host when the session starts; a
            // local existence check would reject paths that only the shared filesystem resolves.
            if (!remote && !File(executable).isFile) {
                return ValidationInfo("Executable not found: $executable", executableField)
            }
            val directory = workingDirectoryField.text.trim()
            if (!remote && directory.isNotEmpty() && !File(directory).isDirectory) {
                return ValidationInfo("Working directory not found: $directory", workingDirectoryField)
            }
            return null
        }

        override fun createCenterPanel(): JComponent = FormBuilder.createFormBuilder()
            .addLabeledComponent("Executable:", executableField)
            .addLabeledComponent("Program arguments:", programArgumentsField)
            .addLabeledComponent("Working directory:", workingDirectoryField)
            .addLabeledComponent("cuda-gdb (empty = PATH):", gdbField)
            .addLabeledComponent("Extra cuda-gdb arguments:", extraArgumentsField)
            .apply {
                if (remote) {
                    addComponent(
                        JBLabel(
                            "Paths are mapped to the toolchain host; the session runs over SSH on the shared " +
                                "filesystem and nothing is uploaded."
                        )
                    )
                }
                addComponent(
                    JBLabel(
                        "<html>Build with -G for unoptimized device code you can step through.<br>" +
                            "Optimized kernels keep their performance but need -lineinfo for source correlation.</html>"
                    )
                )
            }
            .panel
    }

    private companion object {
        const val ACTION_ID = "debug-with-cuda-gdb"
    }
}
