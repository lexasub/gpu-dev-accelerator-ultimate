/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaFocusTreeTest {

    private val device = CudaDeviceInfo(
        index = 0,
        pciBusId = "01:00.0",
        name = "NVIDIA GeForce RTX 3060",
        description = "GA106-A",
        smType = "sm_86",
        smCount = 28,
        warpsPerSm = 16,
        lanesPerWarp = 32
    )

    private val kernel = CudaKernelInfo(
        index = 0,
        parent = null,
        device = 0,
        grid = 1,
        status = "Active",
        smMask = "0x00000000ffffffff",
        gridDim = CudaDim3(240, 1, 1),
        blockDim = CudaDim3(256, 1, 1),
        name = "vectorAdd",
        args = "parms=..."
    )

    private val block = CudaBlockInfo(
        blockIdx = CudaDim3(0, 0, 0),
        kernel = 0,
        state = "running",
        device = 0,
        sm = 0
    )

    private val warp = CudaWarpInfo(
        index = 0,
        device = 0,
        sm = 0,
        activeLanesMask = "0xffffffff",
        divergentLanesMask = "0x00000000",
        pc = "0x000000000000001c",
        kernel = 0,
        blockIdx = CudaDim3(0, 0, 0)
    )

    private val thread = CudaThreadInfo(
        kernel = 0,
        blockIdx = CudaDim3(0, 0, 0),
        threadIdx = CudaDim3(3, 0, 0),
        device = 0,
        sm = 0,
        warp = 0,
        lane = 3,
        pc = "0x000000000088f88c",
        fileName = "vectorAdd.cu",
        line = 42
    )

    @Test
    fun `builds device kernel block warp lane hierarchy`() {
        val roots = CudaFocusTreeBuilder.build(
            CudaFocusSnapshot(
                devices = listOf(device),
                kernels = listOf(kernel),
                blocks = listOf(block),
                warps = listOf(warp),
                threads = listOf(thread)
            )
        )

        val gpu = roots.single()
        assertEquals(CudaFocusNodeKind.DEVICE, gpu.kind)
        assertEquals("GPU 0: NVIDIA GeForce RTX 3060", gpu.label)

        val kernelNode = gpu.children.single()
        assertEquals("Kernel 0: vectorAdd", kernelNode.label)
        assertEquals(CudaFocusPath(kernel = 0, device = 0), kernelNode.focus)

        val blockNode = kernelNode.children.single()
        assertEquals("Block (0,0,0)", blockNode.label)

        val warpNode = blockNode.children.single()
        assertEquals("Warp 0", warpNode.label)
        assertEquals(
            CudaFocusPath(kernel = 0, block = CudaDim3(0, 0, 0), device = 0, sm = 0, warp = 0),
            warpNode.focus
        )

        val laneNode = warpNode.children.single()
        assertEquals("Lane 3", laneNode.label)
        assertEquals(
            CudaFocusPath(
                kernel = 0,
                block = CudaDim3(0, 0, 0),
                thread = CudaDim3(3, 0, 0),
                device = 0,
                sm = 0,
                warp = 0,
                lane = 3
            ),
            laneNode.focus
        )
        assertTrue(laneNode.detail.contains("vectorAdd.cu:42"))
    }

    @Test
    fun `kernels without a device row become roots`() {
        val roots = CudaFocusTreeBuilder.build(CudaFocusSnapshot(kernels = listOf(kernel)))

        assertEquals(CudaFocusNodeKind.KERNEL, roots.single().kind)
        assertEquals("Kernel 0: vectorAdd", roots.single().label)
    }

    @Test
    fun `lanes backfill threads when info cuda threads is unavailable`() {
        val lane = CudaLaneInfo(
            index = 7,
            device = 0,
            sm = 0,
            warp = 0,
            state = "active",
            pc = "0x00007fffc725dad0",
            threadIdx = CudaDim3(7, 0, 0)
        )

        val roots = CudaFocusTreeBuilder.build(
            CudaFocusSnapshot(
                devices = listOf(device),
                kernels = listOf(kernel),
                blocks = listOf(block),
                warps = listOf(warp),
                lanes = listOf(lane)
            )
        )

        val laneNode = roots.single().children.single().children.single().children.single()
            .children.single()
        assertEquals("Lane 7", laneNode.label)
        assertEquals(7, laneNode.focus.lane)
    }

    @Test
    fun `empty snapshot produces an empty tree`() {
        assertTrue(CudaFocusTreeBuilder.build(CudaFocusSnapshot()).isEmpty())
    }
}
