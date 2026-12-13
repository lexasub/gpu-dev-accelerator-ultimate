/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/**
 * Collects the seven cuda-gdb tables of one refresh into a [CudaFocusSnapshot].
 *
 * A failing command (for example `info cuda blocks` while no kernel is in focus) only adds a
 * warning; the remaining tables are kept so the panel can still show whatever cuda-gdb knows.
 */
internal class CudaSnapshotAssembler {

    private var devices: List<CudaDeviceInfo> = emptyList()
    private var kernels: List<CudaKernelInfo> = emptyList()
    private var blocks: List<CudaBlockInfo> = emptyList()
    private var warps: List<CudaWarpInfo> = emptyList()
    private var lanes: List<CudaLaneInfo> = emptyList()
    private var threads: List<CudaThreadInfo> = emptyList()
    private var explicitFocus: CudaFocusPath? = null
    private var focus: CudaFocusPath = CudaFocusPath()
    private val warnings = mutableListOf<String>()

    fun accept(kind: CudaInfoKind, text: String) {
        when (kind) {
            CudaInfoKind.DEVICES -> devices = CudaMiInfoParser.parseDevices(text)
            CudaInfoKind.KERNELS -> kernels = CudaMiInfoParser.parseKernels(text)
            CudaInfoKind.BLOCKS -> blocks = CudaMiInfoParser.parseBlocks(text)
            CudaInfoKind.WARPS -> warps = CudaMiInfoParser.parseWarps(text)
            CudaInfoKind.LANES -> lanes = CudaMiInfoParser.parseLanes(text)
            CudaInfoKind.THREADS -> threads = CudaMiInfoParser.parseThreads(text)
            CudaInfoKind.FOCUS -> explicitFocus = CudaFocusParser.parse(text) ?: explicitFocus
        }
        focus = explicitFocus ?: deriveFocus()
    }

    fun reject(kind: CudaInfoKind, message: String) {
        if (kind == CudaInfoKind.FOCUS) return
        warnings += "${kind.consoleCommand}: $message"
    }

    fun reset() {
        devices = emptyList()
        kernels = emptyList()
        blocks = emptyList()
        warps = emptyList()
        lanes = emptyList()
        threads = emptyList()
        explicitFocus = null
        focus = CudaFocusPath()
        warnings.clear()
    }

    fun build(): CudaFocusSnapshot = CudaFocusSnapshot(
        devices = devices,
        kernels = kernels,
        blocks = blocks,
        warps = warps,
        lanes = lanes,
        threads = threads,
        focus = focus,
        warnings = warnings.toList()
    )

    private fun deriveFocus(): CudaFocusPath {
        val candidates = listOf(
            { threads.firstOrNull { it.focused }?.let(::threadFocus) },
            { lanes.firstOrNull { it.focused }?.let(::laneFocus) },
            { warps.firstOrNull { it.focused }?.let(::warpFocus) },
            { blocks.firstOrNull { it.focused }?.let(::blockFocus) },
            { kernels.firstOrNull { it.focused }?.let(::kernelFocus) },
            { devices.firstOrNull { it.focused }?.let { CudaFocusPath(device = it.index) } }
        )
        return candidates.firstNotNullOfOrNull { it() } ?: CudaFocusPath()
    }

    private fun threadFocus(thread: CudaThreadInfo): CudaFocusPath = CudaFocusPath(
        kernel = thread.kernel,
        block = thread.blockIdx,
        thread = thread.threadIdx,
        device = thread.device,
        sm = thread.sm,
        warp = thread.warp,
        lane = thread.lane
    )

    private fun laneFocus(lane: CudaLaneInfo): CudaFocusPath = CudaFocusPath(
        block = null,
        thread = lane.threadIdx,
        device = lane.device,
        sm = lane.sm,
        warp = lane.warp,
        lane = lane.index
    )

    private fun warpFocus(warp: CudaWarpInfo): CudaFocusPath = CudaFocusPath(
        kernel = warp.kernel,
        block = warp.blockIdx,
        device = warp.device,
        sm = warp.sm,
        warp = warp.index
    )

    private fun blockFocus(block: CudaBlockInfo): CudaFocusPath = CudaFocusPath(
        kernel = block.kernel,
        block = block.blockIdx,
        device = block.device,
        sm = block.sm
    )

    private fun kernelFocus(kernel: CudaKernelInfo): CudaFocusPath =
        CudaFocusPath(kernel = kernel.index, device = kernel.device)
}
