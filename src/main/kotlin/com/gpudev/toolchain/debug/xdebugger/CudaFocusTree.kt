/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/** Node kinds of the CUDA focus tree; each maps to one legal cuda-gdb focus switch. */
internal enum class CudaFocusNodeKind {
    DEVICE,
    KERNEL,
    BLOCK,
    WARP,
    LANE
}

/** IDE-free tree node: label/detail for rendering, [focus] for the focus-switch command. */
internal data class CudaFocusNode(
    val kind: CudaFocusNodeKind,
    val label: String,
    val detail: String,
    val focus: CudaFocusPath,
    val children: List<CudaFocusNode> = emptyList()
)

/**
 * Builds the kernel → block → warp → lane tree from one [CudaFocusSnapshot].
 *
 * Kept pure and Swing-free so hierarchy rules (kernel grouping, block/warp joins, thread-to-lane
 * fallback) are covered by plain JVM tests.
 */
internal object CudaFocusTreeBuilder {

    fun build(snapshot: CudaFocusSnapshot): List<CudaFocusNode> {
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
        return CudaFocusNode(
            kind = CudaFocusNodeKind.KERNEL,
            label = "Kernel ${kernel.index}: ${kernel.name}",
            detail = "dev ${kernel.device} · grid ${kernel.grid} · ${kernel.gridDim} × " +
                "${kernel.blockDim} · ${kernel.status}",
            focus = CudaFocusPath(kernel = kernel.index, device = kernel.device),
            children = blocks.map { blockNode(kernel, it, snapshot) }
        )
    }

    private fun blockNode(
        kernel: CudaKernelInfo,
        block: CudaBlockInfo,
        snapshot: CudaFocusSnapshot
    ): CudaFocusNode {
        val warps = snapshot.warps
            .filter { it.kernel == kernel.index && it.blockIdx == block.blockIdx }
            .sortedBy { it.index }
        val detail = buildList {
            add(block.state)
            if (block.toBlockIdx != null) add("to ${block.toBlockIdx} × ${block.count ?: 0}")
            block.device?.let { add("dev $it") }
            block.sm?.let { add("SM $it") }
        }.joinToString(" · ")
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
            children = warps.map { warpNode(kernel, block, it, snapshot) }
        )
    }

    private fun warpNode(
        kernel: CudaKernelInfo,
        block: CudaBlockInfo,
        warp: CudaWarpInfo,
        snapshot: CudaFocusSnapshot
    ): CudaFocusNode {
        val threads = snapshot.threads
            .filter {
                it.kernel == kernel.index && it.blockIdx == block.blockIdx && it.warp == warp.index
            }
            .sortedBy { it.lane ?: it.threadIdx.x }
        val lanes = if (threads.isEmpty()) {
            snapshot.lanes
                .filter { it.device == warp.device && it.sm == warp.sm && it.warp == warp.index }
                .sortedBy { it.index }
        } else {
            emptyList()
        }
        val children = threads.map { threadNode(kernel, block, warp, it) } +
            lanes.map { laneNode(kernel, block, warp, it) }
        return CudaFocusNode(
            kind = CudaFocusNodeKind.WARP,
            label = "Warp ${warp.index}",
            detail = "SM ${warp.sm} · active ${warp.activeLanesMask} · PC ${warp.pc}",
            focus = CudaFocusPath(
                kernel = kernel.index,
                block = block.blockIdx,
                device = warp.device,
                sm = warp.sm,
                warp = warp.index
            ),
            children = children
        )
    }

    private fun threadNode(
        kernel: CudaKernelInfo,
        block: CudaBlockInfo,
        warp: CudaWarpInfo,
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
            block = block.blockIdx,
            thread = thread.threadIdx,
            device = thread.device ?: warp.device,
            sm = thread.sm ?: warp.sm,
            warp = thread.warp ?: warp.index,
            lane = thread.lane
        )
    )

    private fun laneNode(
        kernel: CudaKernelInfo,
        block: CudaBlockInfo,
        warp: CudaWarpInfo,
        lane: CudaLaneInfo
    ): CudaFocusNode = CudaFocusNode(
        kind = CudaFocusNodeKind.LANE,
        label = "Lane ${lane.index}",
        detail = "thread ${lane.threadIdx} · ${lane.state} · PC ${lane.pc}",
        focus = CudaFocusPath(
            kernel = kernel.index,
            block = block.blockIdx,
            thread = lane.threadIdx,
            device = lane.device,
            sm = lane.sm,
            warp = lane.warp,
            lane = lane.index
        )
    )

    private fun sourceLocation(fileName: String, line: Int?): String? {
        if (fileName.isBlank()) return null
        return if (line == null) fileName else "$fileName:$line"
    }

    private val kernelOrder: Comparator<CudaKernelInfo> = compareBy({ it.device }, { it.index })

    private val blockOrder: Comparator<CudaBlockInfo> =
        compareBy({ it.blockIdx.x }, { it.blockIdx.y }, { it.blockIdx.z })
}
