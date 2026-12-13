/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap.lsp4ij

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.debug.dap.CudaGdbDapLaunchConfig
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.configurations.RunConfigurationOptions
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.redhat.devtools.lsp4ij.dap.DebugMode
import com.redhat.devtools.lsp4ij.dap.configurations.options.FileOptionConfigurable
import com.redhat.devtools.lsp4ij.dap.configurations.options.WorkingDirectoryConfigurable
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory
import com.redhat.devtools.lsp4ij.dap.descriptors.ServerReadyConfig
import java.nio.file.Files
import java.nio.file.Path

/**
 * LSP4IJ DAP server factory for cuda-gdb.
 *
 * This is registered only when LSP4IJ is installed (optional dependency config-file). It launches
 * our stdio MI->DAP adapter, which in turn launches cuda-gdb.
 */
class CudaGdbDapServerFactory : DebugAdapterDescriptorFactory() {

    override fun isDebuggableFile(file: VirtualFile, project: Project): Boolean {
        val name = file.name
        return name.endsWith(".cu") || name.endsWith(".cuh") || name.endsWith(".cpp") ||
            name.endsWith(".c") || name.endsWith(".cxx")
    }

    override fun createDebugAdapterDescriptor(
        options: RunConfigurationOptions,
        environment: ExecutionEnvironment
    ): DebugAdapterDescriptor = CudaGdbDapDescriptor(options, environment, serverDefinition)
}

private class CudaGdbDapDescriptor(
    private val options: RunConfigurationOptions,
    private val environment: ExecutionEnvironment,
    serverDefinition: com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition?
) : DebugAdapterDescriptor(options, environment, serverDefinition) {

    override fun startServer(): ProcessHandler {
        val project = environment.project
        val gdb = GpuToolchain.cudaGdb(project) ?: "cuda-gdb"
        val script = extractAdapterScript()
        val config = CudaGdbDapLaunchConfig(adapterScript = script.toString(), gdbPath = gdb)
        val command = GeneralCommandLine(config.adapterCommand())
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
        return OSProcessHandler(command)
    }

    override fun getServerReadyConfig(debugMode: DebugMode): ServerReadyConfig {
        // stdio transport: adapter speaks DAP over stdin/stdout immediately.
        return ServerReadyConfig(0)
    }

    override fun getDapParameters(): MutableMap<String, Any> {
        val file = (options as? FileOptionConfigurable)?.file ?: ""
        val cwd = (options as? WorkingDirectoryConfigurable)?.workingDirectory
        val config = CudaGdbDapLaunchConfig(adapterScript = "cuda_gdb_dap_adapter.py")
        val result = when (getDebugMode()) {
            DebugMode.ATTACH -> config.attachArguments(0)
            else -> config.launchArguments(program = file, cwd = cwd)
        }
        return LinkedHashMap(result)
    }

    override fun getDebugMode(): DebugMode = DebugMode.LAUNCH

    override fun getFileType(): com.intellij.openapi.fileTypes.FileType? = null

    private fun extractAdapterScript(): Path {
        val dir = Files.createTempDirectory("gpudev-cuda-gdb-dap")
        val target = dir.resolve("cuda_gdb_dap_adapter.py")
        val resource = CudaGdbDapServerFactory::class.java.getResourceAsStream("/dap/cuda_gdb_dap_adapter.py")
            ?: error("Missing /dap/cuda_gdb_dap_adapter.py resource")
        resource.use { input -> Files.copy(input, target) }
        target.toFile().setExecutable(true)
        return target
    }
}
