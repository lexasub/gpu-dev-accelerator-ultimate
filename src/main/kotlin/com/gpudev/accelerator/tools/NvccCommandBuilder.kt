/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.tools

import com.gpudev.accelerator.settings.NvccBuildPreset
import com.gpudev.accelerator.settings.ToolchainProfile

internal data class NvccCommandOptions(
    val gpuArch: String = "",
    /** Free-text escape hatch, appended after the preset flags so it can override them. */
    val extraFlags: String = "",
    val includeDirectories: List<String> = emptyList(),
    /** Flags contributed by the active profile's build preset. */
    val preset: NvccBuildPreset = NvccBuildPreset.DEFAULT,
    /**
     * Ask `ptxas` for its per-kernel resource report (`-Xptxas=-v`). Only compile/cubin emit it;
     * `-ptx` never runs `ptxas`, so PTX-only output stays untouched.
     */
    val ptxasVerbose: Boolean = false
) {
    companion object {
        /** Preset and escape-hatch flags of [profile]; call sites add their own include roots. */
        fun fromProfile(profile: ToolchainProfile): NvccCommandOptions = NvccCommandOptions(
            gpuArch = profile.gpuArch,
            extraFlags = profile.extraNvccFlags,
            preset = profile.buildPreset,
            ptxasVerbose = true
        )
    }
}

/**
 * Builds nvcc commands independently of whether paths are local or toolchain-mapped.
 *
 * The flag order is deterministic and, because nvcc honours the last occurrence of an option,
 * is also the override order:
 * 1. `-I <dir>` include directories supplied by the call site,
 * 2. the preset flags ([NvccBuildPreset.nvccFlags]),
 * 3. the profile's free-text extra flags (escape hatch, overrides the preset),
 * 4. `-arch=<value>`,
 * 5. `-o <output>`,
 * 6. flags owned by the concrete command (`-lineinfo` for PTX/cubin, `-Xptxas=-v` for
 *    compile/cubin when [NvccCommandOptions.ptxasVerbose] is set), skipped when an earlier
 *    flag already added them.
 *
 * Preset flags that the extra flags repeat verbatim are emitted once, and `-lineinfo` never
 * appears twice, so the PROFILE preset can coexist with the PTX/SASS commands that always
 * request line info. DEBUG (`-G`) is not special-cased: its debug PTX/cubin stays valid, it is
 * simply unoptimised as nvcc documents for `--device-debug`.
 */
internal object NvccCommandBuilder {

    fun compile(nvcc: String, source: String, output: String, options: NvccCommandOptions): List<String> =
        build(nvcc, listOf("-c", source), output, options, resourceUsageFlags(options))

    fun ptx(nvcc: String, source: String, output: String, options: NvccCommandOptions): List<String> =
        build(nvcc, listOf("-ptx", source), output, options, listOf(LINE_INFO))

    fun cubin(nvcc: String, source: String, output: String, options: NvccCommandOptions): List<String> =
        build(nvcc, listOf("-cubin", source), output, options, listOf(LINE_INFO) + resourceUsageFlags(options))

    /** Links one or more CUDA sources into an executable that a debugger can load. */
    fun link(nvcc: String, sources: List<String>, output: String, options: NvccCommandOptions): List<String> =
        build(nvcc, sources, output, options)

    private fun build(
        nvcc: String,
        inputs: List<String>,
        output: String,
        options: NvccCommandOptions,
        commandFlags: List<String> = emptyList()
    ): List<String> {
        val extraFlags = options.extraFlags.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        val flags = buildList {
            options.includeDirectories.forEach { directory ->
                add("-I")
                add(directory)
            }
            addAll(options.preset.nvccFlags.filterNot { it in extraFlags })
            addAll(extraFlags)
            if (options.gpuArch.isNotBlank()) add("-arch=${options.gpuArch}")
            add("-o")
            add(output)
            addAll(commandFlags.filterNot { flag -> flag in this })
        }
        return listOf(nvcc) + inputs + flags.withSingleLineInfo()
    }

    /** Keeps the first `-lineinfo` only: the preset, the extra flags or the command may add one. */
    private fun List<String>.withSingleLineInfo(): List<String> {
        val first = indexOf(LINE_INFO)
        if (first < 0) return this
        return filterIndexed { index, flag -> flag != LINE_INFO || index == first }
    }

    private fun resourceUsageFlags(options: NvccCommandOptions): List<String> =
        if (options.ptxasVerbose) listOf(PTXAS_VERBOSE) else emptyList()

    private val WHITESPACE = Regex("\\s+")
    private const val LINE_INFO = "-lineinfo"
    private const val PTXAS_VERBOSE = "-Xptxas=-v"
}
