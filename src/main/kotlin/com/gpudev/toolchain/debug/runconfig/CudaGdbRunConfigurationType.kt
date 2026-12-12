/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.runconfig

import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationTypeBase
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NotNullLazyValue

/**
 * Run/Debug configuration type for interactive cuda-gdb sessions.
 *
 * This is the IDE-compatible launch entry point requested by the cuda-gdb UX: users get a real run
 * configuration (saved, rerunnable, selectable). Execution is terminal-backed on IC 232; the
 * existing "Debug with cuda-gdb"/"Attach cuda-gdb" actions remain as fallback/quick actions.
 */
class CudaGdbRunConfigurationType : ConfigurationTypeBase(
    ID,
    "CUDA GDB",
    "Interactive cuda-gdb session (terminal-backed, IC-compatible)",
    NotNullLazyValue.createValue { com.intellij.icons.AllIcons.Toolwindows.ToolWindowDebugger }
) {
    init {
        addFactory(object : ConfigurationFactory(this) {
            override fun getId(): String = ID

            override fun createTemplateConfiguration(project: Project): RunConfiguration =
                CudaGdbRunConfiguration(project, this, "CUDA GDB")

            override fun getOptionsClass() = CudaGdbRunConfigurationOptions::class.java
        })
    }

    companion object {
        const val ID: String = "GpuDevCudaGdbRunConfiguration"
    }
}
