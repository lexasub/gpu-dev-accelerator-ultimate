/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

/**
 * Pure, IDE-free model of the cuda-gdb DAP adapter invocation and DAP request arguments.
 *
 * This is intentionally free of LSP4IJ/IntelliJ imports so it can compile before the optional
 * LSP4IJ dependency is wired. The LSP4IJ factory/descriptor delegates to this model.
 *
 * Adapter shape (stdio DAP, matches `dap/cuda_gdb_dap_adapter.py`):
 * `python3 <cuda_gdb_dap_adapter.py> --cuda-gdb <cuda-gdb-path> [--gdb-arg <arg>]...`
 */
data class CudaGdbDapLaunchConfig(
    val adapterScript: String,
    val gdbPath: String = "cuda-gdb",
    val pythonCommand: String = "python3",
    val miInterpreter: String = "mi2",
    val extraGdbArgs: List<String> = emptyList()
) {

    init {
        require(adapterScript.isNotBlank()) { "adapterScript must not be blank" }
        require(gdbPath.isNotBlank()) { "gdbPath must not be blank" }
        require(pythonCommand.isNotBlank()) { "pythonCommand must not be blank" }
        require(miInterpreter.isNotBlank()) { "miInterpreter must not be blank" }
    }

    /** Command line that starts the stdio DAP adapter process. */
    fun adapterCommand(): List<String> = buildList {
        add(pythonCommand)
        add(adapterScript)
        add("--cuda-gdb")
        add(gdbPath)
        for (arg in extraGdbArgs) {
            if (arg.isNotBlank()) {
                add("--gdb-arg")
                add(arg)
            }
        }
    }

    /**
     * DAP `launch` request arguments for the cuda-gdb adapter.
     *
     * @param program absolute/remote-resolved executable path to debug.
     * @param args program arguments, already tokenized.
     * @param cwd working directory; omitted when null or blank.
     * @param env extra environment variables; omitted when empty.
     * @param stopOnEntry when true, requests an initial stop before user code.
     */
    fun launchArguments(
        program: String,
        args: List<String> = emptyList(),
        cwd: String? = null,
        env: Map<String, String> = emptyMap(),
        stopOnEntry: Boolean = false
    ): Map<String, Any> {
        require(program.isNotBlank()) { "program must not be blank" }
        val result = linkedMapOf<String, Any>(
            "program" to program,
            "args" to args.toList()
        )
        val effectiveCwd = cwd?.trim()?.takeIf { it.isNotEmpty() }
        if (effectiveCwd != null) {
            result["cwd"] = effectiveCwd
        }
        if (env.isNotEmpty()) {
            result["env"] = env.toSortedMap()
        }
        if (stopOnEntry) {
            result["stopOnEntry"] = true
        }
        return result
    }

    /**
     * DAP `attach` request arguments for the cuda-gdb adapter.
     *
     * @param pid process id to attach to; must be positive.
     */
    fun attachArguments(pid: Int): Map<String, Any> {
        require(pid > 0) { "pid must be positive" }
        return mapOf("pid" to pid)
    }

    /**
     * Safe attach arguments for UI-driven flows where the pid may be missing.
     *
     * When [pid] is absent or non-positive, returns a placeholder (`pid=0`) so the adapter can
     * reject the request with a clear DAP error instead of crashing the descriptor.
     */
    fun attachArgumentsOrPlaceholder(pid: Int?): Map<String, Any> {
        val normalized = pid?.takeIf { it > 0 } ?: 0
        return mapOf("pid" to normalized)
    }
}
