/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.gpudev.toolchain.debug.runconfig.CudaGdbRunConfiguration
import com.intellij.execution.ExecutionException
import com.intellij.execution.RunManager
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.openapi.project.Project
import com.intellij.xdebugger.XDebugProcess
import com.intellij.xdebugger.XDebugProcessStarter
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XDebuggerManager

/**
 * Opens the same MI session in the platform Debug tool window.
 *
 * The tool window and the Debugger tab are two frontends over one protocol: the CUDA focus tree
 * stays the CUDA-specific view, while this one brings standard frames, breakpoints and source
 * navigation. Only one of them can own a cuda-gdb process at a time, so the caller stops the tool
 * window session first.
 */
internal object CudaXDebugLauncher {

    /** Starts a debug session for [configuration]; returns a user-facing error, or null. */
    fun start(project: Project, configuration: CudaGdbRunConfiguration): String? {
        val plan = when (val resolved = CudaMiSessionStarter.plan(project, configuration.toSpec())) {
            is CudaMiLaunchPlan.Failure -> return resolved.message
            is CudaMiLaunchPlan.Ready -> resolved
        }
        if (RunManager.getInstance(project).findSettings(configuration) == null) {
            return "The CUDA GDB configuration is not registered in the Run Manager"
        }
        val environment = ExecutionEnvironmentBuilder(project, DefaultDebugExecutor.getDebugExecutorInstance())
            .runProfile(configuration)
            .build()
        return try {
            XDebuggerManager.getInstance(project).startSessionAndShowTab(
                plan.title,
                object : XDebugProcessStarter() {
                    override fun start(session: XDebugSession): XDebugProcess =
                        CudaXDebugProcess(session, project, plan)
                },
                environment
            )
            null
        } catch (e: ExecutionException) {
            e.message ?: "Could not start the debugger session"
        }
    }
}
