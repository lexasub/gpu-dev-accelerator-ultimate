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
 * NSYS `--trace` domains accepted by the dialog.
 *
 * Nsight Systems moves domains between releases (for example `syscall` is a valid `--trace` value
 * in 2025.1, while 2026.x documents a separate `--syscall=<scope>` switch), so this is a superset
 * of the domains documented by the 2022.4-2026.x guides. Keeping the superset lets users of older
 * and newer toolkits pick their domain; an unknown domain still fails immediately when nsys
 * validates its own argv, not after a long profiling run. `none` is excluded because this action
 * always needs at least one collector.
 *
 * `syscalls` (plural) and `vpi` were never `--trace` domains: the former only appears as the
 * Linux seccomp/syscall-table name and the latter in no guide from 2022.4 onwards. `cudahwc` is
 * also not a domain; CUDA hardware tracing is selected with `cuda` (`cuda-sw` forces software).
 */
object NsysTrace {
    val supported: Set<String> = setOf(
        "cublas", "cublas-verbose", "cuda", "cuda-sw", "cudla", "cudla-verbose", "cudnn",
        "cusolver", "cusolver-verbose", "cusparse", "cusparse-verbose", "dx11",
        "dx11-annotations", "dx12", "dx12-annotations", "gds", "mpi", "nccl", "nvmedia", "nvtx",
        "nvvideo", "openacc", "opengl", "opengl-annotations", "openmp", "openxr",
        "openxr-annotations", "oshmem", "osrt", "python-gil", "s3", "s3-verbose", "syscall",
        "tegra-accelerators", "ucx", "vulkan", "vulkan-annotations", "wddm"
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
 * [attachPid] switches the run from "launch this program" to "attach to that already running
 * process": [executable] and [arguments] are then ignored. Attach is only offered where the
 * installed profiler CLI documents it; the action probes the CLI before running, because the
 * attach switch has changed between Nsight releases.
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
    val nsysTrace: List<String> = listOf("cuda"),
    val attachPid: Int? = null
) {
    /** True when the run attaches to an existing process instead of launching one. */
    val isAttach: Boolean get() = attachPid != null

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
        val pid = attachPid
        if (pid != null) {
            if (pid <= 0) add("Attach PID must be a positive process id.")
        } else if (executable.isBlank()) {
            add("Choose the executable to profile.")
        }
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
