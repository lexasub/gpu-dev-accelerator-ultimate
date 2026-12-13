/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import java.io.File

/** The profiler that runs the program and writes the report the IDE imports afterwards. */
enum class ProfilerSessionTool(val id: String, val label: String) {
    NCU("ncu", "Nsight Compute (ncu)"),
    NSYS("nsys", "Nsight Systems (nsys)")
}

/** NCU `--set` values accepted by the session dialog. */
object NcuSets {
    const val BASIC = "basic"
    const val FULL = "full"
    const val DETAILED = "detailed"

    val supported = listOf(BASIC, FULL, DETAILED)
}

/**
 * NSYS `--trace` domains. Only names documented by the Nsight Systems User Guide are accepted, so
 * a typo fails in the dialog instead of after a multi-minute profiling run.
 *
 * `none` is excluded because this action always needs at least one collector. `syscalls` is not a
 * `--trace` domain any more: current nsys documents `--syscall=<scope>` and ignores the old
 * `--trace=syscall`. `cudahwc` and `vpi` are likewise not documented domains; the current name for
 * CUDA hardware tracing is `cuda` (with `cuda-sw` as the software fallback).
 */
object NsysTrace {
    val supported: Set<String> = setOf(
        "cublas", "cublas-verbose", "cuda", "cuda-sw", "cudla", "cudla-verbose", "cudnn",
        "cusolver", "cusolver-verbose", "cusparse-verbose", "dx11", "dx11-annotations", "dx12",
        "dx12-annotations", "gds", "mpi", "nccl", "nvtx", "nvvideo", "openacc", "opengl",
        "opengl-annotations", "openmp", "openxr", "openxr-annotations", "oshmem", "osrt",
        "python-gil", "s3", "s3-verbose", "tegra-accelerators", "ucx", "vulkan",
        "vulkan-annotations", "wddm"
    )

    /** Parses the comma-separated dialog value into canonical, distinct, lower-case tokens. */
    fun parse(text: String): List<String> = text.split(',')
        .map(String::trim)
        .filter(String::isNotEmpty)
        .map { it.lowercase() }
        .distinct()

    fun unsupported(tokens: List<String>): List<String> = tokens.filter { it !in supported }
}

/**
 * One "profile from the IDE" run: what to launch, with which profiler options, and where the
 * report is written.
 *
 * [outputDirectory] is deliberately below the project root (`<project>/.gpudev/profiler/…`) so
 * the existing report importer's "report inside the mapped project root" rule holds and
 * shared-filesystem SSH profiles see the same path on both sides.
 */
data class ProfilerSessionRequest(
    val tool: ProfilerSessionTool,
    val executable: String,
    val arguments: List<String> = emptyList(),
    val workingDirectory: String? = null,
    val outputDirectory: File,
    val ncuSet: String = NcuSets.BASIC,
    val nsysTrace: List<String> = listOf("cuda")
) {
    /** The report file the importer will open. */
    val reportFile: File
        get() = when (tool) {
            ProfilerSessionTool.NCU -> File(outputDirectory, "profile.ncu-rep")
            ProfilerSessionTool.NSYS -> File(outputDirectory, "profile.nsys-rep")
        }

    /** NSYS writes `<prefix>.nsys-rep`; the prefix itself has no extension. */
    val nsysOutputPrefix: File
        get() = File(outputDirectory, "profile")

    fun nsysTraceText(): String = nsysTrace.joinToString(",")

    /** Human-readable validation messages; empty when the request can be executed. */
    fun validationErrors(): List<String> = buildList {
        if (executable.isBlank()) add("Choose the executable to profile.")
        when (tool) {
            ProfilerSessionTool.NCU -> if (ncuSet !in NcuSets.supported) {
                add("Unsupported Nsight Compute set '$ncuSet'. Use ${NcuSets.supported.joinToString()}.")
            }
            ProfilerSessionTool.NSYS -> addAll(nsysTraceErrors())
        }
        if (outputDirectory.path.isBlank()) {
            add("Choose an output directory.")
        } else if (!outputDirectory.isAbsolute) {
            add("Output directory must be an absolute path: $outputDirectory.")
        }
    }

    private fun nsysTraceErrors(): List<String> {
        if (nsysTrace.isEmpty()) return listOf("Choose at least one Nsight Systems trace domain.")
        val unsupported = NsysTrace.unsupported(nsysTrace)
        if (unsupported.isEmpty()) return emptyList()
        return listOf(
            "Unsupported Nsight Systems trace domain(s): ${unsupported.joinToString()}. " +
                "Supported: ${NsysTrace.supported.sorted().joinToString()}."
        )
    }
}
