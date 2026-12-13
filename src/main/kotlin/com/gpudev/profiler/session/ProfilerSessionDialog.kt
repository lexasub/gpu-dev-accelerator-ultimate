/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.vulkan.run.ExternalCommandForm
import com.gpudev.vulkan.run.ExternalCommandMemory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import java.io.File
import java.time.LocalDateTime
import javax.swing.JComponent

/**
 * Collects one profiling session: tool, program, arguments, working directory and profiler
 * options. The output directory is fixed below the project, so the produced report can be
 * imported by the existing report pipeline.
 */
class ProfilerSessionDialog(private val project: Project) : DialogWrapper(project) {

    private val timestamp = ProfilerSessionLayout.timestamp(LocalDateTime.now())
    private val form = ExternalCommandForm(
        project = project,
        memory = ExternalCommandMemory(project, MEMORY_PREFIX),
        defaultWorkingDirectory = project.basePath.orEmpty(),
        checkLocalFiles = !GpuToolchain.isRemote(project)
    )
    private val toolBox = ComboBox(ProfilerSessionTool.values())
    private val ncuSetBox = ComboBox(NcuSets.supported.toTypedArray())
    private val traceField = JBTextField("cuda")
    private val attachBox = JBCheckBox("Attach to an already running process")
    private val pidField = JBTextField()
    private val attachHint = JBLabel()
    private val outputLabel = JBLabel()

    init {
        title = "Profile from the IDE"
        ncuSetBox.selectedItem = NcuSets.BASIC
        traceField.emptyText.text = "cuda"
        traceField.toolTipText = "Comma-separated NSYS trace domains: " +
            NsysTrace.supported.sorted().joinToString() + " (default: cuda)"
        pidField.emptyText.text = "PID"
        pidField.toolTipText = "Process id to attach to; the executable and arguments are not used"
        toolBox.addActionListener { syncToolFields() }
        attachBox.addActionListener { syncToolFields() }
        syncToolFields()
        init()
    }

    val currentRequest: ProfilerSessionRequest
        get() {
            val command = form.read()
            val attach = attachBox.isSelected
            return ProfilerSessionRequest(
                tool = toolBox.selectedItem as? ProfilerSessionTool ?: ProfilerSessionTool.NCU,
                executable = if (attach) "" else command.executable,
                arguments = if (attach) emptyList() else command.arguments,
                workingDirectory = command.workingDirectory,
                outputDirectory = outputDirectory(),
                ncuSet = ncuSetBox.selectedItem as? String ?: NcuSets.BASIC,
                nsysTrace = NsysTrace.parse(traceField.text),
                attachPid = if (attach) pidField.text.trim().toIntOrNull() else null
            )
        }

    override fun doValidate(): ValidationInfo? {
        if (attachBox.isSelected) {
            val pid = pidField.text.trim().toIntOrNull()
            if (pid == null || pid <= 0) {
                return ValidationInfo("Enter the positive PID to attach to.", pidField)
            }
        } else {
            form.validate()?.let { return it }
        }
        val error = currentRequest.validationErrors().firstOrNull() ?: return null
        return ValidationInfo(error, offendingField(error))
    }

    override fun createCenterPanel(): JComponent {
        val builder = FormBuilder.createFormBuilder()
            .addComponent(
                JBLabel(
                    "<html><b>Profile a program with Nsight Compute or Nsight Systems.</b><br>" +
                        "Choose the profiler and the program to launch (not " +
                        "<code>ncu</code>/<code>nsys</code>), then press OK. The profiler runs in a " +
                        "Run tab and the report is imported automatically.</html>"
                )
            )
            .addVerticalGap(6)
        return form.addFields(builder)
            .addLabeledComponent("Profiler:", toolBox)
            .addLabeledComponent("NCU set:", ncuSetBox)
            .addLabeledComponent("NSYS trace domains:", traceField)
            .addComponent(attachBox)
            .addLabeledComponent("Attach PID:", pidField)
            .addComponent(attachHint)
            .addLabeledComponent("Output directory:", outputLabel)
            .addVerticalGap(6)
            .addComponent(
                JBLabel(
                    "<html>Output streams live into a Run tab; use its Stop button to cancel, and a " +
                        "stopped run is never imported. The report is imported automatically when the " +
                        "program exits.<br>Local and plugin SSH shared-filesystem profiles write straight " +
                        "into the project. CLion remote needs the deployment to sync <code>.gpudev</code> " +
                        "back to the project root; creating the run directory on the remote host is not " +
                        "automated.</html>"
                )
            )
            .panel
    }

    override fun doOKAction() {
        form.save()
        super.doOKAction()
    }

    private fun syncToolFields() {
        val tool = currentTool()
        val isNcu = tool == ProfilerSessionTool.NCU
        val attach = attachBox.isSelected
        ncuSetBox.isEnabled = isNcu
        traceField.isEnabled = !isNcu
        form.executableField.isEnabled = !attach
        form.argumentsField.isEnabled = !attach
        pidField.isEnabled = attach
        attachHint.text = hintFor(tool, attach)
        outputLabel.text = outputDirectory().absolutePath
    }

    private fun hintFor(tool: ProfilerSessionTool, attach: Boolean): String = when {
        !attach -> ""
        tool == ProfilerSessionTool.NSYS ->
            "<html>Nsight Systems 2026.3 has no CLI attach switch; the run checks the installed " +
                "CLI and stops with an explanation when attach is unavailable.</html>"
        else ->
            "<html>ncu attaches only to a target started with <code>ncu --mode=launch</code>; " +
                "the command is verified against the installed CLI before it runs.</html>"
    }

    private fun outputDirectory(): File =
        ProfilerSessionLayout.outputDirectory(projectRoot(), currentTool(), timestamp)

    private fun currentTool(): ProfilerSessionTool =
        toolBox.selectedItem as? ProfilerSessionTool ?: ProfilerSessionTool.NCU

    private fun projectRoot(): File = project.basePath?.let(::File) ?: File(".")

    private fun offendingField(error: String): JComponent = when {
        error.startsWith("Choose the executable") -> form.executableField
        error.startsWith("Attach PID") -> pidField
        error.startsWith("Unsupported Nsight Compute") -> ncuSetBox
        error.startsWith("Unsupported Nsight Systems") || error.startsWith("Choose at least one") -> traceField
        else -> outputLabel
    }

    private companion object {
        const val MEMORY_PREFIX = "gpudev.profileInIde"
    }
}
