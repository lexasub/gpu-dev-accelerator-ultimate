/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/**
 * Derives the current focus from the starred rows when the explicit focus query failed.
 *
 * Finest-grained marker wins: a focused thread/lane implies its block and kernel; a focused block
 * implies its kernel; a focused device is the coarsest fallback.
 */
internal object CudaFocusDerivation {

    fun derive(snapshot: CudaFocusSnapshot): CudaFocusPath {
        val candidates = listOf(
            { snapshot.threads.firstOrNull { it.focused }?.let(::threadFocus) },
            { snapshot.lanes.firstOrNull { it.focused }?.let(::laneFocus) },
            { snapshot.warps.firstOrNull { it.focused }?.let(::warpFocus) },
            { snapshot.blocks.firstOrNull { it.focused }?.let(::blockFocus) },
            { snapshot.kernels.firstOrNull { it.focused }?.let(::kernelFocus) },
            { snapshot.devices.firstOrNull { it.focused }?.let { CudaFocusPath(device = it.index) } }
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
