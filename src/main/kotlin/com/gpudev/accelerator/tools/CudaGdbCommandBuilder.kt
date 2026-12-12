/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.tools

import com.intellij.util.execution.ParametersListUtil

/**
 * Builds the cuda-gdb command line for an interactive debug session.
 *
 * cuda-gdb forwards everything after `--args` to the inferior, so debugger flags must come first.
 */
internal object CudaGdbCommandBuilder {

    fun build(gdb: String, extraArguments: String, executable: String, programArguments: String): List<String> =
        buildList {
            add(gdb)
            addAll(parseArguments(extraArguments))
            add("--args")
            add(executable)
            addAll(parseArguments(programArguments))
        }

    private fun parseArguments(raw: String): List<String> =
        if (raw.isBlank()) emptyList() else ParametersListUtil.parse(raw).filter { it.isNotBlank() }
}
