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
import com.gpudev.accelerator.tools.CudaGdbCommandBuilder
import com.gpudev.accelerator.tools.CudaGdbSession
import com.gpudev.accelerator.tools.GpuToolchain
import java.io.File
import javax.swing.JComponent

/**
 * Starts an interactive local cuda-gdb session for a CUDA executable.
 *
 * Remote toolchains are rejected explicitly: driving cuda-gdb over CLion's SSH toolchain needs an
 * interactive remote terminal and is not implemented yet.
 */
class DebugWithCudaGdbAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        GpuToolchain.recordProfileUsage(project, ACTION_ID)
        GpuToolchain.inBackground(project, "Checking cuda-gdb availability", { _ ->
            GpuToolchain.isRemote(project) to GpuToolchain.cudaGdb(project)
        }, { probe ->
            val (remote, gdb) = probe
            when {
                remote -> notifyRemoteUnsupported(project)
                gdb == null -> notifyMissingCudaGdb(project)
                else -> openDialog(project, gdb)
            }
        })
    }

    private fun openDialog(project: Project, gdb: String) {
        val dialog = CudaGdbDialog(project, gdb)
        if (!dialog.showAndGet()) return
        val request = dialog.request

        val settings = GpuDevSettings.getInstance().state
        settings.cudaGdbLastExecutable = request.executable
        settings.cudaGdbProgramArguments = request.programArguments
        settings.cudaGdbWorkingDirectory = request.workingDirectory
        settings.cudaGdbPath = request.gdbPath
        settings.cudaGdbExtraArgs = request.extraArguments

        val command = CudaGdbCommandBuilder.build(
            request.gdbPath.ifBlank { gdb },
            request.extraArguments,
            request.executable,
            request.programArguments
        )
        val workingDirectory = request.workingDirectory.takeIf { it.isNotBlank() }?.let(::File)
            ?: File(request.executable).parentFile
        val title = "cuda-gdb: ${File(request.executable).name}"
        CudaGdbSession.launch(project, command, workingDirectory, title)?.let { error ->
            NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
                .createNotification("cuda-gdb could not start", error, NotificationType.ERROR)
                .notify(project)
        }
    }

    private fun notifyRemoteUnsupported(project: Project) {
        NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification(
                "Interactive cuda-gdb is not supported remotely",
                "The active CLion toolchain is remote. Switch CLion's default toolchain to a local one " +
                    "to debug with cuda-gdb; remote interactive debugging is not available yet.",
                NotificationType.WARNING
            ).notify(project)
    }

    private fun notifyMissingCudaGdb(project: Project) {
        NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification(
                "cuda-gdb not found",
                "Install the CUDA Toolkit and add cuda-gdb to PATH, or set its path in " +
                    "Settings | Tools | GPU Dev Accelerator.",
                NotificationType.WARNING
            ).notify(project)
    }

    private data class CudaGdbRequest(
        val executable: String,
        val programArguments: String,
        val workingDirectory: String,
        val gdbPath: String,
        val extraArguments: String
    )

    private class CudaGdbDialog(project: Project, gdb: String) : DialogWrapper(project) {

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
            gdbField.toolTipText = "Empty = resolve cuda-gdb on PATH"
        }

        override fun doValidate(): ValidationInfo? {
            val executable = executableField.text.trim()
            if (executable.isEmpty()) {
                return ValidationInfo("Choose the CUDA executable to debug", executableField)
            }
            if (!File(executable).isFile) {
                return ValidationInfo("Executable not found: $executable", executableField)
            }
            val directory = workingDirectoryField.text.trim()
            if (directory.isNotEmpty() && !File(directory).isDirectory) {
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
            .addComponent(
                JBLabel(
                    "<html>Build with -G for unoptimized device code you can step through.<br>" +
                        "Optimized kernels keep their performance but need -lineinfo for source correlation.</html>"
                )
            )
            .panel
    }

    private companion object {
        const val ACTION_ID = "debug-with-cuda-gdb"
    }
}
