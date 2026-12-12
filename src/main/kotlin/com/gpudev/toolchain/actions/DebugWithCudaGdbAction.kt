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
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.gpudev.toolchain.settings.GpuDevSettings
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainPresentation
import com.gpudev.toolchain.debug.CudaGdbCommandBuilder
import com.gpudev.toolchain.debug.CudaGdbLaunchRequest
import com.gpudev.toolchain.debug.CudaGdbStartupPresets
import com.gpudev.toolchain.ssh.CudaGdbRemoteCommand
import com.gpudev.toolchain.debug.CudaGdbSession
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.toolchain.ToolchainResolver
import java.io.File
import javax.swing.JCheckBox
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
        val project = e.project
        val flavorReason = project?.let {
            GpuActionPresentation.cudaToolUnavailableReason(GpuToolchain.activeProfile(it).flavor)
        }
        e.presentation.isEnabled = project != null && flavorReason == null
        e.presentation.description = flavorReason
            ?: "Start an interactive local cuda-gdb session for a CUDA executable"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val flavorReason = GpuActionPresentation.cudaToolUnavailableReason(GpuToolchain.activeProfile(project).flavor)
        if (flavorReason != null) {
            notify(project, "cuda-gdb unavailable", flavorReason, NotificationType.WARNING)
            return
        }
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
        val dialog = CudaGdbDialog(
            project = project,
            gdb = probe.gdb.orEmpty(),
            remote = remote,
            initialPresets = CudaGdbStartupPresets.of(probe.resolved.profile)
        )
        if (!dialog.showAndGet()) return
        val request = dialog.request
        savePresets(probe.resolved.profile.id, request.presets)

        val settings = GpuDevSettings.getInstance().state
        settings.cudaGdbLastExecutable = request.executable
        settings.cudaGdbProgramArguments = request.programArguments
        settings.cudaGdbWorkingDirectory = request.workingDirectory
        settings.cudaGdbPath = request.gdbPath
        settings.cudaGdbExtraArgs = request.extraArguments

        val gdb = request.gdbPath.ifBlank { probe.gdb ?: return }
        if (remote) launchRemote(project, probe.resolved, gdb, request) else launchLocal(project, gdb, request)
    }

    /** Startup presets are per toolchain profile, so the dialog edits the profile it was opened for. */
    private fun savePresets(profileId: String, presets: CudaGdbStartupPresets) {
        val profile = GpuDevSettings.getInstance().state.profiles.firstOrNull { it.id == profileId } ?: return
        profile.gdbBreakOnLaunch = presets.breakOnLaunch
        profile.gdbBreakOnError = presets.breakOnError
        profile.gdbNoPagination = presets.noPagination
        profile.gdbRunOnStart = presets.runOnStart
    }

    private fun launchLocal(project: Project, gdb: String, request: CudaGdbRequest) {
        val command = CudaGdbCommandBuilder.build(
            gdb,
            request.extraArguments,
            request.executable,
            request.programArguments,
            request.presets
        )
        val workingDirectory = request.workingDirectory.takeIf { it.isNotBlank() }?.let(::File)
            ?: File(request.executable).parentFile
        val title = "cuda-gdb: ${File(request.executable).name}"
        CudaGdbSession.launch(
            project,
            CudaGdbLaunchRequest(command, workingDirectory, title)
        )?.let { error ->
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
            workDirectory = workingDirectory,
            presets = request.presets
        )
        when (plan) {
            is CudaGdbRemoteCommand.Plan.Failure ->
                notify(project, "cuda-gdb could not start", plan.message, NotificationType.ERROR)

            is CudaGdbRemoteCommand.Plan.Ready -> {
                val host = resolved.profile.remote.host.trim()
                val name = plan.remoteExecutable?.let { File(it).name } ?: "cuda-gdb"
                val title = "cuda-gdb: $name @ $host"
                val header = "Plugin SSH backend (${ToolchainPresentation.displayName(resolved.profile)}) · " +
                    "host $host · working directory ${plan.remoteDirectory ?: "ssh login directory"} · no file transfer"
                CudaGdbSession.launch(
                    project,
                    CudaGdbLaunchRequest(
                        command = plan.commandLine,
                        workDirectory = null,
                        title = title,
                        mapper = resolved.mapper,
                        header = header
                    )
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
        notify(project, CudaGdbMessages.clionRemoteRefusal(), NotificationType.WARNING)
    }

    private fun notifyMissingHost(project: Project, resolved: ResolvedToolchain) {
        notify(project, CudaGdbMessages.missingHost(resolved), NotificationType.WARNING)
    }

    private fun notifyMissingCudaGdb(project: Project, resolved: ResolvedToolchain) {
        notify(project, CudaGdbMessages.missingCudaGdb(resolved), NotificationType.WARNING)
    }

    private fun notify(project: Project, text: CudaGdbMessages.Text, type: NotificationType) {
        notify(project, text.title, text.message, type)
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
        val extraArguments: String,
        val presets: CudaGdbStartupPresets
    )

    private class CudaGdbDialog(
        project: Project,
        gdb: String,
        private val remote: Boolean,
        initialPresets: CudaGdbStartupPresets
    ) : DialogWrapper(project) {

        private val settings = GpuDevSettings.getInstance().state
        private val executableField = TextFieldWithBrowseButton()
        private val programArgumentsField = JBTextField(settings.cudaGdbProgramArguments)
        private val workingDirectoryField = TextFieldWithBrowseButton()
        private val gdbField = TextFieldWithBrowseButton()
        private val extraArgumentsField = JBTextField(settings.cudaGdbExtraArgs)
        private val breakOnLaunchBox = JCheckBox("Break at kernel launch", initialPresets.breakOnLaunch)
        private val breakOnErrorBox = JCheckBox("Stop on CUDA API errors", initialPresets.breakOnError)
        private val noPaginationBox = JCheckBox("Disable pagination", initialPresets.noPagination)
        private val runOnStartBox = JCheckBox("Run immediately after setup", initialPresets.runOnStart)
        private val presetPreview = JBLabel()

        init {
            title = "Debug with cuda-gdb"
            initFileFields(project)
            gdbField.text = gdb
            workingDirectoryField.text = settings.cudaGdbWorkingDirectory
            breakOnLaunchBox.toolTipText = CudaGdbStartupPresets.BREAK_ON_LAUNCH
            breakOnErrorBox.toolTipText = CudaGdbStartupPresets.BREAK_ON_ERROR
            noPaginationBox.toolTipText = CudaGdbStartupPresets.PAGINATION_OFF
            runOnStartBox.toolTipText = CudaGdbStartupPresets.RUN
            listOf(breakOnLaunchBox, breakOnErrorBox, noPaginationBox, runOnStartBox)
                .forEach { it.addItemListener { refreshPreview() } }
            refreshPreview()
            init()
        }

        private fun presets(): CudaGdbStartupPresets = CudaGdbStartupPresets(
            breakOnLaunch = breakOnLaunchBox.isSelected,
            breakOnError = breakOnErrorBox.isSelected,
            noPagination = noPaginationBox.isSelected,
            runOnStart = runOnStartBox.isSelected
        )

        private fun refreshPreview() {
            val presets = presets()
            presetPreview.text = if (presets.isEmpty) {
                "No startup presets: cuda-gdb starts in its normal state"
            } else {
                "Adds: ${presets.display()}"
            }
        }

        val request: CudaGdbRequest
            get() = CudaGdbRequest(
                executableField.text.trim(),
                programArgumentsField.text.trim(),
                workingDirectoryField.text.trim(),
                gdbField.text.trim(),
                extraArgumentsField.text.trim(),
                presets()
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
            .addComponent(JBLabel("cuda-gdb startup presets (stored in this toolchain profile):"))
            .addComponent(breakOnLaunchBox)
            .addComponent(breakOnErrorBox)
            .addComponent(noPaginationBox)
            .addComponent(runOnStartBox)
            .addComponent(presetPreview)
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
