/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import com.intellij.util.execution.ParametersListUtil

/**
 * Builds the cuda-gdb command line for an interactive debug session.
 *
 * cuda-gdb forwards everything after `--args` to the inferior, so debugger flags must come first.
 * That includes the opt-in startup presets ([CudaGdbStartupPresets]): they expand to `-ex` pairs
 * after the user's extra arguments and before `--args`, and an empty preset set adds nothing, so
 * the default command line is byte-for-byte what it was without presets.
 */
internal object CudaGdbCommandBuilder {

    fun build(
        gdb: String,
        extraArguments: String,
        executable: String,
        programArguments: String,
        presets: CudaGdbStartupPresets = CudaGdbStartupPresets.NONE
    ): List<String> =
        build(gdb, extraArguments, executable, parse(programArguments), presets)

    /**
     * Same layout with the program arguments already tokenized, so a caller can rewrite path-like
     * tokens (remote path mapping) without re-parsing a user string.
     */
    fun build(
        gdb: String,
        extraArguments: String,
        executable: String,
        programArguments: List<String>,
        presets: CudaGdbStartupPresets = CudaGdbStartupPresets.NONE
    ): List<String> =
        buildList {
            add(gdb)
            addAll(parse(extraArguments))
            addAll(presets.render())
            add("--args")
            add(executable)
            addAll(programArguments)
        }

    /** Splits a raw user-entered argument string; exposed for mapping-aware callers. */
    fun parse(raw: String): List<String> =
        if (raw.isBlank()) emptyList() else ParametersListUtil.parse(raw).filter { it.isNotBlank() }
}
