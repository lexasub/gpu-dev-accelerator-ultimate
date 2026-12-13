/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.runconfig

import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.debug.CudaGdbStartupPresets
import com.gpudev.toolchain.debug.dap.CudaGdbProcessDiscovery
import com.gpudev.toolchain.debug.dap.CudaGdbProcessPickerDialog
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import java.awt.BorderLayout
import java.awt.CardLayout
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Editor for [CudaGdbRunConfiguration].
 *
 * Keeps the same fields as the existing cuda-gdb actions so a saved run configuration is a
 * first-class, rerunnable form of those flows (terminal backend, IC-232 compatible).
 */
internal class CudaGdbSettingsEditor(private val project: Project) : SettingsEditor<CudaGdbRunConfiguration>() {

    private val modeBox = JComboBox(arrayOf("Launch executable", "Attach to PID"))
    private val executableField = TextFieldWithBrowseButton()
    private val programArgumentsField = JBTextField()
    private val workingDirectoryField = TextFieldWithBrowseButton()
    private val pidField = JBTextField()
    private val selectProcessButton = JButton("Select process…")
    private val gdbField = TextFieldWithBrowseButton()
    private val extraArgumentsField = JBTextField()
    private val quietBox = JBCheckBox("Quiet startup (-q), attach")
    private val breakOnLaunchBox = JBCheckBox("Break at kernel launch")
    private val breakOnErrorBox = JBCheckBox("Stop on CUDA API errors")
    private val noPaginationBox = JBCheckBox("Disable pagination")
    private val runOnStartBox = JBCheckBox("Run immediately after setup (launch only)")
    private val presetPreview = JBLabel()
    private val cardPanel = JPanel(CardLayout())

    init {
        val exeDescriptor = FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
            .withTitle("Select CUDA Executable to Debug")
        executableField.addBrowseFolderListener("Select CUDA Executable to Debug", null, project, exeDescriptor)

        val dirDescriptor = FileChooserDescriptorFactory.createSingleFolderDescriptor()
            .withTitle("Select Working Directory")
        workingDirectoryField.addBrowseFolderListener("Select Working Directory", null, project, dirDescriptor)

        val gdbDescriptor = FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
            .withTitle("Select cuda-gdb Executable")
        gdbField.addBrowseFolderListener("Select cuda-gdb Executable", null, project, gdbDescriptor)
        gdbField.toolTipText = "Empty = resolve cuda-gdb from the active toolchain / PATH"

        pidField.emptyText.text = "e.g. 12345"
        extraArgumentsField.emptyText.text = "Optional flags, e.g. -q -nx"

        val launchPanel = FormBuilder.createFormBuilder()
            .addLabeledComponent("Executable:", executableField)
            .addLabeledComponent("Program arguments:", programArgumentsField)
            .addLabeledComponent("Working directory:", workingDirectoryField)
            .panel
        selectProcessButton.toolTipText = "List CUDA processes on the active toolchain and fill the PID"
        selectProcessButton.addActionListener { chooseAttachProcess() }
        val pidPanel = JPanel(BorderLayout(4, 0)).apply {
            add(pidField, BorderLayout.CENTER)
            add(selectProcessButton, BorderLayout.EAST)
        }
        val attachPanel = FormBuilder.createFormBuilder()
            .addLabeledComponent("PID:", pidPanel)
            .panel
        cardPanel.add(launchPanel, MODE_LAUNCH)
        cardPanel.add(attachPanel, MODE_ATTACH)

        modeBox.addActionListener { updateMode() }
        listOf(breakOnLaunchBox, breakOnErrorBox, noPaginationBox, runOnStartBox)
            .forEach { it.addItemListener { refreshPreview() } }
        refreshPreview()
        updateMode()
    }

    override fun resetEditorFrom(configuration: CudaGdbRunConfiguration) {
        val spec = configuration.toSpec()
        modeBox.selectedIndex = if (spec.mode == CudaGdbRunMode.ATTACH) 1 else 0
        executableField.text = spec.executable
        programArgumentsField.text = spec.programArguments
        workingDirectoryField.text = spec.workingDirectory
        pidField.text = spec.pid
        gdbField.text = spec.gdbPath
        extraArgumentsField.text = spec.extraArguments
        quietBox.isSelected = spec.quiet
        breakOnLaunchBox.isSelected = spec.presets.breakOnLaunch
        breakOnErrorBox.isSelected = spec.presets.breakOnError
        noPaginationBox.isSelected = spec.presets.noPagination
        runOnStartBox.isSelected = spec.presets.runOnStart
        refreshPreview()
        updateMode()
    }

    override fun applyEditorTo(configuration: CudaGdbRunConfiguration) {
        configuration.loadFromSpec(
            CudaGdbRunSpec(
                mode = if (modeBox.selectedIndex == 1) CudaGdbRunMode.ATTACH else CudaGdbRunMode.LAUNCH,
                executable = executableField.text.trim(),
                programArguments = programArgumentsField.text.trim(),
                workingDirectory = workingDirectoryField.text.trim(),
                pid = pidField.text.trim(),
                gdbPath = gdbField.text.trim(),
                extraArguments = extraArgumentsField.text.trim(),
                quiet = quietBox.isSelected,
                presets = CudaGdbStartupPresets(
                    breakOnLaunch = breakOnLaunchBox.isSelected,
                    breakOnError = breakOnErrorBox.isSelected,
                    noPagination = noPaginationBox.isSelected,
                    runOnStart = runOnStartBox.isSelected
                )
            )
        )
    }

    override fun createEditor(): JComponent = FormBuilder.createFormBuilder()
        .addLabeledComponent("Mode:", modeBox)
        .addComponent(cardPanel)
        .addLabeledComponent("cuda-gdb (empty = PATH):", gdbField)
        .addLabeledComponent("Extra cuda-gdb arguments:", extraArgumentsField)
        .addComponent(quietBox)
        .addComponent(JBLabel("Startup presets:"))
        .addComponent(breakOnLaunchBox)
        .addComponent(breakOnErrorBox)
        .addComponent(noPaginationBox)
        .addComponent(runOnStartBox)
        .addComponent(presetPreview)
        .addComponent(
            JBLabel(
                "<html>Terminal-backed cuda-gdb session (IC-compatible fallback). " +
                    "Existing tool-window actions remain available.</html>"
            )
        )
        .panel

    private fun updateMode() {
        val attach = modeBox.selectedIndex == 1
        (cardPanel.layout as CardLayout).show(cardPanel, if (attach) MODE_ATTACH else MODE_LAUNCH)
        runOnStartBox.isEnabled = !attach
        quietBox.isEnabled = attach
        refreshPreview()
    }

    /**
     * Discovery starts processes (`ps`, `nvidia-smi`) and may open SSH, so it runs in a background
     * task; the picker dialog is created back on the EDT in [onSuccess].
     */
    private fun chooseAttachProcess() {
        val resolved = runCatching { ToolchainResolver.resolve(project) }.getOrNull()
        if (resolved == null) {
            Messages.showErrorDialog(
                project,
                "Select a toolchain in Settings | Tools | GPU Dev Accelerator first.",
                PICKER_TITLE
            )
            return
        }
        object : Task.Backgroundable(project, "Listing GPU processes", true) {
            private var outcome: CudaGdbProcessDiscovery.Result? = null

            override fun run(indicator: ProgressIndicator) {
                outcome = CudaGdbProcessDiscovery.discover(resolved)
            }

            override fun onSuccess() {
                showProcessPicker(outcome ?: return)
            }
        }.queue()
    }

    private fun showProcessPicker(result: CudaGdbProcessDiscovery.Result) {
        if (project.isDisposed) return
        when (result) {
            is CudaGdbProcessDiscovery.Result.Failure ->
                Messages.showErrorDialog(project, result.message, PICKER_TITLE)

            is CudaGdbProcessDiscovery.Result.Ready -> {
                val dialog = CudaGdbProcessPickerDialog(project, result.snapshot)
                if (!dialog.showAndGet()) return
                val process = dialog.selectedProcess ?: return
                pidField.text = process.pid.toString()
                pidField.requestFocusInWindow()
            }
        }
    }

    private fun refreshPreview() {
        val presets = CudaGdbStartupPresets(
            breakOnLaunch = breakOnLaunchBox.isSelected,
            breakOnError = breakOnErrorBox.isSelected,
            noPagination = noPaginationBox.isSelected,
            runOnStart = runOnStartBox.isSelected
        )
        val attach = modeBox.selectedIndex == 1
        val rendered = presets.display(includeRun = !attach)
        presetPreview.text = if (rendered.isEmpty()) {
            "No startup presets"
        } else {
            "Adds: $rendered"
        }
    }

    private companion object {
        const val MODE_LAUNCH = "launch"
        const val MODE_ATTACH = "attach"
        const val PICKER_TITLE = "Select GPU Process"
    }
}
