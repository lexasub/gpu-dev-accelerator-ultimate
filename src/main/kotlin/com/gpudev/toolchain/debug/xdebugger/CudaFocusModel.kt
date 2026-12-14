/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/** CUDA block or thread coordinates, printed by cuda-gdb as `(x,y,z)`. */
internal data class CudaDim3(val x: Int, val y: Int = 1, val z: Int = 1) {

    fun tuple(): String = "($x,$y,$z)"

    override fun toString(): String = tuple()

    companion object {
        private val PATTERN = Regex("""\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*\)?""")

        fun parse(text: String): CudaDim3? {
            val match = PATTERN.find(text.trim()) ?: return null
            return CudaDim3(
                x = match.groupValues[1].toIntOrNull() ?: return null,
                y = match.groupValues[2].toIntOrNull() ?: return null,
                z = match.groupValues[3].toIntOrNull() ?: return null
            )
        }

        /** Reads three consecutive regex groups starting at [firstGroup]. */
        fun fromGroups(match: MatchResult, firstGroup: Int): CudaDim3? {
            if (firstGroup < 0 || firstGroup + 2 >= match.groupValues.size) return null
            val x = match.groupValues[firstGroup].toIntOrNull() ?: return null
            val y = match.groupValues[firstGroup + 1].toIntOrNull() ?: return null
            val z = match.groupValues[firstGroup + 2].toIntOrNull() ?: return null
            return CudaDim3(x, y, z)
        }
    }
}

/** One GPU row from `info cuda devices`. */
internal data class CudaDeviceInfo(
    val index: Int,
    val pciBusId: String,
    val name: String,
    val description: String,
    val smType: String,
    val smCount: Int,
    val warpsPerSm: Int,
    val lanesPerWarp: Int,
    val focused: Boolean = false
)

/** One kernel row from `info cuda kernels`. */
internal data class CudaKernelInfo(
    val index: Int,
    val parent: Int?,
    val device: Int,
    val grid: Int,
    val status: String,
    val smMask: String,
    val gridDim: CudaDim3,
    val blockDim: CudaDim3,
    val name: String,
    val args: String = "",
    val focused: Boolean = false
)

/**
 * One block row from `info cuda blocks`.
 *
 * With coalescing on, a row describes a range of blocks across SMs, so [device] and [sm] are null;
 * with `set cuda coalescing off` cuda-gdb prints one block per row with the hardware coordinates.
 */
internal data class CudaBlockInfo(
    val blockIdx: CudaDim3,
    val kernel: Int?,
    val toBlockIdx: CudaDim3? = null,
    val count: Int? = null,
    val state: String,
    val device: Int? = null,
    val sm: Int? = null,
    val focused: Boolean = false
)

/** One warp row from `info cuda warps`, grouped by `Device N SM M` in the text. */
internal data class CudaWarpInfo(
    val index: Int,
    val device: Int,
    val sm: Int,
    val activeLanesMask: String,
    val divergentLanesMask: String,
    val pc: String,
    val kernel: Int?,
    val blockIdx: CudaDim3?,
    val focused: Boolean = false
)

/** One lane row from `info cuda lanes`, grouped by `Device N SM M Warp W` in the text. */
internal data class CudaLaneInfo(
    val index: Int,
    val device: Int,
    val sm: Int,
    val warp: Int,
    val state: String,
    val pc: String,
    val threadIdx: CudaDim3,
    val exception: String = "",
    val focused: Boolean = false
)

/**
 * One thread row from `info cuda threads`.
 *
 * The coalesced form omits [warp] and [lane]; the per-thread form has both. [kernel] comes from the
 * `Kernel N` group header, so it is null for coalesced output grouped only by device/SM.
 */
internal data class CudaThreadInfo(
    val kernel: Int?,
    val blockIdx: CudaDim3,
    val threadIdx: CudaDim3,
    val device: Int? = null,
    val sm: Int? = null,
    val warp: Int? = null,
    val lane: Int? = null,
    val pc: String = "",
    val fileName: String = "",
    val line: Int? = null,
    val focused: Boolean = false
)

/**
 * Current cuda-gdb focus. Software coordinates (kernel, block, thread) and hardware coordinates
 * (device, sm, warp, lane) coexist and are filled from whichever cuda-gdb command reported them.
 */
internal data class CudaFocusPath(
    val kernel: Int? = null,
    val block: CudaDim3? = null,
    val thread: CudaDim3? = null,
    val device: Int? = null,
    val sm: Int? = null,
    val warp: Int? = null,
    val lane: Int? = null
) {
    val isEmpty: Boolean
        get() = kernel == null && block == null && thread == null && device == null &&
            sm == null && warp == null && lane == null

    /** Human-readable focus for the status line, or `null` when nothing is focused. */
    fun describe(): String? {
        if (isEmpty) return null
        val parts = buildList {
            kernel?.let { add("kernel $it") }
            block?.let { add("block $it") }
            thread?.let { add("thread $it") }
            device?.let { add("device $it") }
            sm?.let { add("sm $it") }
            warp?.let { add("warp $it") }
            lane?.let { add("lane $it") }
        }
        return parts.joinToString(", ")
    }
}

/** Last complete view of cuda-gdb's CUDA state; partial when one of the info commands failed. */
internal data class CudaFocusSnapshot(
    val devices: List<CudaDeviceInfo> = emptyList(),
    val kernels: List<CudaKernelInfo> = emptyList(),
    val blocks: List<CudaBlockInfo> = emptyList(),
    val warps: List<CudaWarpInfo> = emptyList(),
    val lanes: List<CudaLaneInfo> = emptyList(),
    val threads: List<CudaThreadInfo> = emptyList(),
    val focus: CudaFocusPath = CudaFocusPath(),
    val frames: List<CudaStackFrame> = emptyList(),
    val selectedFrame: Int? = null,
    val variables: List<CudaVariable> = emptyList(),
    val registers: List<CudaRegister> = emptyList(),
    val cudaAvailable: Boolean = true,
    val warnings: List<String> = emptyList()
) {
    val isEmpty: Boolean
        get() = devices.isEmpty() && kernels.isEmpty() && frames.isEmpty()
}
