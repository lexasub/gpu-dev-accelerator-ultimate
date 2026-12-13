/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

/**
 * Contract for the bundled cuda-gdb MI->DAP adapter.
 *
 * The adapter is a stdlib-only Python script shipped as a classpath resource. At runtime the host
 * extracts [RESOURCE_PATH] to a local file and launches it as a stdio DAP server (LSP4IJ/CLion DAP
 * profile). This object keeps the command shape and config keys pure/testable; it does not perform
 * IO or register IDE extensions.
 */
object CudaGdbDapAdapter {
    const val RESOURCE_PATH: String = "/dap/cuda_gdb_dap_adapter.py"
    const val SCRIPT_NAME: String = "cuda_gdb_dap_adapter.py"
    const val DEFAULT_PYTHON: String = "python3"
    const val DEFAULT_CUDA_GDB: String = "cuda-gdb"

    /** DAP launch/attach argument keys understood by the adapter. */
    object LaunchArgs {
        const val PROGRAM: String = "program"
        const val ARGS: String = "args"
        const val CWD: String = "cwd"
        const val STOP_ON_ENTRY: String = "stopOnEntry"
        const val CUDA_GDB_PATH: String = "cudaGdbPath"
        const val MI_DEBUGGER_PATH: String = "miDebuggerPath" // alias accepted by adapter
        const val SETUP_COMMANDS: String = "setupCommands"
        const val EXCEPTION_FILTERS: String = "exceptionFilters"
    }

    object AttachArgs {
        const val PROCESS_ID: String = "processId"
        const val PID: String = "pid" // alias accepted by adapter
        const val CUDA_GDB_PATH: String = "cudaGdbPath"
        const val MI_DEBUGGER_PATH: String = "miDebuggerPath" // alias accepted by adapter
    }

    /**
     * Builds the stdio adapter command line.
     *
     * @param scriptPath absolute path to the extracted adapter script
     * @param python python executable (default: python3)
     * @param cudaGdb cuda-gdb executable passed to the adapter (default: cuda-gdb)
     * @param extraGdbArgs extra args forwarded to cuda-gdb (each becomes a --gdb-arg)
     */
    fun buildCommand(
        scriptPath: String,
        python: String = DEFAULT_PYTHON,
        cudaGdb: String = DEFAULT_CUDA_GDB,
        extraGdbArgs: List<String> = emptyList()
    ): List<String> {
        require(scriptPath.isNotBlank()) { "adapter script path must not be blank" }
        val cmd = mutableListOf(python.ifBlank { DEFAULT_PYTHON }, scriptPath)
        val gdb = cudaGdb.ifBlank { DEFAULT_CUDA_GDB }
        cmd += listOf("--cuda-gdb", gdb)
        for (arg in extraGdbArgs) {
            if (arg.isNotBlank()) {
                cmd += listOf("--gdb-arg", arg)
            }
        }
        return cmd
    }

    /** Minimal launch-args template for documentation / UI wiring. */
    fun launchArgsTemplate(
        program: String,
        args: List<String> = emptyList(),
        cwd: String = "",
        stopOnEntry: Boolean = false,
        cudaGdbPath: String = DEFAULT_CUDA_GDB
    ): Map<String, Any> = buildMap {
        put(LaunchArgs.PROGRAM, program)
        if (args.isNotEmpty()) put(LaunchArgs.ARGS, args)
        if (cwd.isNotBlank()) put(LaunchArgs.CWD, cwd)
        if (stopOnEntry) put(LaunchArgs.STOP_ON_ENTRY, true)
        if (cudaGdbPath.isNotBlank()) put(LaunchArgs.CUDA_GDB_PATH, cudaGdbPath)
    }

    /** Minimal attach-args template for documentation / UI wiring. */
    fun attachArgsTemplate(
        processId: Int,
        cudaGdbPath: String = DEFAULT_CUDA_GDB
    ): Map<String, Any> = buildMap {
        put(AttachArgs.PROCESS_ID, processId)
        if (cudaGdbPath.isNotBlank()) put(AttachArgs.CUDA_GDB_PATH, cudaGdbPath)
    }
}
