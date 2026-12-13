/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.vulkan.debug

import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.debug.CudaGdbSession
import com.gpudev.toolchain.exec.asLaunchTarget
import com.gpudev.hostkit.debug.NativeDebugSpec
import com.gpudev.hostkit.debug.NativeDebuggerKind
import com.gpudev.ui.console.GpuConsoleService
import com.gpudev.hostkit.ui.ExternalCommandForm
import com.gpudev.hostkit.ui.ExternalCommandMemory
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import javax.swing.JComponent

/**
 * Launches a Vulkan application under a CPU-side debugger (gdb/lldb).
 *
 * This is intentionally NVIDIA/AMD-neutral and debugs the application's CPU code (API calls,
 * synchronization, resource lifetime, validation-driven repros). It does not provide GPU shader
 * stepping; use external GPU tools (RenderDoc, Nsight Graphics, AMD RGP) for that workflow.
 */
class VulkanDebugAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val dialog = VulkanDebugDialog(project)
        if (!dialog.showAndGet()) return
        val spec = dialog.spec()
        dialog.save()

        val resolved = ToolchainResolver.resolve(project)
        when (val resolution = spec.resolve(resolved.asLaunchTarget())) {
            is NativeDebugSpec.Resolution.Failure -> {
                Messages.showErrorDialog(project, resolution.message, "Debug Vulkan Application")
            }

            is NativeDebugSpec.Resolution.Ready -> {
                GpuConsoleService.getInstance(project).print(
                    "Vulkan debug (${spec.kind.displayName})",
                    "Launching ${resolution.commandDisplay}"
                )
                val error = CudaGdbSession.launch(project, resolution.request)
                if (error != null) {
                    Messages.showErrorDialog(project, error, "Debug Vulkan Application")
                }
            }
        }
    }

    private class VulkanDebugDialog(private val project: Project) : DialogWrapper(project) {
        private val memory = ExternalCommandMemory(project, MEMORY_PREFIX)
        private val form = ExternalCommandForm(
            project = project,
            memory = memory,
            defaultWorkingDirectory = project.basePath.orEmpty(),
            checkLocalFiles = false // remote/shared-fs paths may not be local
        )
        private val debuggerKindBox = ComboBox(NativeDebuggerKind.values())
        private val debuggerPathField = JBTextField()
        private val extraArgsField = JBTextField()

        init {
            title = "Debug Vulkan Application (CPU-side)"
            val props = PropertiesComponent.getInstance(project)
            val kind = NativeDebuggerKind.fromName(props.getValue(KEY_KIND)) ?: NativeDebuggerKind.preferred()
            debuggerKindBox.selectedItem = kind
            debuggerPathField.text = props.getValue(KEY_DEBUGGER_PATH).orEmpty()
            debuggerPathField.emptyText.text = "Auto-detect from PATH (${kind.executableName})"
            extraArgsField.text = props.getValue(KEY_EXTRA_ARGS).orEmpty()
            extraArgsField.emptyText.text = "Extra debugger arguments (optional)"
            debuggerKindBox.addActionListener {
                val selected = debuggerKindBox.selectedItem as? NativeDebuggerKind ?: NativeDebuggerKind.preferred()
                debuggerPathField.emptyText.text = "Auto-detect from PATH (${selected.executableName})"
            }
            init()
        }

        fun spec(): NativeDebugSpec {
            val command = form.read()
            val kind = debuggerKindBox.selectedItem as? NativeDebuggerKind ?: NativeDebuggerKind.preferred()
            return NativeDebugSpec(
                kind = kind,
                debuggerPath = debuggerPathField.text.trim(),
                extraArguments = extraArgsField.text,
                executable = command.executable,
                programArguments = command.arguments,
                workingDirectory = command.workingDirectory.orEmpty()
            )
        }

        fun save() {
            form.save()
            val props = PropertiesComponent.getInstance(project)
            val kind = debuggerKindBox.selectedItem as? NativeDebuggerKind ?: NativeDebuggerKind.preferred()
            props.setValue(KEY_KIND, kind.name)
            props.setValue(KEY_DEBUGGER_PATH, debuggerPathField.text.trim())
            props.setValue(KEY_EXTRA_ARGS, extraArgsField.text)
        }

        override fun doValidate(): ValidationInfo? = form.validate()

        override fun createCenterPanel(): JComponent {
            val builder = form.addFields(FormBuilder.createFormBuilder())
                .addLabeledComponent("Debugger:", debuggerKindBox)
                .addLabeledComponent("Debugger path:", debuggerPathField)
                .addLabeledComponent("Debugger arguments:", extraArgsField)
                .addComponent(
                    JBLabel(
                        "<html>CPU-side debug only (gdb/lldb). For GPU shader/frame debugging use " +
                            "RenderDoc / Nsight Graphics / AMD RGP (external tools).</html>"
                    )
                )
            return builder.panel
        }

        private companion object {
            const val MEMORY_PREFIX = "gpudev.vulkan.debug"
            const val KEY_KIND = "gpudev.vulkan.debug.kind"
            const val KEY_DEBUGGER_PATH = "gpudev.vulkan.debug.debuggerPath"
            const val KEY_EXTRA_ARGS = "gpudev.vulkan.debug.extraArgs"
        }
    }
}
