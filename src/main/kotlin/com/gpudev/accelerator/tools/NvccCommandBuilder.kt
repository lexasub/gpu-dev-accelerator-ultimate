/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.tools

internal data class NvccCommandOptions(
    val gpuArch: String = "",
    val extraFlags: String = "",
    val includeDirectories: List<String> = emptyList(),
    /** Host-side debug info (`-g`). */
    val debugHost: Boolean = false,
    /** Device-side debug info (`-G`); forces `-O0` for device code. */
    val debugDevice: Boolean = false
)

/** Builds nvcc commands independently of whether paths are local or toolchain-mapped. */
internal object NvccCommandBuilder {

    fun compile(nvcc: String, source: String, output: String, options: NvccCommandOptions): List<String> =
        build(nvcc, listOf("-c", source), output, options)

    fun ptx(nvcc: String, source: String, output: String, options: NvccCommandOptions): List<String> =
        build(nvcc, listOf("-ptx", source), output, options) + LINE_INFO

    fun cubin(nvcc: String, source: String, output: String, options: NvccCommandOptions): List<String> =
        build(nvcc, listOf("-cubin", source), output, options) + LINE_INFO

    /** Links one or more CUDA sources into an executable that a debugger can load. */
    fun link(nvcc: String, sources: List<String>, output: String, options: NvccCommandOptions): List<String> =
        build(nvcc, sources, output, options)

    private fun build(
        nvcc: String,
        inputs: List<String>,
        output: String,
        options: NvccCommandOptions
    ): List<String> =
        buildList {
            add(nvcc)
            addAll(inputs)
            add("-o")
            add(output)
            addOptions(options)
        }

    private fun MutableList<String>.addOptions(options: NvccCommandOptions) {
        options.includeDirectories.forEach { directory ->
            add("-I")
            add(directory)
        }
        if (options.gpuArch.isNotBlank()) add("-arch=${options.gpuArch}")
        if (options.debugHost) add("-g")
        if (options.debugDevice) add("-G")
        if (options.extraFlags.isNotBlank()) addAll(options.extraFlags.split(Regex("\\s+")))
    }

    private const val LINE_INFO = "-lineinfo"
}
