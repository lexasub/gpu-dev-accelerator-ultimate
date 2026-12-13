/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

/**
 * Pure, IDE-free model of the cuda-gdb DAP adapter invocation and DAP request arguments.
 *
 * This is intentionally free of LSP4IJ/IntelliJ imports so it can compile before the optional
 * LSP4IJ dependency is wired. The LSP4IJ factory/descriptor (see
 * `src/main/resources/dap/lsp4ij-integration-notes.md`) should delegate to this model when the
 * dependency is added.
 *
 * Adapter shape (stdio DAP):
 * `python3 <cuda_gdb_dap_adapter.py> --gdb <cuda-gdb-path> [--interpreter mi2]`
 */
data class CudaGdbDapLaunchConfig(
    val adapterScript: String,
    val gdbPath: String = "cuda-gdb",
    val pythonCommand: String = "python3",
    val miInterpreter: String = "mi2"
) {

    init {
        require(adapterScript.isNotBlank()) { "adapterScript must not be blank" }
        require(gdbPath.isNotBlank()) { "gdbPath must not be blank" }
        require(pythonCommand.isNotBlank()) { "pythonCommand must not be blank" }
        require(miInterpreter.isNotBlank()) { "miInterpreter must not be blank" }
    }

    /** Command line that starts the stdio DAP adapter process. */
    fun adapterCommand(): List<String> = listOf(
        pythonCommand,
        adapterScript,
        "--gdb",
        gdbPath,
        "--interpreter",
        miInterpreter
    )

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
}
