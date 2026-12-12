/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import com.gpudev.toolchain.settings.ToolchainProfile

/**
 * Opt-in cuda-gdb startup commands, persisted per [ToolchainProfile].
 *
 * Each selected preset becomes an `-ex <command>` pair in front of the inferior specification, so
 * the command line keeps the documented cuda-gdb shape `cuda-gdb [flags] [-ex ...] --args <exe>`.
 * The order is fixed (pagination, launch break, error stop, run): `set pagination off` first keeps
 * the setup output from paging, and `run` must be the last command because it starts the inferior.
 *
 * `-ex` is executed after any `-ex`/`-x` the user typed in "Extra cuda-gdb arguments", which is
 * also where `-q` lives; presets therefore never reorder or split the user's own flags.
 */
internal data class CudaGdbStartupPresets(
    val breakOnLaunch: Boolean = false,
    val breakOnError: Boolean = false,
    val noPagination: Boolean = false,
    val runOnStart: Boolean = false
) {

    /** True when no preset is selected, i.e. the rendered argument list is empty. */
    val isEmpty: Boolean
        get() = !breakOnLaunch && !breakOnError && !noPagination && !runOnStart

    /**
     * Ordered `-ex`/command pairs.
     *
     * [includeRun] is `false` for an attach session: it has no `--args` and must not restart the
     * process it just attached to, so `run` is dropped while the setup commands stay meaningful
     * (they apply to the next kernel launch and to subsequent CUDA calls).
     */
    fun render(includeRun: Boolean = true): List<String> = buildList {
        if (noPagination) addEx(PAGINATION_OFF)
        if (breakOnLaunch) addEx(BREAK_ON_LAUNCH)
        if (breakOnError) addEx(BREAK_ON_ERROR)
        if (includeRun && runOnStart) addEx(RUN)
    }

    /** Same presets without [runOnStart], for dialogs and builders that have no inferior to run. */
    fun forAttach(): CudaGdbStartupPresets = copy(runOnStart = false)

    /** Human-readable rendering for the dialog preview, e.g. `-ex "set pagination off" -ex "run"`. */
    fun display(includeRun: Boolean = true): String =
        render(includeRun).chunked(2).joinToString(" ") { (flag, command) -> """$flag "$command"""" }

    private fun MutableList<String>.addEx(command: String) {
        add(EX)
        add(command)
    }

    companion object {
        val NONE = CudaGdbStartupPresets()

        /** cuda-gdb `-ex` flag; one command per occurrence. */
        const val EX = "-ex"

        /** From the cuda-gdb manual, "Kernel Entry Breakpoints". */
        const val BREAK_ON_LAUNCH = "set cuda break_on_launch application"

        /**
         * From the cuda-gdb manual, "Checking API Errors": `stop` halts on a fatal driver/runtime
         * API error (`stop_all` would also stop on non-fatal ones and is deliberately not used).
         */
        const val BREAK_ON_ERROR = "set cuda api_failures stop"

        /** Standard GDB setting inherited by cuda-gdb. */
        const val PAGINATION_OFF = "set pagination off"

        const val RUN = "run"

        /** Reads the flags persisted on [profile]. */
        fun of(profile: ToolchainProfile): CudaGdbStartupPresets = CudaGdbStartupPresets(
            breakOnLaunch = profile.gdbBreakOnLaunch,
            breakOnError = profile.gdbBreakOnError,
            noPagination = profile.gdbNoPagination,
            runOnStart = profile.gdbRunOnStart
        )
    }
}
