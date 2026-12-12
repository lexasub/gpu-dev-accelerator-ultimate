/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.runconfig

import com.gpudev.toolchain.debug.CudaGdbAttachCommand
import com.gpudev.toolchain.debug.CudaGdbStartupPresets
import com.intellij.execution.Executor
import com.intellij.execution.configurations.CommandLineState
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import java.io.File

/**
 * IDE run configuration for an interactive cuda-gdb session.
 *
 * This gives CUDA debugging a proper Run/Debug-configuration entry (saved, rerunnable, selectable
 * from the run widget) while staying compatible with IC 232. Execution is terminal-backed via
 * [CudaGdbCommandLineState] (PTY process in the Run console) and reuses the same command builders
 * as the existing tool-window actions.
 *
 * DAP extension point: this configuration intentionally stores only a debugger-agnostic spec. When
 * a real DAP/MI debugger integration becomes feasible on the target platform, a dedicated
 * ProgramRunner/Debugger can resolve [toSpec] into a DAP adapter command without changing the
 * persisted model or the terminal fallback.
 */
class CudaGdbRunConfiguration(
    project: Project,
    factory: ConfigurationFactory,
    name: String
) : RunConfigurationBase<CudaGdbRunConfigurationOptions>(project, factory, name) {

    override fun getOptions(): CudaGdbRunConfigurationOptions =
        super.getOptions() as CudaGdbRunConfigurationOptions

    override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> =
        CudaGdbSettingsEditor(project)

    override fun getState(executor: Executor, environment: ExecutionEnvironment): CommandLineState =
        CudaGdbCommandLineState(environment, project, toSpec())

    override fun checkConfiguration() {
        val spec = toSpec()
        when (spec.mode) {
            CudaGdbRunMode.LAUNCH -> {
                val exe = spec.executable.trim()
                if (exe.isEmpty()) throw RuntimeConfigurationError("Choose the CUDA executable to debug")
                // Local existence is best-effort; remote paths are validated at launch.
            }
            CudaGdbRunMode.ATTACH -> {
                val err = CudaGdbAttachCommand.validationError(spec.pid)
                if (err != null) throw RuntimeConfigurationError(err)
            }
        }
    }

    internal fun toSpec(): CudaGdbRunSpec = CudaGdbRunSpec(
        mode = runCatching { CudaGdbRunMode.valueOf(options.mode.orEmpty()) }.getOrDefault(CudaGdbRunMode.LAUNCH),
        executable = options.executable.orEmpty(),
        programArguments = options.programArguments.orEmpty(),
        workingDirectory = options.workingDirectory.orEmpty(),
        pid = options.pid.orEmpty(),
        gdbPath = options.gdbPath.orEmpty(),
        extraArguments = options.extraArguments.orEmpty(),
        quiet = options.quiet,
        presets = CudaGdbStartupPresets(
            breakOnLaunch = options.breakOnLaunch,
            breakOnError = options.breakOnError,
            noPagination = options.noPagination,
            runOnStart = options.runOnStart
        )
    )

    internal fun loadFromSpec(spec: CudaGdbRunSpec) {
        options.mode = spec.mode.name
        options.executable = spec.executable
        options.programArguments = spec.programArguments
        options.workingDirectory = spec.workingDirectory
        options.pid = spec.pid
        options.gdbPath = spec.gdbPath
        options.extraArguments = spec.extraArguments
        options.quiet = spec.quiet
        options.breakOnLaunch = spec.presets.breakOnLaunch
        options.breakOnError = spec.presets.breakOnError
        options.noPagination = spec.presets.noPagination
        options.runOnStart = spec.presets.runOnStart
    }

    /** Suggested name when created from context. */
    fun suggestedName(): String = when (toSpec().mode) {
        CudaGdbRunMode.ATTACH -> {
            val pid = toSpec().pid.trim()
            if (pid.isEmpty()) "CUDA GDB Attach" else "CUDA GDB Attach ($pid)"
        }
        CudaGdbRunMode.LAUNCH -> {
            val exe = toSpec().executable.trim()
            if (exe.isEmpty()) "CUDA GDB" else "CUDA GDB ${File(exe).name}"
        }
    }
}
