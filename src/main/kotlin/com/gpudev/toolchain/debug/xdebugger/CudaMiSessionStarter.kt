/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.debug.runconfig.CudaGdbRunSpec
import com.intellij.openapi.project.Project

/**
 * Resolves a `CUDA GDB` run configuration into a concrete MI launch plan.
 *
 * Reuses [CudaGdbRunSpec.resolve] so local launch/attach and the plugin SSH shared-filesystem
 * backend produce exactly the same executable, arguments and working directory as the terminal
 * session. Only the MI interpreter flag is added by [CudaMiLaunchPlanner].
 */
internal object CudaMiSessionStarter {

    fun plan(project: Project, spec: CudaGdbRunSpec): CudaMiLaunchPlan {
        val resolved = ToolchainResolver.resolve(project)
        val gdb = if (spec.gdbPath.isNotBlank()) null else GpuToolchain.cudaGdb(project)
        return when (val resolution = spec.resolve(resolved, gdb)) {
            is CudaGdbRunSpec.Resolution.Failure -> CudaMiLaunchPlan.Failure(resolution.message)
            is CudaGdbRunSpec.Resolution.Ready -> CudaMiLaunchPlanner.plan(resolution.request)
        }
    }
}
