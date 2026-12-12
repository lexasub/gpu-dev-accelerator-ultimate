/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import com.intellij.util.execution.ParametersListUtil

/**
 * Builds a CPU-side native debugger command line for launching a Vulkan/CPU executable.
 *
 * The shape is intentionally generic (gdb/lldb), not CUDA-specific: it launches the inferior
 * under a host debugger so the CPU side of a Vulkan application can be debugged on NVIDIA or AMD
 * systems without requiring cuda-gdb or GPU shader stepping.
 *
 * GDB:  `gdb [extra] --args <exe> [program args...]`
 * LLDB: `lldb [extra] -- <exe> [program args...]`
 */
object NativeDebugCommandBuilder {

    fun build(
        kind: NativeDebuggerKind,
        debugger: String,
        extraArguments: String,
        executable: String,
        programArguments: String
    ): List<String> = build(kind, debugger, extraArguments, executable, parse(programArguments))

    fun build(
        kind: NativeDebuggerKind,
        debugger: String,
        extraArguments: String,
        executable: String,
        programArguments: List<String>
    ): List<String> = buildList {
        add(debugger)
        addAll(parse(extraArguments))
        add(separator(kind))
        add(executable)
        addAll(programArguments)
    }

    /** Separator between debugger options and the inferior specification. */
    fun separator(kind: NativeDebuggerKind): String = when (kind) {
        NativeDebuggerKind.GDB -> "--args"
        NativeDebuggerKind.LLDB -> "--"
    }

    /** Splits a raw user-entered argument string. */
    fun parse(raw: String): List<String> =
        if (raw.isBlank()) emptyList() else ParametersListUtil.parse(raw).filter { it.isNotBlank() }
}
