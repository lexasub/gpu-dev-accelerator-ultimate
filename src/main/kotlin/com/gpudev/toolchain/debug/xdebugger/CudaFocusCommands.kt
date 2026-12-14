/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/** The cuda-gdb console commands the focus panel refreshes from, in pipeline order. */
internal enum class CudaInfoKind(val consoleCommand: String) {
    DEVICES("info cuda devices"),
    KERNELS("info cuda kernels"),
    BLOCKS("info cuda blocks"),
    WARPS("info cuda warps"),
    LANES("info cuda lanes"),
    THREADS("info cuda threads"),
    FOCUS("cuda device sm warp lane block thread")
}

/** Builds the cuda-gdb focus commands and their GDB/MI wrapper. */
internal object CudaFocusCommands {

    /** Harmless command that reports no error when the target is idle; used as a readiness probe. */
    const val LANGUAGE_PROBE = "-gdb-show language"

    const val STACK_FRAMES = "-stack-list-frames"
    const val FRAME_VARIABLES = "-stack-list-variables --simple-values"
    const val INFO_REGISTERS = "info registers"

    fun miConsole(command: String): String =
        "-interpreter-exec console \"${CudaMiText.escape(command)}\""

    fun kernelFocus(kernel: Int): String = "cuda kernel $kernel"

    fun blockFocus(block: CudaDim3): String = "cuda block ${block.tuple()}"

    fun threadFocus(thread: CudaDim3): String = "cuda thread ${thread.tuple()}"

    fun warpFocus(device: Int, sm: Int, warp: Int): String =
        "cuda device $device sm $sm warp $warp"

    fun laneFocus(device: Int, sm: Int, warp: Int, lane: Int): String =
        "cuda device $device sm $sm warp $warp lane $lane"

    fun selectFrame(level: Int): String = "-stack-select-frame $level"

    /** `-var-create - @ "<expr>"`; the expression is MI-quoted like the DAP adapter does. */
    fun varCreate(expression: String): String =
        "-var-create - @ \"${CudaMiText.escape(expression)}\""

    fun varListChildren(varObj: String): String =
        "-var-list-children --all-values \"${CudaMiText.escape(varObj)}\""

    /** `-data-evaluate-expression "<expr>"`; the expression is MI-quoted like [varCreate]. */
    fun evaluate(expression: String): String =
        "-data-evaluate-expression \"${CudaMiText.escape(expression)}\""

    /**
     * Picks the most specific legal focus switch for [path].
     *
     * cuda-gdb lets software and hardware coordinates be mixed, but a lane only exists on a warp,
     * so the hardware form is used only when device, SM and warp are all known. Otherwise the
     * software form (`cuda thread` / `cuda block` / `cuda kernel`) is the safe fallback.
     */
    fun forPath(path: CudaFocusPath): String? {
        val lane = path.lane
        val warp = path.warp
        val device = path.device
        val sm = path.sm
        return when {
            lane != null && warp != null && device != null && sm != null ->
                laneFocus(device, sm, warp, lane)
            path.thread != null -> threadFocus(path.thread)
            warp != null && device != null && sm != null -> warpFocus(device, sm, warp)
            path.block != null -> blockFocus(path.block)
            else -> path.kernel?.let(::kernelFocus)
        }
    }
}

/** GDB/MI execution records used by the focus panel's step/continue buttons. */
internal object CudaMiExecution {
    const val RUN = "-exec-run"
    const val CONTINUE = "-exec-continue"
    const val STEP_INTO = "-exec-step"
    const val STEP_OVER = "-exec-next"
    const val FINISH = "-exec-finish"
    const val INTERRUPT = "-exec-interrupt"
}
