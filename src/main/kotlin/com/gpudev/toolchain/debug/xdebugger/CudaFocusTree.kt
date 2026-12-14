/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/** Node kinds of the CUDA focus/stack tree; CUDA kinds map to one legal cuda-gdb focus switch. */
internal enum class CudaFocusNodeKind {
    DEVICE,
    KERNEL,
    BLOCK,
    WARP,
    LANE,
    STACK,
    FRAME,
    VARIABLE,
    REGISTER
}

/**
 * IDE-free tree node: label/detail for rendering, [focus] for the focus-switch command and
 * [frameLevel]/[variable] for stack selection and variable expansion.
 */
internal data class CudaFocusNode(
    val kind: CudaFocusNodeKind,
    val label: String,
    val detail: String,
    val focus: CudaFocusPath = CudaFocusPath(),
    val children: List<CudaFocusNode> = emptyList(),
    val frameLevel: Int? = null,
    val variable: CudaVariableRef? = null,
    val expandable: Boolean = false,
    val expanded: Boolean = false
)

/**
 * Builds the panel tree from one [CudaFocusSnapshot]: stack frames and variables first, then the
 * device → kernel → block → warp → lane hierarchy.
 *
 * Kept pure and Swing-free so hierarchy rules (kernel grouping, block/warp joins, thread-to-lane
 * fallback, warp/lane fallback under a kernel without block rows) are covered by plain JVM tests.
 */
internal object CudaFocusTreeBuilder {

    fun build(snapshot: CudaFocusSnapshot): List<CudaFocusNode> {
        val stack = CudaStackTreeBuilder.build(snapshot)
        return listOfNotNull(stack) + cudaRoots(snapshot)
    }

    private fun cudaRoots(snapshot: CudaFocusSnapshot): List<CudaFocusNode> {
        if (!snapshot.cudaAvailable) return emptyList()
        val deviceIndexes = snapshot.devices.map { it.index }.toSet()
        val devices = snapshot.devices.map { deviceNode(it, snapshot) }
        val orphans = snapshot.kernels
            .filter { it.device !in deviceIndexes }
            .sortedWith(kernelOrder)
            .map { kernelNode(it, snapshot) }
        return devices + orphans
    }

    private fun deviceNode(device: CudaDeviceInfo, snapshot: CudaFocusSnapshot): CudaFocusNode {
        val kernels = snapshot.kernels.filter { it.device == device.index }.sortedWith(kernelOrder)
        return CudaFocusNode(
            kind = CudaFocusNodeKind.DEVICE,
            label = "GPU ${device.index}: ${device.name}",
            detail = "${device.smType} · ${device.smCount} SMs · ${device.warpsPerSm} warps/SM · " +
                "${device.lanesPerWarp} lanes/warp",
            focus = CudaFocusPath(device = device.index),
            children = kernels.map { kernelNode(it, snapshot) }
        )
    }

    private fun kernelNode(kernel: CudaKernelInfo, snapshot: CudaFocusSnapshot): CudaFocusNode {
        val blocks = snapshot.blocks.filter { it.kernel == kernel.index }.sortedWith(blockOrder)
        val children = if (blocks.isEmpty()) {
            fallbackKernelChildren(kernel, snapshot)
        } else {
            blocks.map { blockNode(kernel, it, snapshot) }
        }
        return CudaFocusNode(
            kind = CudaFocusNodeKind.KERNEL,
            label = "Kernel ${kernel.index}: ${kernel.name}",
            detail = "dev ${kernel.device} · grid ${kernel.grid} · ${kernel.gridDim} × " +
                "${kernel.blockDim} · ${kernel.status}",
            focus = CudaFocusPath(kernel = kernel.index, device = kernel.device),
            children = children
        )
    }

    /**
     * When `info cuda blocks` is unavailable (or blocked by focus), still show warps and lanes
     * under the kernel, which is what cuda-gdb lets the user switch between.
     */
    private fun fallbackKernelChildren(
        kernel: CudaKernelInfo,
        snapshot: CudaFocusSnapshot
    ): List<CudaFocusNode> {
        val warps = snapshot.warps.filter { belongsToKernel(it.kernel, kernel, snapshot) }.sortedBy { it.index }
        if (warps.isNotEmpty()) {
            val knownWarps = warps.map { Triple(it.device, it.sm, it.index) }.toSet()
            val orphanLanes = snapshot.lanes
                .filter { Triple(it.device, it.sm, it.warp) !in knownWarps }
                .sortedBy { it.index }
                .map { laneNode(kernel, null, it.warp, it) }
            return warps.map { warpNode(kernel, it.blockIdx, it, snapshot) } + orphanLanes
        }
        val threads = snapshot.threads
            .filter { belongsToKernel(it.kernel, kernel, snapshot) }
            .sortedBy { it.lane ?: it.threadIdx.x }
        if (threads.isNotEmpty()) {
            return threads.map { threadNode(kernel, it.blockIdx, it.warp ?: 0, it) }
        }
        if (snapshot.focus.kernel != kernel.index) return emptyList()
        return snapshot.lanes.sortedBy { it.index }.map { laneNode(kernel, null, it.warp, it) }
    }

    private fun blockNode(
        kernel: CudaKernelInfo,
        block: CudaBlockInfo,
        snapshot: CudaFocusSnapshot
    ): CudaFocusNode {
        val warps = snapshot.warps
            .filter { belongsToKernel(it.kernel, kernel, snapshot) && it.blockIdx == block.blockIdx }
            .sortedBy { it.index }
        val detail = buildList {
            add(block.state)
            if (block.toBlockIdx != null) add("to ${block.toBlockIdx} × ${block.count ?: 0}")
            block.device?.let { add("dev $it") }
            block.sm?.let { add("SM $it") }
        }.joinToString(" · ")
        val children = if (warps.isNotEmpty()) {
            warps.map { warpNode(kernel, block.blockIdx, it, snapshot) }
        } else {
            snapshot.threads
                .filter { belongsToKernel(it.kernel, kernel, snapshot) && it.blockIdx == block.blockIdx }
                .sortedBy { it.lane ?: it.threadIdx.x }
                .map { threadNode(kernel, block.blockIdx, it.warp ?: 0, it) }
        }
        return CudaFocusNode(
            kind = CudaFocusNodeKind.BLOCK,
            label = "Block ${block.blockIdx}",
            detail = detail,
            focus = CudaFocusPath(
                kernel = kernel.index,
                block = block.blockIdx,
                device = block.device,
                sm = block.sm
            ),
            children = children
        )
    }

    private fun warpNode(
        kernel: CudaKernelInfo,
        block: CudaDim3?,
        warp: CudaWarpInfo,
        snapshot: CudaFocusSnapshot
    ): CudaFocusNode {
        val threads = snapshot.threads
            .filter {
                belongsToKernel(it.kernel, kernel, snapshot) && it.warp == warp.index &&
                    (block == null || it.blockIdx == block)
            }
            .sortedBy { it.lane ?: it.threadIdx.x }
        val lanes = if (threads.isEmpty()) {
            snapshot.lanes
                .filter { it.device == warp.device && it.sm == warp.sm && it.warp == warp.index }
                .sortedBy { it.index }
        } else {
            emptyList()
        }
        val children = threads.map { threadNode(kernel, block, warp.index, it) } +
            lanes.map { laneNode(kernel, block, warp.index, it) }
        return CudaFocusNode(
            kind = CudaFocusNodeKind.WARP,
            label = "Warp ${warp.index}",
            detail = "SM ${warp.sm} · active ${warp.activeLanesMask} · PC ${warp.pc}",
            focus = CudaFocusPath(
                kernel = kernel.index,
                block = block,
                device = warp.device,
                sm = warp.sm,
                warp = warp.index
            ),
            children = children
        )
    }

    private fun threadNode(
        kernel: CudaKernelInfo,
        block: CudaDim3?,
        warp: Int,
        thread: CudaThreadInfo
    ): CudaFocusNode = CudaFocusNode(
        kind = CudaFocusNodeKind.LANE,
        label = "Lane ${thread.lane ?: thread.threadIdx.x}",
        detail = listOfNotNull(
            "thread ${thread.threadIdx}",
            thread.pc.takeIf { it.isNotBlank() },
            sourceLocation(thread.fileName, thread.line)
        ).joinToString(" · "),
        focus = CudaFocusPath(
            kernel = kernel.index,
            block = block,
            thread = thread.threadIdx,
            device = thread.device,
            sm = thread.sm,
            warp = thread.warp ?: warp,
            lane = thread.lane
        )
    )

    private fun laneNode(
        kernel: CudaKernelInfo,
        block: CudaDim3?,
        warp: Int,
        lane: CudaLaneInfo
    ): CudaFocusNode = CudaFocusNode(
        kind = CudaFocusNodeKind.LANE,
        label = "Lane ${lane.index}",
        detail = "thread ${lane.threadIdx} · ${lane.state} · PC ${lane.pc}",
        focus = CudaFocusPath(
            kernel = kernel.index,
            block = block,
            thread = lane.threadIdx,
            device = lane.device,
            sm = lane.sm,
            warp = lane.warp,
            lane = lane.index
        )
    )

    private fun belongsToKernel(
        itemKernel: Int?,
        kernel: CudaKernelInfo,
        snapshot: CudaFocusSnapshot
    ): Boolean = itemKernel == kernel.index || (itemKernel == null && snapshot.kernels.size == 1)

    private fun sourceLocation(fileName: String, line: Int?): String? {
        if (fileName.isBlank()) return null
        return if (line == null) fileName else "$fileName:$line"
    }

    private val kernelOrder: Comparator<CudaKernelInfo> = compareBy({ it.device }, { it.index })

    private val blockOrder: Comparator<CudaBlockInfo> =
        compareBy({ it.blockIdx.x }, { it.blockIdx.y }, { it.blockIdx.z })
}
