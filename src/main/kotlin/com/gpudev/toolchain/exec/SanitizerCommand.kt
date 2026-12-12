/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import java.io.File

/**
 * One compute-sanitizer tool, i.e. the value of `--tool`.
 *
 * compute-sanitizer ships four tools; each one detects a different class of defect and prints a
 * different report. The [displayName] is used in the dialog and in the console summary so the
 * user always sees which report they are reading.
 */
enum class SanitizerCheck(
    val toolFlag: String,
    val displayName: String,
    val description: String
) {
    MEMCHECK(
        "memcheck",
        "Memcheck",
        "Out-of-bounds and misaligned accesses, device leaks, CUDA API errors"
    ),
    RACECHECK(
        "racecheck",
        "Racecheck",
        "Shared-memory data races (WAW / WAR / RAW hazards)"
    ),
    INITCHECK(
        "initcheck",
        "Initcheck",
        "Reads of uninitialized device global memory"
    ),
    SYNCHECK(
        "synccheck",
        "Synccheck",
        "Barrier divergence and invalid synchronization primitives"
    );

    override fun toString(): String = displayName
}

/**
 * Options for one compute-sanitizer invocation; grouped so [SanitizerCommand.build] stays short
 * and every combination is still unit-testable through named arguments.
 */
data class SanitizerOptions(
    val check: SanitizerCheck = SanitizerCheck.MEMCHECK,
    val programArguments: List<String> = emptyList(),
    val targetProcessesAll: Boolean = false,
    val printLimit: Int? = null
)

/**
 * Pure argument builder for a compute-sanitizer run, kept free of IDE types so every check type
 * and option combination is unit-testable.
 *
 * Supported flags:
 * - `--tool memcheck|racecheck|initcheck|synccheck` — compute-sanitizer 11.0+ and cuda-memcheck
 *   8.0–10.2 accept the same values. cuda-memcheck builds older than 8.0 only run memcheck; the
 *   tool then rejects the other values, which is surfaced as a normal failed run.
 * - `--target-processes all` — optional; without it compute-sanitizer defaults to `all` on current
 *   releases but cuda-memcheck defaults to the application process only, so the flag is stated
 *   explicitly when requested.
 * - `--print-limit N` — both tools stop printing after N errors; blank keeps the tool default (100).
 * - `--strip-paths no` — compute-sanitizer only; it prints bare file names by default, and the
 *   console can only turn absolute `path:line` frames into links. cuda-memcheck has no such option
 *   and already prints absolute paths, so the flag is added only for compute-sanitizer.
 */
object SanitizerCommand {

    fun build(
        tool: String,
        executable: String,
        options: SanitizerOptions = SanitizerOptions()
    ): List<String> = buildList {
        add(tool)
        add("--tool")
        add(options.check.toolFlag)
        if (isComputeSanitizer(tool)) {
            add("--strip-paths")
            add("no")
        }
        if (options.targetProcessesAll) {
            add("--target-processes")
            add("all")
        }
        if (options.printLimit != null && options.printLimit > 0) {
            add("--print-limit")
            add(options.printLimit.toString())
        }
        add(executable)
        addAll(options.programArguments)
    }

    /** True for the modern binary; the legacy [cuda-memcheck] fallback is recognized by name. */
    fun isComputeSanitizer(tool: String): Boolean =
        File(tool).name.startsWith("compute-sanitizer", ignoreCase = true)

    /** The legacy fallback selected by [com.gpudev.toolchain.GpuToolchain.sanitizer]. */
    fun isCudaMemcheck(tool: String): Boolean =
        File(tool).name.startsWith("cuda-memcheck", ignoreCase = true)
}
